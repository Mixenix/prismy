package io.prismy.core.music.innertube

import io.prismy.core.music.MusicError
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class InnerTubeBootstrapTest {
    private lateinit var server: MockWebServer
    private val client = OkHttpClient.Builder().build()
    private val clock = Clock.fixed(Instant.parse("2026-12-13T12:00:00Z"), ZoneOffset.UTC)

    @BeforeTest
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @AfterTest
    fun tearDown() {
        server.shutdown()
    }

    private fun settings() = MusicClientSettings(
        gl = "US",
        hl = "ru",
        userAgent = "test-agent",
        musicBaseUrl = server.url("/").toString().trimEnd('/'),
        sessionTtlSeconds = 600,
    )

    @Test
    fun `parses ytcfg and caches the session`() = kotlinx.coroutines.test.runTest {
        server.enqueue(MockResponse().setBody(HOME_HTML))
        val bootstrap = InnerTubeBootstrap(client, settings(), clock)

        val first = bootstrap.session()
        val second = bootstrap.session()

        assertEquals("test-api-key", first.apiKey)
        assertEquals("1.20261208.11.00", first.clientVersion)
        assertEquals("visitor-data-1", first.visitorData)
        assertEquals(first, second)
        assertEquals(1, server.requestCount)
        val request = server.takeRequest()
        assertEquals("test-agent", request.getHeader("User-Agent"))
    }

    @Test
    fun `invalidated session is fetched again`() = kotlinx.coroutines.test.runTest {
        server.enqueue(MockResponse().setBody(HOME_HTML))
        server.enqueue(MockResponse().setBody(HOME_HTML))
        val bootstrap = InnerTubeBootstrap(client, settings(), clock)
        bootstrap.session()

        bootstrap.invalidate()
        bootstrap.session()

        assertEquals(2, server.requestCount)
    }

    @Test
    fun `http 403 maps to region blocked`() = kotlinx.coroutines.test.runTest {
        server.enqueue(MockResponse().setResponseCode(403))
        val bootstrap = InnerTubeBootstrap(client, settings(), clock)

        assertFailsWith<MusicError.RegionBlocked> { bootstrap.session() }
    }

    @Test
    fun `missing ytcfg fails parsing`() = kotlinx.coroutines.test.runTest {
        server.enqueue(MockResponse().setBody("<html>no config</html>"))
        val bootstrap = InnerTubeBootstrap(client, settings(), clock)

        assertFailsWith<MusicError.ParsingFailed> { bootstrap.session() }
    }

    @Test
    fun `response without visitor data still yields a session`() = kotlinx.coroutines.test.runTest {
        server.enqueue(
            MockResponse().setBody(
                """<script>ytcfg.set({"INNERTUBE_API_KEY":"k","INNERTUBE_CLIENT_VERSION":"1.0.0"});</script>""",
            ),
        )
        val session = InnerTubeBootstrap(client, settings(), clock).session()

        assertTrue(session.visitorData.isEmpty())
    }

    private companion object {
        const val HOME_HTML = """
            <html><body>
            <script>ytcfg.set({"INNERTUBE_API_KEY":"test-api-key","INNERTUBE_CLIENT_VERSION":"1.20261208.11.00","VISITOR_DATA":"visitor-data-1","INNERTUBE_CONTEXT_CLIENT_NAME":67});</script>
            <script>ytcfg.set({"INNERTUBE_API_VERSION":"v1","HL":"ru"});</script>
            </body></html>
        """
    }
}
