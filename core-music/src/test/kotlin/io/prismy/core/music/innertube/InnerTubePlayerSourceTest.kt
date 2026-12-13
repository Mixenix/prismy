package io.prismy.core.music.innertube

import io.prismy.core.music.AudioQuality
import io.prismy.core.music.StreamSource
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InnerTubePlayerSourceTest {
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
        youtubeBaseUrl = server.url("/").toString().trimEnd('/'),
    )

    private fun source(): InnerTubePlayerSource {
        val settings = settings()
        val http = InnerTubeHttp(client, InnerTubeBootstrap(client, settings, clock), settings)
        return InnerTubePlayerSource(http, clock)
    }

    @Test
    fun `selects preferred webm audio stream`() = runTest {
        server.enqueue(MockResponse().setBody(HOME_HTML))
        server.enqueue(MockResponse().setBody(PLAYER_JSON))

        val stream = requireNotNull(source().resolve("vid00000001", AudioQuality.STANDARD))

        assertEquals("vid00000001", stream.videoId)
        assertEquals("audio/webm; codecs=\"opus\"", stream.mimeType)
        assertEquals("opus", stream.codec)
        assertEquals(136, stream.bitrateKbps)
        assertEquals(251, stream.itag)
        assertEquals(StreamSource.INNERTUBE_ANDROID_VR, stream.source)
        assertTrue(stream.expiresAt.isAfter(clock.instant()))

        server.takeRequest() // homepage
        val playerRequest = server.takeRequest()
        val body = Json.parseToJsonElement(playerRequest.body.readUtf8()).jsonObject
        val clientContext = body["context"]!!.jsonObject["client"]!!.jsonObject
        assertEquals("ANDROID_VR", clientContext["clientName"]!!.jsonPrimitive.content)
        assertEquals("US", clientContext["gl"]!!.jsonPrimitive.content)
        assertEquals("ru", clientContext["hl"]!!.jsonPrimitive.content)
        assertEquals("vid00000001", body["videoId"]!!.jsonPrimitive.content)
    }

    @Test
    fun `login required player response returns null`() = runTest {
        server.enqueue(MockResponse().setBody(HOME_HTML))
        server.enqueue(
            MockResponse().setBody(
                """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Please sign in"},"streamingData":{}}""",
            ),
        )

        assertNull(source().resolve("vid00000001", AudioQuality.STANDARD))
    }

    private companion object {
        const val HOME_HTML = """
            <script>ytcfg.set({"INNERTUBE_API_KEY":"k","INNERTUBE_CLIENT_VERSION":"1.0.0","VISITOR_DATA":"v"});</script>
        """

        const val PLAYER_JSON = """
        {"playabilityStatus":{"status":"OK"},
         "streamingData":{"adaptiveFormats":[
           {"itag":251,"url":"https://media.invalid/audio.webm?expire=2000000000","mimeType":"audio/webm; codecs=\"opus\"","bitrate":136544,"contentLength":"123456"},
           {"itag":140,"url":"https://media.invalid/audio.m4a?expire=2000000000","mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":130677}
         ]},
         "videoDetails":{"videoId":"vid00000001","title":"Hello","author":"Adele","lengthSeconds":"296"}}
        """
    }
}
