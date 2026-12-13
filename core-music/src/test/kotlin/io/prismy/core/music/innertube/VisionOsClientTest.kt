package io.prismy.core.music.innertube

import io.prismy.core.music.AudioQuality
import io.prismy.core.music.StreamSource
import kotlinx.coroutines.test.runTest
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VisionOsClientTest {
    private lateinit var server: MockWebServer
    private val http = OkHttpClient.Builder().build()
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

    private fun baseUrl() = server.url("/youtubei/v1/").toString()

    @Test
    fun `resolves audio directly with visionOS client`() = runTest {
        server.enqueue(MockResponse().setBody(VISITOR_JSON))
        server.enqueue(MockResponse().setBody(PLAYER_JSON))
        val source = VisionOsStreamSource(VisionOsClient(http, baseUrl = baseUrl()), clock)

        val stream = assertNotNull(source.resolve("vid1", AudioQuality.STANDARD))

        assertEquals(StreamSource.INNERTUBE_VISIONOS, stream.source)
        assertEquals(251, stream.itag)
        assertEquals(136, stream.bitrateKbps)
        val visitorRequest = server.takeRequest()
        assertTrue(visitorRequest.path!!.endsWith("/visitor_id?prettyPrint=false"))
        val playerRequest = server.takeRequest()
        assertEquals("101", playerRequest.getHeader("X-YouTube-Client-Name"))
        assertEquals("1.02", playerRequest.getHeader("X-YouTube-Client-Version"))
        assertTrue(playerRequest.body.readUtf8().contains("\"clientName\":\"VISIONOS\""))
    }

    @Test
    fun `refreshes visitor once after a bot check`() = runTest {
        server.enqueue(MockResponse().setBody(VISITOR_JSON))
        server.enqueue(MockResponse().setBody(BOT_JSON))
        server.enqueue(MockResponse().setBody(VISITOR_JSON))
        server.enqueue(MockResponse().setBody(PLAYER_JSON))
        val source = VisionOsStreamSource(VisionOsClient(http, baseUrl = baseUrl()), clock)

        val stream = assertNotNull(source.resolve("vid1", AudioQuality.STANDARD))

        assertEquals(StreamSource.INNERTUBE_VISIONOS, stream.source)
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `ciphered or n-parameter formats are rejected`() = runTest {
        server.enqueue(MockResponse().setBody(VISITOR_JSON))
        server.enqueue(MockResponse().setBody(PLAYER_N_JSON))
        val source = VisionOsStreamSource(VisionOsClient(http, baseUrl = baseUrl()), clock)

        assertNull(source.resolve("vid1", AudioQuality.STANDARD))
    }

    private companion object {
        const val VISITOR_JSON = """{"responseContext":{"visitorData":"visitor-1"}}"""
        const val BOT_JSON = """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}"""
        const val PLAYER_JSON = """
        {"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[
          {"itag":251,"url":"https://media.invalid/audio.webm?expire=2000000000","mimeType":"audio/webm; codecs=\"opus\"","bitrate":136544,"contentLength":"100"}
        ]}}
        """
        const val PLAYER_N_JSON = """
        {"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[
          {"itag":251,"url":"https://media.invalid/audio.webm?expire=2000000000&n=abc","mimeType":"audio/webm; codecs=\"opus\"","bitrate":136544}
        ]}}
        """
    }
}
