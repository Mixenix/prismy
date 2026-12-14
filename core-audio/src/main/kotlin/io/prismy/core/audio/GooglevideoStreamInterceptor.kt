package io.prismy.core.audio

import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Prism/NewPipe-style googlevideo transport: GET+Range is translated to a POST with a two-byte
 * body, a request counter and a `range` query. This avoids the throttled long GET path and the
 * 400 that googlevideo returns for a range beginning at the end of the stream.
 */
class GooglevideoStreamInterceptor(
    private val visionOsUserAgent: String = VISIONOS_UA,
    private val webUserAgent: String = WEB_UA,
    private val retryPausesMs: List<Long> = listOf(300L, 900L),
    private val hostSuffix: String = "googlevideo.com",
    private val chunkClient: okhttp3.OkHttpClient? = null,
    private val chunkSize: Long = 1_048_576L,
) : Interceptor {
    private val requestNumber = AtomicInteger(0)

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (!isStream(original.url.host, original.url.encodedPath)) return chain.proceed(original)

        val range = parseRange(original.header("Range"))
        val clen = original.url.queryParameter("clen")?.toLongOrNull()
        if (range != null && clen != null && range.first >= clen) {
            return Response.Builder()
                .request(original)
                .protocol(Protocol.HTTP_1_1)
                .code(416)
                .message("Range Not Satisfiable")
                .header("Content-Range", "bytes */$clen")
                .body(ByteArray(0).toResponseBody(null))
                .build()
        }
        val translated = streamRequest(original, range)
        val start = range?.first ?: 0L
        val end = range?.second ?: clen?.minus(1)
        if (chunkClient != null && clen != null && end != null && start <= end && end - start + 1 > chunkSize) {
            val firstEnd = minOf(end, start + chunkSize - 1)
            val first = chain.proceed(streamRequest(original, start to firstEnd))
            if (!first.isSuccessful) return first
            val length = end - start + 1
            return first.newBuilder()
                .code(206).message("Partial Content")
                .removeHeader("Content-Length").removeHeader("Content-Range")
                .header("Content-Length", length.toString())
                .header("Content-Range", "bytes $start-$end/$clen")
                .body(ChunkedBody(first, start, end, original))
                .build()
        }
        var response = sendWithRetry(chain, translated)
        // OkHttp's interceptor contract is sync; retry transient refusals without restarting the track.
        if (response.code == 403 && retryPausesMs.isNotEmpty()) {
            response.close()
            Thread.sleep(retryPausesMs.first())
            response = chain.proceed(renumber(translated))
        }
        if (response.code in 500..599) {
            for (pause in retryPausesMs.drop(if (response.code == 403) 1 else 0)) {
                if (response.code !in 500..599) break
                response.close()
                Thread.sleep(pause)
                response = chain.proceed(renumber(translated))
            }
        }
        if (range != null && response.code == 200) {
            val length = response.header("Content-Length")?.toLongOrNull() ?: response.body.contentLength().takeIf { it >= 0 }
            val builder = response.newBuilder().code(206).message("Partial Content")
            if (length != null) builder.header("Content-Range", "bytes ${range.first}-${range.first + length - 1}/${clen ?: "*"}")
            return builder.build()
        }
        return response
    }

    private inner class ChunkedBody(
        first: Response,
        private val start: Long,
        private val end: Long,
        private val base: Request,
    ) : ResponseBody() {
        private val type = first.body.contentType()
        private var current: Response? = first
        private var pos = start
        private var currentEnd = minOf(end, start + chunkSize - 1)
        private var next: Pair<Long, Future<Response>>? = null

        private fun fetch(from: Long): Future<Response> {
            val to = minOf(end, from + chunkSize - 1)
            val future = CompletableFuture<Response>()
            val call = chunkClient!!.newCall(streamRequest(base, from to to))
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) { future.completeExceptionally(e) }
                override fun onResponse(call: okhttp3.Call, response: Response) {
                    if (!future.complete(response)) response.close()
                }
            })
            return future
        }

        private fun prefetch() {
            val from = currentEnd + 1
            if (from <= end && next == null) next = from to fetch(from)
        }

        private fun open() {
            current?.close()
            current = null
            val pending = next?.takeIf { it.first == pos }
            next = null
            val response = try {
                (pending?.second ?: fetch(pos)).get()
            } catch (e: ExecutionException) {
                throw (e.cause as? IOException) ?: IOException(e.cause)
            } catch (e: InterruptedException) {
                throw java.io.InterruptedIOException()
            }
            if (!response.isSuccessful) {
                response.close()
                throw IOException("stream chunk at $pos failed with HTTP ${response.code}")
            }
            current = response
            currentEnd = minOf(end, pos + chunkSize - 1)
        }

        private val source = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (pos > end) return -1
                while (true) {
                    val response = current ?: run { open(); current!! }
                    if (next == null) prefetch()
                    val n = response.body.source().read(sink, minOf(byteCount, end - pos + 1))
                    if (n > 0) {
                        pos += n
                        return n
                    }
                    if (pos > end) return -1
                    response.close()
                    current = null
                }
            }

            override fun timeout(): Timeout = Timeout.NONE

            override fun close() {
                current?.close()
                next?.second?.let { future ->
                    future.cancel(true)
                    if (future.isDone && !future.isCancelled) {
                        try {
                            future.get().close()
                        } catch (_: Exception) {
                        }
                    }
                }
                next = null
            }
        }.buffer()

        override fun contentType() = type
        override fun contentLength(): Long = end - start + 1
        override fun source(): BufferedSource = source
    }

    private fun sendWithRetry(chain: Interceptor.Chain, request: Request): Response {
        var response = chain.proceed(request)
        if (response.code == 403) {
            for (pause in retryPausesMs) {
                response.close()
                Thread.sleep(pause)
                response = chain.proceed(renumber(request))
                if (response.code != 403) break
            }
        }
        return response
    }

    private fun renumber(request: Request): Request = request.newBuilder()
        .url(request.url.newBuilder().setQueryParameter("rn", requestNumber.incrementAndGet().toString()).build())
        .build()

    private fun streamRequest(base: Request, range: Pair<Long, Long?>?): Request {
        val url = base.url
        val builder = base.newBuilder()
            .url(
                url.newBuilder()
                    .setQueryParameter("rn", requestNumber.incrementAndGet().toString())
                    .apply { range?.let { setQueryParameter("range", "${it.first}-${it.second ?: ""}") } }
                    .build(),
            )
            .removeHeader("Range")
            .post(byteArrayOf(0x78, 0).toRequestBody(null))
            .header("Accept-Encoding", "identity")
            .header("User-Agent", if (isVisionOs(url.queryParameter("c"))) visionOsUserAgent else webUserAgent)
        if (!isVisionOs(url.queryParameter("c"))) {
            builder.header("Origin", "https://www.youtube.com")
                .header("Referer", "https://www.youtube.com/")
                .header("Sec-Fetch-Dest", "empty")
                .header("Sec-Fetch-Mode", "cors")
                .header("Sec-Fetch-Site", "cross-site")
        }
        return builder.build()
    }

    private fun parseRange(header: String?): Pair<Long, Long?>? {
        val match = header?.let { Regex("bytes=(\\d+)-(\\d*)").find(it) } ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull()
        return start to end
    }

    private fun isStream(host: String, path: String): Boolean =
        host.endsWith(hostSuffix) && path.startsWith("/videoplayback")

    private fun isVisionOs(client: String?): Boolean =
        client?.contains("VISIONOS", ignoreCase = true) == true ||
            client?.contains("VISION_OS", ignoreCase = true) == true

    companion object {
        const val VISIONOS_UA =
            "com.google.ios.youtube/20.10.4 (iPhone; CPU iPhone OS 18_3 like Mac OS X; visionOS 2.3.2; en_US)"
        const val WEB_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
    }
}
