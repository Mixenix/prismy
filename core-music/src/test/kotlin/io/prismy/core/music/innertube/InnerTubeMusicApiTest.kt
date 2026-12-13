package io.prismy.core.music.innertube

import io.prismy.core.music.AudioQuality
import io.prismy.core.music.Playlist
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

    private fun api(
        fallback: NewPipeGateway? = null,
        account: io.prismy.core.music.auth.GoogleAuthProvider? = null,
    ): InnerTubeMusicApi {
        val settings = settings()
        val http = InnerTubeHttp(client, InnerTubeBootstrap(client, settings, clock), settings, account)
        return InnerTubeMusicApi(http, fallback, account)
    }

    private object AuthenticatedProvider : io.prismy.core.music.auth.GoogleAuthProvider {
        override fun status(): io.prismy.core.music.auth.GoogleAccountStatus =
            io.prismy.core.music.auth.GoogleAccountStatus.Authenticated("Amir")

        override fun authHeaders(now: java.time.Instant?) = null

        override fun cookieHeader(): String? = null

        override fun markSessionExpired() = Unit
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
    fun `parses home shelves with songs and playlists`() = runTest {
        server.enqueue(MockResponse().setBody(HOME_HTML))
        server.enqueue(MockResponse().setBody(HOME_JSON))

        val sections = api().home()

        assertEquals("Quick picks", sections.single().title)
        assertTrue(sections.single().items.any { it is io.prismy.core.music.MediaItem.Song })
        assertTrue(sections.single().items.any { it is io.prismy.core.music.MediaItem.PlaylistRef })
    }

    @Test
    fun `parses album with immersive header`() = runTest {
        server.enqueue(MockResponse().setBody(HOME_HTML))
        server.enqueue(MockResponse().setBody(ALBUM_JSON))

        val page = api().album("MPREbAlbum")

        assertEquals("Album X", page.album.title)
        assertEquals("album-track", page.tracks.single().videoId)
    }

    @Test
    fun `parses artist with visual header and top tracks`() = runTest {
        server.enqueue(MockResponse().setBody(HOME_HTML))
        server.enqueue(MockResponse().setBody(ARTIST_JSON))

        val page = api().artist("UCartist")

        assertEquals("Artist X", page.artist.name)
        assertEquals("artist-track", page.topTracks.single().videoId)
    }

    @Test
    fun `parses playlist with VL prefix`() = runTest {
        server.enqueue(MockResponse().setBody(HOME_HTML))
        server.enqueue(MockResponse().setBody(PLAYLIST_PAGE_JSON))

        val page = api().playlist("PLone")

        assertEquals("Playlist One", page.playlist.title)
        assertEquals("playlist-track", page.tracks.single().videoId)
        server.takeRequest()
        val request = server.takeRequest()
        assertTrue(request.body.readUtf8().contains("VLPLone"))
    }

    @Test
    fun `parses next radio panel`() = runTest {
        server.enqueue(MockResponse().setBody(HOME_HTML))
        server.enqueue(MockResponse().setBody(NEXT_JSON))

        val radio = api().radio("seed-video")

        assertEquals("radio-video", radio.single().videoId)
    }

    @Test
    fun `reads liked tracks from the account playlist`() = runTest {
        server.enqueue(MockResponse().setBody(HOME_HTML))
        server.enqueue(MockResponse().setBody(LIKED_JSON))
        val api = api(account = AuthenticatedProvider)

        val tracks = api.likedTracks()

        assertEquals(listOf("liked-video"), tracks.map(Track::videoId))
        server.takeRequest()
        val request = server.takeRequest()
        assertTrue(request.body.readUtf8().contains("VLLM"))
    }

    @Test
    fun `follows liked tracks continuation`() = runTest {
        server.enqueue(MockResponse().setBody(HOME_HTML))
        server.enqueue(MockResponse().setBody(LIKED_PAGE_ONE))
        server.enqueue(MockResponse().setBody(LIKED_PAGE_TWO))
        val api = api(account = AuthenticatedProvider)

        val tracks = api.likedTracks()

        assertEquals(listOf("liked-one", "liked-two"), tracks.map(Track::videoId))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `reads account playlists`() = runTest {
        server.enqueue(MockResponse().setBody(HOME_HTML))
        server.enqueue(MockResponse().setBody(PLAYLISTS_JSON))
        val api = api(account = AuthenticatedProvider)

        val playlists = api.userPlaylists()

        assertEquals(listOf("Playlist One"), playlists.map(Playlist::title))
        assertEquals("VLPLplaylist", playlists.single().id)
    }

    @Test
    fun `sends like and unlike to YouTube Music`() = runTest {
        server.enqueue(MockResponse().setBody(HOME_HTML))
        server.enqueue(MockResponse().setBody("{}"))
        val api = api(account = AuthenticatedProvider)

        assertTrue(api.setLiked("liked-video", true))

        server.takeRequest()
        val request = server.takeRequest()
        assertTrue(request.path!!.contains("/like/like"))
        assertTrue(request.body.readUtf8().contains("liked-video"))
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

        const val HOME_JSON = """
        {"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
          {"musicCarouselShelfRenderer":{
            "header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Quick picks"}]}}},
            "contents":[
              {"musicResponsiveListItemRenderer":{
                "playlistItemData":{"videoId":"home-song"},
                "flexColumns":[
                  {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Home Song"}]}}},
                  {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist"}]}}}
                ]}},
              {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Home Playlist"}]},
                "navigationEndpoint":{"browseEndpoint":{"browseId":"VLPLhome"}}}}
            ]}}
        ]}}}}]}}}
        """

        const val ALBUM_JSON = """
        {"header":{"musicImmersiveHeaderRenderer":{"title":{"runs":[{"text":"Album X"}]}}},
         "contents":{"sectionListRenderer":{"contents":[{"musicShelfRenderer":{"contents":[
          {"musicResponsiveListItemRenderer":{
            "playlistItemData":{"videoId":"album-track"},
            "flexColumns":[
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Album Track"}]}}},
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist"},{"text":" • "},{"text":"2:00"}]}}}
            ]}}
        ]}}]}}}
        """

        const val ARTIST_JSON = """
        {"header":{"musicVisualHeaderRenderer":{"title":{"runs":[{"text":"Artist X"}]}}},
         "contents":{"sectionListRenderer":{"contents":[{"musicShelfRenderer":{"contents":[
          {"musicResponsiveListItemRenderer":{
            "playlistItemData":{"videoId":"artist-track"},
            "flexColumns":[
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist Track"}]}}},
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist"}]}}}
            ]}}
        ]}}]}}}
        """

        const val PLAYLIST_PAGE_JSON = """
        {"header":{"musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":"Playlist One"}]}}},
         "contents":{"sectionListRenderer":{"contents":[{"musicPlaylistShelfRenderer":{"contents":[
          {"musicResponsiveListItemRenderer":{
            "playlistItemData":{"videoId":"playlist-track"},
            "flexColumns":[
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Playlist Track"}]}}},
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist"}]}}}
            ]}}
        ]}}]}}}
        """

        const val NEXT_JSON = """
        {"contents":{"singleColumnMusicWatchNextResultsRenderer":{"tabbedRenderer":{"watchNextTabbedResultsRenderer":{"tabs":[]}}}},
         "playlistPanelRenderer":{"contents":[{"playlistPanelVideoRenderer":{
           "videoId":"radio-video","title":{"runs":[{"text":"Radio Song"}]},
           "longBylineText":{"runs":[{"text":"Artist"}]},"lengthText":{"runs":[{"text":"3:00"}]}
         }}]}}
        """

        const val SUGGESTIONS_JSON = """
        {"contents":[{"searchSuggestionsSectionRenderer":{"contents":[
          {"searchSuggestionRenderer":{"suggestion":{"runs":[{"text":"adele hello"}]}}},
          {"searchSuggestionRenderer":{"suggestion":{"runs":[{"text":"adele someone like you"}]}}}
        ]}}]}
        """

        const val LIKED_JSON = """
        {"contents":{"musicPlaylistShelfRenderer":{"contents":[
          {"musicResponsiveListItemRenderer":{
            "playlistItemData":{"videoId":"liked-video"},
            "flexColumns":[
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Liked Song"}]}}},
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist"},{"text":" • "},{"text":"3:00"}]}}},
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"1M plays"}]}}}
            ]
          }}
        ]}}}
        """

        const val LIKED_PAGE_ONE = """
        {"contents":{"musicPlaylistShelfRenderer":{"contents":[
          {"musicResponsiveListItemRenderer":{
            "playlistItemData":{"videoId":"liked-one"},
            "flexColumns":[
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"One"}]}}},
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist"}]}}}
            ]}}
        ],"continuations":[{"nextContinuationData":{"continuation":"page-two"}}]}}}
        """

        const val LIKED_PAGE_TWO = """
        {"continuationContents":{"musicPlaylistShelfContinuation":{"contents":[
          {"musicResponsiveListItemRenderer":{
            "playlistItemData":{"videoId":"liked-two"},
            "flexColumns":[
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Two"}]}}},
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist"}]}}}
            ]}}
        ]}}}
        """

        const val PLAYLISTS_JSON = """
        {"contents":[{"musicTwoRowItemRenderer":{
          "title":{"runs":[{"text":"Playlist One"}]},
          "subtitle":{"runs":[{"text":"Artist"}]},
          "navigationEndpoint":{"browseEndpoint":{"browseId":"VLPLplaylist"}}
        }}]}
        """
    }
}
