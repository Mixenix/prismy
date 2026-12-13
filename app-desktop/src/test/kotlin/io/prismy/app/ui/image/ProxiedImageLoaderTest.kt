package io.prismy.app.ui.image

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.jetbrains.skia.Color as SkiaColor
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Surface
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ProxiedImageLoaderTest {
    @TempDir
    lateinit var root: Path
    private lateinit var server: MockWebServer

    @BeforeTest
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @AfterTest
    fun tearDown() {
        server.shutdown()
    }

    private fun png(): ByteArray {
        val surface = Surface.makeRasterN32Premul(8, 8)
        surface.canvas.drawPaint(Paint().apply { color = SkiaColor.makeRGB(180, 40, 90) })
        return surface.makeImageSnapshot().encodeToData()!!.bytes
    }

    private fun loader() = ProxiedImageLoader(OkHttpClient(), { root }, sleep = {})

    @Test
    fun `local cache wins over the network`() = runBlocking {
        val covers = root.resolve("covers")
        Files.createDirectories(covers)
        Files.write(covers.resolve("local-id.png"), png())
        val loaded = loader().load("local-id", "${server.url("/cover.jpg")}")
        assertNotNull(loaded)
        assertNull(server.takeRequest(100, java.util.concurrent.TimeUnit.MILLISECONDS))
    }

    @Test
    fun `downloads through the injected client and caches in memory`() = runBlocking {
        server.enqueue(MockResponse().setBody(okio.Buffer().write(png())))
        val loader = loader()
        val url = server.url("/cover.jpg").toString()

        val first = loader.load("remote-id", url)
        assertNotNull(first)
        assertSame(first, loader.peek("remote-id", url))
        assertNotNull(loader.load("remote-id", url))
        assertNotNull(server.takeRequest())
        assertTrue(Files.isRegularFile(root.resolve("covers/remote-id.png")))
    }

    @Test
    fun `failed response returns null without crashing`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(500))
        val loader = loader()

        assertNull(loader.load("bad-id", server.url("/missing.jpg").toString()))
    }
}
