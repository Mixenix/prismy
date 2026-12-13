package io.prismy.core.music.innertube

import io.prismy.core.music.AudioQuality
import io.prismy.core.music.ResolvedStream
import io.prismy.core.music.SearchFilter
import io.prismy.core.music.Track
import io.prismy.core.music.newpipe.NewPipeGateway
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
import kotlin.test.assertTrue

class InnerTubeMusicApiTest {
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

    private fun api(fallback: NewPipeGateway? = null): InnerTubeMusicApi {
        val settings = settings()
        val http = InnerTubeHttp(client, InnerTubeBootstrap(client, settings, clock), settings)
        return InnerTubeMusicApi(http, fallback)
    }

    @Test
    fun `search maps results and sends web remix headers`() = runTest {
        server.enqueue(MockResponse().setBody(HOME_HTML))
        server.enqueue(MockResponse().setBody(SEARCH_JSON))

        val result = api().search("adele hello", SearchFilter.SONGS)

        assertEquals(1, result.tracks.size)
        val track = result.tracks.single()
        assertEquals("vid00000001", track.videoId)
        assertEquals("Hello", track.title)
        assertEquals(listOf("Adele"), track.artists)
        assertEquals("25", track.album)
        assertEquals(296, track.durationSeconds)
        assertEquals("https://img.invalid/cover.jpg", track.thumbnailUrl)

        server.takeRequest() // homepage
        val searchRequest = server.takeRequest()
        assertTrue(searchRequest.path!!.contains("/youtubei/v1/search"))
        assertEquals("test-agent", searchRequest.getHeader("User-Agent"))
        assertEquals("67", searchRequest.getHeader("X-YouTube-Client-Name"))
        assertEquals("visitor-data-1", searchRequest.getHeader("X-Goog-Visitor-Id"))
        val body = Json.parseToJsonElement(searchRequest.body.readUtf8()).jsonObject
        val context = body["context"]!!.jsonObject["client"]!!.jsonObject
        assertEquals("US", context["gl"]!!.jsonPrimitive.content)
        assertEquals("ru", context["hl"]!!.jsonPrimitive.content)
        assertEquals("visitor-data-1", context["visitorData"]!!.jsonPrimitive.content)
        assertEquals("EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D", body["params"]!!.jsonPrimitive.content)
    }

    @Test
    fun `empty search falls back to newpipe`() = runTest {
        server.enqueue(MockResponse().setBody(HOME_HTML))
        server.enqueue(MockResponse().setBody("""{"contents":{}}"""))
        val fallback = FakeGateway()

        val result = api(fallback).search("adele", SearchFilter.ALL)

        assertEquals(1, fallback.searchCalls)
        assertEquals("fallback-video", result.tracks.single().videoId)
    }

    @Test
    fun `track falls back to oembed when player is login required`() = runTest {
        server.enqueue(MockResponse().setBody(HOME_HTML))
        server.enqueue(
            MockResponse().setBody(
                """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"bot check"}}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"title":"Hello","author_name":"Adele - Topic","thumbnail_url":"https://img.invalid/oembed.jpg"}""",
            ),
        )

        val track = requireNotNull(api().track("vid00000001"))

        assertEquals("Hello", track.title)
        assertEquals(listOf("Adele"), track.artists)
        assertEquals("https://img.invalid/oembed.jpg", track.thumbnailUrl)
        server.takeRequest() // homepage
        server.takeRequest() // player
        val oembedRequest = server.takeRequest()
        assertTrue(oembedRequest.path!!.startsWith("/oembed"))
    }

    @Test
    fun `suggestions are parsed`() = runTest {
        server.enqueue(MockResponse().setBody(HOME_HTML))
        server.enqueue(MockResponse().setBody(SUGGESTIONS_JSON))

        val suggestions = api().suggestions("adele")

        assertEquals(listOf("adele hello", "adele someone like you"), suggestions.map { it.text })
    }

    private class FakeGateway : NewPipeGateway {
        var searchCalls = 0

        override suspend fun search(query: String, filter: SearchFilter, limit: Int): List<Track> {
            searchCalls++
            return listOf(Track(videoId = "fallback-video", title = "Fallback", artists = listOf("X")))
        }

        override suspend fun suggestions(query: String): List<String> = emptyList()

        override suspend fun track(videoId: String): Track? = null

        override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream? = null
    }

    private companion object {
        const val HOME_HTML = """
            <script>ytcfg.set({"INNERTUBE_API_KEY":"k","INNERTUBE_CLIENT_VERSION":"1.0.0","VISITOR_DATA":"visitor-data-1"});</script>
        """

        const val SEARCH_JSON = """
        {"contents":{"sectionListRenderer":{"contents":[{"musicShelfRenderer":{"contents":[
          {"musicResponsiveListItemRenderer":{
            "playlistItemData":{"videoId":"vid00000001"},
            "flexColumns":[
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Hello"}]}}},
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[
                {"text":"Adele"},{"text":" • "},{"text":"25"},{"text":" • "},{"text":"4:56"}]}}},
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"3.5B plays"}]}}}
            ],
            "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[
              {"url":"https://img.invalid/cover.jpg","width":60,"height":60}]}}}
          }}
        ]}}]}}}
        """

        const val SUGGESTIONS_JSON = """
        {"contents":[{"searchSuggestionsSectionRenderer":{"contents":[
          {"searchSuggestionRenderer":{"suggestion":{"runs":[{"text":"adele hello"}]}}},
          {"searchSuggestionRenderer":{"suggestion":{"runs":[{"text":"adele someone like you"}]}}}
        ]}}]}
        """
    }
}
