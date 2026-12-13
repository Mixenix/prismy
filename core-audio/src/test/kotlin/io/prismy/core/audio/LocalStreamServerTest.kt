package io.prismy.core.audio

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import java.io.InputStream
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalStreamServerTest {

    private lateinit var tempDirectory: Path
    private lateinit var upstream: MockWebServer
    private lateinit var resolver: FakeStreamResolver
    private lateinit var cache: RecordingStreamCachePort
    private lateinit var server: DefaultLocalStreamServer
    private lateinit var httpClient: OkHttpClient

    @BeforeTest
    fun setUp() {
        tempDirectory = Files.createTempDirectory("prismy-stream")
        upstream = MockWebServer().apply { start() }
        resolver = FakeStreamResolver(urlProvider = { videoId -> upstream.url("/audio/$videoId").toString() })
        cache = RecordingStreamCachePort()
        httpClient = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
        server = DefaultLocalStreamServer(
            client = httpClient,
            resolver = resolver,
            workingDirectory = tempDirectory.resolve("tmp"),
            cache = cache,
        )
    }

    @AfterTest
    fun tearDown() {
        try {
            runBlocking { server.stop() }
        } catch (_: Exception) {
        }
        try {
            upstream.shutdown()
        } catch (_: Exception) {
        }
        tempDirectory.toFile().deleteRecursively()
    }

    private fun syntheticBody(size: Int): ByteArray =
        ByteArray(size) { index -> ((index * 31 + 7) % 256).toByte() }

    private fun bodyBuffer(bytes: ByteArray): Buffer = Buffer().write(bytes)

    private fun startServer(): Int = runBlocking { server.start() }

    private fun execute(url: String, range: String? = null): Pair<Int, ByteArray> {
        val builder = Request.Builder().url(url)
        range?.let { builder.header("Range", it) }
        httpClient.newCall(builder.get().build()).execute().use { response ->
            return response.code to response.body.bytes()
        }
    }

    private fun executeHead(url: String): okhttp3.Response =
        httpClient.newCall(Request.Builder().url(url).head().build()).execute()

    @Test
    fun `full download publishes the cache only after the whole body was written`() {
        val body = syntheticBody(16 * 1024)
        upstream.enqueue(
            MockResponse()
                .setHeader("Content-Type", "audio/webm")
                .setBody(bodyBuffer(body))
                .throttleBody(1_024, 50, TimeUnit.MILLISECONDS),
        )
        startServer()
        val url = server.urlFor("cachehit", "webm")

        var partial = ByteArray(0)
        httpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
            assertEquals(200, response.code)
            assertEquals("audio/webm", response.header("Content-Type"))
            val stream: InputStream = response.body.byteStream()
            partial = stream.readNBytes(256)
            assertEquals(256, partial.size)
            Thread.sleep(100)
            assertTrue(cache.completions.isEmpty(), "cache must not be published before completion")
            val rest = stream.readBytes()
            partial += rest
        }

        assertContentEquals(body, partial)
        awaitUntil(5_000) { cache.completions.size == 1 }
        val completion = cache.completions.single()
        assertEquals("cachehit", completion.videoId)
        assertEquals("webm", completion.extension)
        assertEquals(body.size.toLong(), completion.sizeBytes)
        assertContentEquals(body, completion.content)
    }

    @Test
    fun `range inside the downloaded prefix is served from the part file`() {
        val body = syntheticBody(8 * 1024)
        upstream.enqueue(
            MockResponse().setHeader("Content-Type", "audio/webm").setBody(bodyBuffer(body)),
        )
        startServer()
        val url = server.urlFor("rangehit", "webm")

        val (status, full) = execute(url)
        assertEquals(200, status)
        assertContentEquals(body, full)
        awaitUntil(5_000) { cache.completions.size == 1 }

        val (rangeStatus, slice) = execute(url, range = "bytes=1000-1999")

        assertEquals(206, rangeStatus)
        assertContentEquals(body.copyOfRange(1000, 2000), slice)
        assertEquals(1, upstream.requestCount)

        val (suffixStatus, suffix) = execute(url, range = "bytes=-16")
        assertEquals(206, suffixStatus)
        assertContentEquals(body.copyOfRange(body.size - 16, body.size), suffix)
        assertEquals(1, upstream.requestCount)
    }

    @Test
    fun `range beyond the downloaded prefix is passed through upstream and not cached`() {
        val body = syntheticBody(64 * 1024)
        upstream.enqueue(
            MockResponse()
                .setHeader("Content-Type", "audio/webm")
                .setBody(bodyBuffer(body))
                .throttleBody(2_048, 100, TimeUnit.MILLISECONDS),
        )
        val start = body.size - 1_000
        val end = body.size - 1
        val slice = body.copyOfRange(start, end + 1)
        upstream.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Type", "audio/webm")
                .setHeader("Content-Range", "bytes $start-$end/${body.size}")
                .setBody(bodyBuffer(slice)),
        )
        startServer()
        val url = server.urlFor("tailrange", "webm")

        val (headStatus, head) = execute(url, range = "bytes=0-1023")
        assertEquals(206, headStatus)
        assertContentEquals(body.copyOfRange(0, 1024), head)

        val partFile = tempDirectory.resolve("tmp").resolve("tailrange.part")
        awaitUntil(5_000) { Files.exists(partFile) && Files.size(partFile) >= 2_048 }
        assertTrue(Files.size(partFile) < start, "prefix must still be shorter than the requested range")

        val (rangeStatus, tail) = execute(url, range = "bytes=$start-$end")

        assertEquals(206, rangeStatus)
        assertContentEquals(slice, tail)
        assertTrue(cache.completions.isEmpty())
        val downloadRequest = requireNotNull(upstream.takeRequest(5, TimeUnit.SECONDS))
        val passThroughRequest = requireNotNull(upstream.takeRequest(5, TimeUnit.SECONDS))
        assertEquals(null, downloadRequest.getHeader("Range"))
        assertEquals("bytes=$start-$end", passThroughRequest.getHeader("Range"))
    }

    @Test
    fun `early client disconnect keeps the background download alive`() {
        val body = syntheticBody(32 * 1024)
        upstream.enqueue(
            MockResponse()
                .setHeader("Content-Type", "audio/webm")
                .setBody(bodyBuffer(body))
                .throttleBody(2_048, 100, TimeUnit.MILLISECONDS),
        )
        val port = startServer()
        val url = server.urlFor("brokenpipe", "webm")

        Socket("127.0.0.1", port).use { socket ->
            val request = "GET /stream/brokenpipe?ext=webm HTTP/1.1\r\n" +
                "Host: 127.0.0.1\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().apply {
                write(request.toByteArray())
                flush()
            }
            Thread.sleep(150)
        }

        awaitUntil(10_000) { cache.completions.size == 1 }
        val completion = cache.completions.single()
        assertContentEquals(body, completion.content)

        val (status, full) = execute(url)
        assertEquals(200, status)
        assertContentEquals(body, full)
        assertEquals(1, upstream.requestCount)
    }

    @Test
    fun `head exposes upstream metadata without starting a download`() {
        upstream.enqueue(
            MockResponse()
                .setHeader("Content-Type", "audio/webm")
                .setHeader("Content-Length", "4096"),
        )
        startServer()
        val url = server.urlFor("headtrack", "webm")

        executeHead(url).use { response ->
            assertEquals(200, response.code)
            assertEquals("4096", response.header("Content-Length"))
            assertEquals("audio/webm", response.header("Content-Type"))
            assertEquals("bytes", response.header("Accept-Ranges"))
        }

        assertTrue(cache.completions.isEmpty())
        assertFalse(Files.exists(tempDirectory.resolve("tmp").resolve("headtrack.part")))
        val upstreamRequest = requireNotNull(upstream.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("HEAD", upstreamRequest.method)
    }

    @Test
    fun `upstream 403 is retried with a freshly resolved url`() {
        val body = syntheticBody(4 * 1024)
        upstream.enqueue(MockResponse().setResponseCode(403))
        upstream.enqueue(
            MockResponse().setHeader("Content-Type", "audio/webm").setBody(bodyBuffer(body)),
        )
        startServer()
        val url = server.urlFor("recover", "webm")

        val (status, downloaded) = execute(url)

        assertEquals(200, status)
        assertContentEquals(body, downloaded)
        awaitUntil(5_000) { cache.completions.size == 1 }
        assertEquals(2, resolver.resolvedVideoIds.size)
    }

    @Test
    fun `url for requires a started server`() {
        assertFailsWith<IllegalStateException> { server.urlFor("track", "webm") }
    }

    @Test
    fun `stop is idempotent`() = runBlocking {
        server.stop()
        server.stop()
    }
}
