package io.prismy.core.audio

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.prismy.core.music.AudioQuality
import io.prismy.core.music.ResolvedStream
import io.prismy.core.music.StreamResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class StreamServerConfig(
    val userAgent: String = "Prismy/0.1",
    val upstreamHeaders: Map<String, String> = emptyMap(),
    val maxRecoveryAttempts: Int = 3,
    val downloadBufferSize: Int = 64 * 1024,
    val readBufferSize: Int = 32 * 1024,
    val progressPollMs: Long = 200,
)

/**
 * JDK `HttpServer` streaming adapter. mpv never talks to the provider: every request is proxied
 * through [client] after a fresh [resolver] lookup, and a single background download per video
 * taps the upstream body into `tmp/<videoId>.part` while the client response is fed from it.
 *
 * The `.part` file only ever grows linearly from byte 0, so it is published through
 * [StreamCachePort] only after the complete contiguous body was written. Ranges inside the
 * downloaded prefix are served from disk; ranges outside of it are forwarded upstream without
 * being cached.
 */
class DefaultLocalStreamServer(
    private val client: OkHttpClient,
    private val resolver: StreamResolver,
    private val workingDirectory: Path,
    private val cache: StreamCachePort = NoOpStreamCachePort(),
    private val config: StreamServerConfig = StreamServerConfig(),
) : LocalStreamServer {
    /** Selected quality; wired by the composition root so the server resolves the same quality. */
    @Volatile
    var audioQualityProvider: () -> AudioQuality = { AudioQuality.STANDARD }

    private val sessions = ConcurrentHashMap<String, StreamSession>()
    private val sessionCreation = Any()
    private val lifecycle = Any()

    private var httpServer: HttpServer? = null
    private var executor: ExecutorService? = null

    @Volatile
    private var boundPort: Int = -1

    override suspend fun start(): Int = withContext(Dispatchers.IO) {
        synchronized(lifecycle) {
            httpServer?.let { return@synchronized boundPort }
            Files.createDirectories(workingDirectory)
            deleteStaleParts()
            val pool = Executors.newCachedThreadPool { runnable ->
                Thread(runnable, "prismy-stream-http").apply { isDaemon = true }
            }
            val instance = HttpServer.create(InetSocketAddress(LOOPBACK_ADDRESS, 0), 0)
            instance.executor = pool
            instance.createContext(STREAM_PREFIX, ::handle)
            instance.start()
            httpServer = instance
            executor = pool
            boundPort = instance.address.port
            boundPort
        }
    }

    override suspend fun stop() {
        withContext(Dispatchers.IO) {
            val snapshot = synchronized(lifecycle) {
                val current = httpServer ?: return@withContext
                val pool = executor
                httpServer = null
                executor = null
                boundPort = -1
                current to pool
            }
            val instance = snapshot.first
            val pool = snapshot.second
            instance.stop(0)
            pool?.shutdownNow()
            sessions.values.toList().forEach(::dispose)
            sessions.clear()
            deleteStaleParts()
        }
    }

    override fun urlFor(videoId: String, fileExtension: String): String {
        val port = boundPort
        check(port > 0) { "local stream server is not started" }
        val extension = fileExtension.lowercase().filter { it.isLetterOrDigit() }.ifBlank { "bin" }
        return "http://127.0.0.1:$port/stream/$videoId?ext=$extension"
    }

    /**
     * Drops the cached upstream session for [videoId] so the next request resolves a fresh URL.
     * Used by the composition root when the VPN location (and therefore the proxy route) changes.
     */
    fun invalidate(videoId: String) {
        sessions[videoId]?.let(::dispose)
    }

    fun invalidateAll() {
        sessions.keys.toList().forEach(::invalidate)
    }

    private fun handle(exchange: HttpExchange) {
        try {
            val videoId = videoIdFrom(exchange.requestURI.path)
            if (videoId == null) {
                respondEmpty(exchange, 404)
                return
            }
            when (exchange.requestMethod.uppercase()) {
                "HEAD" -> handleHead(exchange, videoId)
                "GET" -> handleGet(exchange, videoId, queryParameter(exchange.requestURI.rawQuery, "ext"))
                else -> respondEmpty(exchange, 405)
            }
        } catch (_: IOException) {
            // mpv opens and closes probing/seek connections eagerly (FR-STR-6): only this
            // exchange is affected and tracebacks must not be logged.
        } catch (_: Exception) {
            try {
                respondEmpty(exchange, 500)
            } catch (_: IOException) {
            }
        } finally {
            try {
                exchange.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun handleHead(exchange: HttpExchange, videoId: String) {
        val metadata = liveSession(videoId)?.metadataOrNull() ?: fetchHeadMetadata(videoId)
        if (metadata == null) {
            respondEmpty(exchange, 502)
            return
        }
        exchange.responseHeaders.set("Content-Type", metadata.contentType ?: DEFAULT_CONTENT_TYPE)
        exchange.responseHeaders.set("Accept-Ranges", "bytes")
        if (metadata.contentLength >= 0) {
            exchange.responseHeaders.set("Content-Length", metadata.contentLength.toString())
        }
        exchange.sendResponseHeaders(200, -1)
    }

    private fun handleGet(exchange: HttpExchange, videoId: String, extension: String?) {
        val rangeHeader = exchange.requestHeaders.getFirst("Range")
        val requested = HttpRanges.parse(rangeHeader)
        val linear = requested == null || requested.startsAtZero()

        var session = liveSession(videoId)
        if (session == null) {
            if (!linear) {
                passThrough(exchange, videoId, rangeHeader)
                return
            }
            session = createSession(videoId, extension ?: "bin")
        }

        val metadata = session.awaitMetadata()
        if (metadata == null) {
            respondEmpty(exchange, 502)
            return
        }
        val total = metadata.contentLength.takeIf { it >= 0 }
        val resolved = requested?.resolve(total)
        if (resolved != null && session.prefixCovers(resolved, total)) {
            serveFromPart(exchange, session, resolved, metadata.contentType, total)
            return
        }
        if (!linear) {
            passThrough(exchange, videoId, rangeHeader)
            return
        }
        streamFromDownload(exchange, session, resolved, metadata.contentType, total)
    }

    private fun liveSession(videoId: String): StreamSession? {
        val existing = sessions[videoId] ?: return null
        if (existing.isFailed || (existing.isCompleted && !Files.isRegularFile(existing.partFile))) {
            dispose(existing)
            return null
        }
        return existing
    }

    private fun createSession(videoId: String, extension: String): StreamSession =
        synchronized(sessionCreation) {
            sessions[videoId]?.let { existing -> if (!existing.isFailed) return existing }
            Files.createDirectories(workingDirectory)
            val partFile = workingDirectory.resolve("$videoId.part")
            try {
                Files.deleteIfExists(partFile)
            } catch (_: IOException) {
            }
            val session = StreamSession(videoId, extension, partFile)
            session.open()
            sessions[videoId] = session
            val worker = Thread({ runDownload(session) }, "prismy-stream-download-$videoId")
            worker.isDaemon = true
            session.worker = worker
            worker.start()
            session
        }

    private fun dispose(session: StreamSession) {
        synchronized(sessionCreation) {
            if (sessions[session.videoId] === session) sessions.remove(session.videoId)
        }
        session.abort()
        session.worker?.interrupt()
        try {
            Files.deleteIfExists(session.partFile)
        } catch (_: IOException) {
        }
    }

    private fun serveFromPart(
        exchange: HttpExchange,
        session: StreamSession,
        range: ResolvedRange,
        contentType: String?,
        total: Long?,
    ) {
        val start = range.start
        val end = range.endInclusive ?: total?.minus(1) ?: (session.downloaded - 1)
        if (start < 0 || end < start) {
            respondEmpty(exchange, 416)
            return
        }
        if (total != null) {
            exchange.responseHeaders.set("Content-Range", "bytes $start-$end/$total")
        }
        exchange.responseHeaders.set("Content-Type", contentType ?: DEFAULT_CONTENT_TYPE)
        exchange.responseHeaders.set("Accept-Ranges", "bytes")
        exchange.sendResponseHeaders(206, end - start + 1)
        FileChannel.open(session.partFile, StandardOpenOption.READ).use { channel ->
            val output = exchange.responseBody
            val buffer = ByteArray(config.readBufferSize)
            var position = start
            while (position <= end) {
                val chunk = minOf(buffer.size.toLong(), end - position + 1).toInt()
                val read = channel.read(ByteBuffer.wrap(buffer, 0, chunk), position)
                if (read <= 0) throw IOException("cached prefix ended unexpectedly")
                output.write(buffer, 0, read)
                position += read
            }
            output.flush()
        }
    }

    private fun streamFromDownload(
        exchange: HttpExchange,
        session: StreamSession,
        requested: ResolvedRange?,
        contentType: String?,
        total: Long?,
    ) {
        val effectiveRange = if (total != null) requested else null
        val start = effectiveRange?.start ?: 0
        val lastByte = when {
            effectiveRange?.endInclusive != null -> effectiveRange.endInclusive
            total != null -> total - 1
            else -> null
        }
        exchange.responseHeaders.set("Content-Type", contentType ?: DEFAULT_CONTENT_TYPE)
        exchange.responseHeaders.set("Accept-Ranges", "bytes")
        if (effectiveRange != null && lastByte != null && total != null) {
            exchange.responseHeaders.set("Content-Range", "bytes $start-$lastByte/$total")
        }
        val status = if (effectiveRange != null) 206 else 200
        val responseLength = if (lastByte != null) lastByte - start + 1 else 0L
        exchange.sendResponseHeaders(status, responseLength)

        var channel: FileChannel? = null
        session.beginRead()
        try {
            channel = FileChannel.open(session.partFile, StandardOpenOption.READ)
            val output = exchange.responseBody
            val buffer = ByteArray(config.readBufferSize)
            var position = start
            while (lastByte == null || position <= lastByte) {
                val downloaded = session.awaitProgress(position, config.progressPollMs)
                if (downloaded < 0) throw IOException("upstream download for ${session.videoId} terminated")
                if (downloaded <= position) {
                    if (session.isCompleted) break
                    continue
                }
                val writeEndExclusive = minOf(downloaded, lastByte?.plus(1) ?: downloaded)
                while (position < writeEndExclusive) {
                    val chunk = minOf(buffer.size.toLong(), writeEndExclusive - position).toInt()
                    val read = channel.read(ByteBuffer.wrap(buffer, 0, chunk), position)
                    if (read <= 0) throw IOException("cache prefix read stalled")
                    output.write(buffer, 0, read)
                    position += read
                }
                output.flush()
            }
            output.flush()
        } finally {
            try {
                channel?.close()
            } catch (_: IOException) {
            }
            session.endRead()
        }
    }

    private fun passThrough(exchange: HttpExchange, videoId: String, rangeHeader: String?) {
        var attempt = 0
        while (attempt < PASS_THROUGH_ATTEMPTS) {
            attempt++
            val stream = try {
                resolveBlocking(videoId)
            } catch (_: Exception) {
                respondEmpty(exchange, 502)
                return
            }
            val builder = requestBuilder(stream)
            rangeHeader?.let { builder.header("Range", it) }
            val response = try {
                client.newCall(builder.get().build()).execute()
            } catch (_: IOException) {
                if (attempt >= PASS_THROUGH_ATTEMPTS) {
                    respondEmpty(exchange, 502)
                    return
                }
                continue
            }
            response.use {
                if (it.code == HTTP_FORBIDDEN || it.code == HTTP_GONE) {
                    return@use
                }
                if (!it.isSuccessful) {
                    respondEmpty(exchange, 502)
                    return
                }
                val length = it.body.contentLength()
                exchange.responseHeaders.set("Content-Type", it.header("Content-Type") ?: DEFAULT_CONTENT_TYPE)
                exchange.responseHeaders.set("Accept-Ranges", "bytes")
                it.header("Content-Range")?.let { value -> exchange.responseHeaders.set("Content-Range", value) }
                exchange.sendResponseHeaders(it.code, if (length >= 0) length else 0L)
                copyStream(it.body.byteStream(), exchange.responseBody)
                return
            }
        }
        respondEmpty(exchange, 502)
    }

    private fun runDownload(session: StreamSession) {
        var attempt = 0
        while (attempt <= config.maxRecoveryAttempts) {
            if (session.isAborted) return
            try {
                val resumeFrom = session.downloaded
                val stream = resolveBlocking(session.videoId)
                if (session.isAborted) return
                val builder = requestBuilder(stream)
                if (resumeFrom > 0) builder.header("Range", "bytes=$resumeFrom-")
                val request = builder.get().build()
                client.newCall(request).execute().use { response ->
                    if (response.code == HTTP_FORBIDDEN || response.code == HTTP_GONE) {
                        throw UpstreamRefreshRequired(response.code)
                    }
                    if (!response.isSuccessful) {
                        throw IOException("upstream returned ${response.code}")
                    }
                    val total = totalLength(response, resumeFrom, stream) ?: stream.contentLengthBytes ?: -1
                    session.beginMetadata(response.header("Content-Type"), total)
                    val body = response.body.byteStream()
                    if (resumeFrom > 0 && response.code == HTTP_OK) {
                        val skipped = skipFully(body, resumeFrom)
                        if (skipped != resumeFrom) {
                            throw IOException("upstream ignored the resume range and ended early")
                        }
                    }
                    val buffer = ByteArray(config.downloadBufferSize)
                    while (true) {
                        if (session.isAborted) return
                        val read = body.read(buffer)
                        if (read < 0) break
                        if (!session.append(buffer, read)) return
                    }
                }
                if (session.isAborted) return
                val expected = session.contentLength
                val downloaded = session.downloaded
                if (expected >= 0 && downloaded < expected) {
                    throw IOException("upstream ended at $downloaded of $expected bytes")
                }
                if (expected < 0) session.forceContentLength(downloaded)
                completeSession(session)
                return
            } catch (_: UpstreamRefreshRequired) {
                attempt++
            } catch (_: IOException) {
                attempt++
            } catch (_: Exception) {
                attempt++
            }
            if (session.isAborted) return
            if (attempt > config.maxRecoveryAttempts) {
                session.fail()
                return
            }
            try {
                Thread.sleep(RECOVERY_PAUSE_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                session.fail()
                return
            }
        }
        session.fail()
    }

    private fun completeSession(session: StreamSession) {
        session.finish()
        val extension = StreamMimeTypes.extensionFor(session.contentType, session.extension)
        System.err.println("prismy-stream: videoId=${session.videoId} bytes=${session.downloaded} total=${session.contentLength} completed=true")
        try {
            cache.onCompleted(session.videoId, extension, session.downloaded, session.partFile)
        } catch (_: Exception) {
            // The cache port must never break an already streaming response.
        }
    }

    /** Drops completed .part files that no live response is reading; called when a track is switched. */
    fun releaseCompletedParts() {
        sessions.values.forEach { session ->
            if (session.isCompleted) session.deletePartIfUnused()
        }
    }

    private fun fetchHeadMetadata(videoId: String): UpstreamMetadata? {
        repeat(HEAD_ATTEMPTS) {
            val stream = try {
                resolveBlocking(videoId)
            } catch (_: Exception) {
                return null
            }
            val response = try {
                client.newCall(requestBuilder(stream).head().build()).execute()
            } catch (_: IOException) {
                return@repeat
            }
            try {
                if (response.code == HTTP_FORBIDDEN || response.code == HTTP_GONE) return@repeat
                if (!response.isSuccessful) return null
                val length = response.header("Content-Length")?.toLongOrNull()
                    ?: stream.contentLengthBytes
                    ?: -1L
                return UpstreamMetadata(response.header("Content-Type"), length)
            } finally {
                response.close()
            }
        }
        return null
    }

    private fun resolveBlocking(videoId: String): ResolvedStream = runBlocking { resolver.resolve(videoId, audioQualityProvider()) }

    private fun requestBuilder(stream: ResolvedStream): Request.Builder =
        Request.Builder().url(stream.url).apply {
            header("User-Agent", config.userAgent)
            config.upstreamHeaders.forEach { (name, value) -> header(name, value) }
        }

    private fun totalLength(response: Response, resumeFrom: Long, stream: ResolvedStream? = null): Long? {
        response.header("Content-Range")?.let { value ->
            CONTENT_RANGE_TOTAL.find(value)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { return it }
        }
        // googlevideo POST responses may omit Content-Length; clen in the signed URL is authoritative.
        val clen = response.request.url.queryParameter("clen")?.toLongOrNull()
            ?: stream?.url?.let { java.net.URI(it).rawQuery }
                ?.split('&')?.firstOrNull { it.startsWith("clen=") }?.substringAfter('=')?.toLongOrNull()
        val bodyLength = response.body.contentLength()
        if (bodyLength >= 0) return if (response.code == HTTP_PARTIAL_CONTENT) resumeFrom + bodyLength else bodyLength
        return clen
    }

    private fun skipFully(input: InputStream, count: Long): Long {
        val buffer = ByteArray(config.downloadBufferSize)
        var remaining = count
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) break
            remaining -= read
        }
        return count - remaining
    }

    private fun copyStream(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(config.readBufferSize)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
        }
        output.flush()
    }

    private fun respondEmpty(exchange: HttpExchange, status: Int) {
        exchange.sendResponseHeaders(status, -1)
    }

    private fun videoIdFrom(path: String?): String? {
        if (path == null || !path.startsWith(STREAM_PREFIX)) return null
        val videoId = path.substring(STREAM_PREFIX.length)
        if (videoId.isEmpty() || videoId.contains('/')) return null
        return videoId
    }

    private fun queryParameter(rawQuery: String?, name: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        for (part in rawQuery.split('&')) {
            val key = part.substringBefore('=')
            if (key == name) return part.substringAfter('=', "")
        }
        return null
    }

    private fun deleteStaleParts() {
        if (!Files.isDirectory(workingDirectory)) return
        try {
            Files.newDirectoryStream(workingDirectory, "*.part").use { stream ->
                stream.forEach { file ->
                    try {
                        Files.deleteIfExists(file)
                    } catch (_: IOException) {
                    }
                }
            }
        } catch (_: IOException) {
        }
    }

    private class UpstreamMetadata(val contentType: String?, val contentLength: Long)

    private class UpstreamRefreshRequired(val statusCode: Int) : Exception()

    private class StreamSession(
        val videoId: String,
        val extension: String,
        val partFile: Path,
    ) {
        private val lock = ReentrantLock()
        private val changed = lock.newCondition()
        private var writer: FileChannel? = null

        @Volatile
        var worker: Thread? = null

        @Volatile
        var contentType: String? = null

        @Volatile
        var contentLength: Long = -1

        @Volatile
        var downloaded: Long = 0

        @Volatile
        var completed: Boolean = false

        @Volatile
        var failed: Boolean = false

        @Volatile
        var aborted: Boolean = false

        private val readerCount = java.util.concurrent.atomic.AtomicInteger(0)

        @Volatile
        var metadataReady: Boolean = false

        val isCompleted: Boolean get() = completed

        val isFailed: Boolean get() = failed

        val isAborted: Boolean get() = aborted

        fun open() {
            lock.withLock {
                if (writer != null) return
                writer = FileChannel.open(
                    partFile,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.READ,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                )
            }
        }

        fun beginMetadata(type: String?, length: Long) {
            lock.withLock {
                if (metadataReady) return
                contentType = type
                contentLength = length
                metadataReady = true
                changed.signalAll()
            }
        }

        fun forceContentLength(length: Long) {
            lock.withLock {
                contentLength = length
                metadataReady = true
                changed.signalAll()
            }
        }

        fun append(buffer: ByteArray, length: Int): Boolean = lock.withLock {
            val currentWriter = writer ?: return false
            var written = 0
            while (written < length) {
                val count = currentWriter.write(
                    ByteBuffer.wrap(buffer, written, length - written),
                    downloaded + written,
                )
                if (count <= 0) throw IOException("part file stopped accepting data")
                written += count
            }
            downloaded += length
            changed.signalAll()
            true
        }

        fun beginRead() {
            readerCount.incrementAndGet()
        }

        fun endRead() {
            readerCount.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
        }

        fun deletePartIfUnused() {
            if (readerCount.get() == 0) {
                try {
                    java.nio.file.Files.deleteIfExists(partFile)
                } catch (_: IOException) {
                }
            }
        }

        fun finish() {
            lock.withLock {
                if (completed) return
                completed = true
                closeWriterLocked()
                changed.signalAll()
            }
        }

        fun fail() {
            lock.withLock {
                failed = true
                closeWriterLocked()
                changed.signalAll()
            }
        }

        fun abort() {
            lock.withLock {
                aborted = true
                closeWriterLocked()
                changed.signalAll()
            }
        }

        fun metadataOrNull(): UpstreamMetadata? = lock.withLock {
            if (!metadataReady) null else UpstreamMetadata(contentType, contentLength)
        }

        fun awaitMetadata(): UpstreamMetadata? {
            lock.withLock {
                val deadline = System.nanoTime() + METADATA_TIMEOUT_NANOS
                while (!metadataReady && !failed && !aborted && !completed) {
                    val remaining = deadline - System.nanoTime()
                    if (remaining <= 0) return null
                    changed.await(remaining, TimeUnit.NANOSECONDS)
                }
                return if (metadataReady && !failed) UpstreamMetadata(contentType, contentLength) else null
            }
        }

        fun awaitProgress(cursor: Long, pollMs: Long): Long = lock.withLock {
            while (downloaded <= cursor && !completed && !failed && !aborted) {
                changed.await(pollMs, TimeUnit.MILLISECONDS)
            }
            when {
                aborted || failed -> -1L
                else -> downloaded
            }
        }

        fun prefixCovers(range: ResolvedRange, total: Long?): Boolean = lock.withLock {
            val lastByte = range.endInclusive ?: total?.minus(1) ?: return false
            downloaded > lastByte && Files.isRegularFile(partFile)
        }

        private fun closeWriterLocked() {
            try {
                writer?.close()
            } catch (_: IOException) {
            }
            writer = null
        }

        private companion object {
            const val METADATA_TIMEOUT_NANOS = 60_000_000_000L
        }
    }

    private companion object {
        val LOOPBACK_ADDRESS = java.net.InetAddress.getByName("127.0.0.1")
        const val STREAM_PREFIX = "/stream/"
        const val DEFAULT_CONTENT_TYPE = "application/octet-stream"
        const val HTTP_OK = 200
        const val HTTP_PARTIAL_CONTENT = 206
        const val HTTP_FORBIDDEN = 403
        const val HTTP_GONE = 410
        const val PASS_THROUGH_ATTEMPTS = 2
        const val HEAD_ATTEMPTS = 2
        const val RECOVERY_PAUSE_MS = 100L
        val CONTENT_RANGE_TOTAL = Regex("""/(\d+)\s*$""")
    }
}

internal data class RequestedRange(
    val start: Long?,
    val endInclusive: Long?,
    val suffixLength: Long?,
) {
    fun startsAtZero(): Boolean = start == 0L

    fun resolve(total: Long?): ResolvedRange? {
        if (suffixLength != null) {
            val knownTotal = total ?: return null
            if (knownTotal <= 0) return null
            val length = suffixLength.coerceAtMost(knownTotal)
            return ResolvedRange(knownTotal - length, knownTotal - 1)
        }
        val from = start ?: return null
        if (total != null && from >= total) return null
        val lastByte = when {
            endInclusive != null && total != null -> minOf(endInclusive, total - 1)
            endInclusive != null -> endInclusive
            total != null -> total - 1
            else -> return null
        }
        if (lastByte < from) return null
        return ResolvedRange(from, lastByte)
    }
}

internal data class ResolvedRange(val start: Long, val endInclusive: Long?)

internal object HttpRanges {

    fun parse(headerValue: String?): RequestedRange? {
        val raw = headerValue?.trim() ?: return null
        if (!raw.startsWith("bytes=", ignoreCase = true)) return null
        val spec = raw.substring(raw.indexOf('=') + 1).trim()
        if (spec.isEmpty() || spec.contains(',')) return null
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val first = spec.substring(0, dash).trim()
        val second = spec.substring(dash + 1).trim()
        if (first.isEmpty()) {
            val suffix = second.toLongOrNull() ?: return null
            if (suffix <= 0) return null
            return RequestedRange(start = null, endInclusive = null, suffixLength = suffix)
        }
        val start = first.toLongOrNull() ?: return null
        if (start < 0) return null
        val end = if (second.isEmpty()) null else (second.toLongOrNull() ?: return null)
        if (end != null && end < start) return null
        return RequestedRange(start = start, endInclusive = end, suffixLength = null)
    }
}
