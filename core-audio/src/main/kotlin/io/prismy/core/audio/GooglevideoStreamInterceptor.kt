package io.prismy.core.audio

import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
