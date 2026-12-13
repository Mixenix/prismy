package io.prismy.core.lyrics

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LrclibProviderTest {
    private lateinit var server: MockWebServer
    private val client = OkHttpClient.Builder()
        .connectTimeout(1, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .build()

    @BeforeTest
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @AfterTest
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `fetches synced lyrics from get endpoint`() = runTest {
        server.enqueue(
            jsonResponse(
                """
                {
                  "trackName": "Hello World",
                  "artistName": "The Artist",
                  "duration": 215.0,
                  "plainLyrics": "Hello\nWorld",
                  "syncedLyrics": "[00:01.00]Hello\n[00:02.50]World"
                }
                """.trimIndent(),
            ),
        )

        val lyrics = assertNotNull(provider().fetch(query))

        assertEquals(LyricsSource.LRCLIB, lyrics.source)
        assertTrue(lyrics.synced)
        assertEquals(listOf("Hello", "World"), lyrics.lines.map { it.text })
        assertEquals(listOf(1_000L, 2_500L), lyrics.lines.map { it.startMs })
        assertEquals("Hello\nWorld", lyrics.plainText)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertTrue(request.path.orEmpty().startsWith("/api/get?"))
        assertEquals(TEST_USER_AGENT, request.getHeader("User-Agent"))
        assertEquals("application/json", request.getHeader("Accept"))
        val url = request.requestUrl!!
        assertEquals("The Artist", url.queryParameter("artist_name"))
        assertEquals("Hello World", url.queryParameter("track_name"))
        assertEquals("The Album", url.queryParameter("album_name"))
        assertEquals("215", url.queryParameter("duration"))
    }

    @Test
    fun `url-encodes query values and omits empty optional parameters`() = runTest {
        server.enqueue(jsonResponse(syncedResponse))
        val specialQuery = query.copy(
            title = "Hello & Goodbye",
            artist = "Björk",
            album = null,
            durationSeconds = null,
        )

        provider().fetch(specialQuery)

        val request = server.takeRequest()
        val url = request.requestUrl!!
        assertEquals("Björk", url.queryParameter("artist_name"))
        assertEquals("Hello & Goodbye", url.queryParameter("track_name"))
        assertNull(url.queryParameter("album_name"))
        assertNull(url.queryParameter("duration"))
        assertTrue(request.path.orEmpty().contains("track_name=Hello%20%26%20Goodbye"))
    }

    @Test
    fun `returns unsynced lyrics when only plain text is available`() = runTest {
        server.enqueue(
            jsonResponse(
                """
                {
                  "trackName": "Hello World",
                  "artistName": "The Artist",
                  "plainLyrics": "Plain one\nPlain two",
                  "syncedLyrics": null
                }
                """.trimIndent(),
            ),
        )

        val lyrics = assertNotNull(provider().fetch(query))

        assertEquals(LyricsSource.LRCLIB, lyrics.source)
        assertFalse(lyrics.synced)
        assertEquals("Plain one\nPlain two", lyrics.plainText)
        assertTrue(lyrics.lines.isEmpty())
        assertFalse(lyrics.hasKaraoke)
    }

    @Test
    fun `falls back to plain lyrics when synced document has no timed lines`() = runTest {
        server.enqueue(
            jsonResponse(
                """
                {
                  "trackName": "Hello World",
                  "artistName": "The Artist",
                  "plainLyrics": "Just words",
                  "syncedLyrics": "no timestamps here"
                }
                """.trimIndent(),
            ),
        )

        val lyrics = assertNotNull(provider().fetch(query))

        assertFalse(lyrics.synced)
        assertEquals("Just words", lyrics.plainText)
    }

    @Test
    fun `falls back to search when get returns 404`() = runTest {
        server.enqueue(response(404, """{"code":404,"name":"TrackNotFound","message":"not found"}"""))
        server.enqueue(
            jsonResponse(
                """
                [
                  {
                    "trackName": "Other Song",
                    "artistName": "The Artist",
                    "duration": 100.0,
                    "plainLyrics": null,
                    "syncedLyrics": "[00:01.00]Wrong"
                  },
                  {
                    "trackName": "Hello World",
                    "artistName": "The Artist",
                    "duration": 216.0,
                    "plainLyrics": null,
                    "syncedLyrics": "[00:03.00]Right"
                  }
                ]
                """.trimIndent(),
            ),
        )

        val lyrics = assertNotNull(provider().fetch(query))

        assertEquals(listOf("Right"), lyrics.lines.map { it.text })
        assertEquals(3_000L, lyrics.lines.first().startMs)

        val getRequest = server.takeRequest()
        assertTrue(getRequest.path.orEmpty().startsWith("/api/get?"))
        val searchRequest = server.takeRequest()
        assertTrue(searchRequest.path.orEmpty().startsWith("/api/search?"))
        assertEquals("The Artist Hello World", searchRequest.requestUrl?.queryParameter("q"))
    }

    @Test
    fun `falls back to search when get has no lyrics`() = runTest {
        server.enqueue(
            jsonResponse(
                """{"trackName":"Hello World","artistName":"The Artist","plainLyrics":null,"syncedLyrics":null}""",
            ),
        )
        server.enqueue(
            jsonResponse(
                """
                [
                  {
                    "trackName": "Hello World",
                    "artistName": "The Artist",
                    "duration": 215.0,
                    "plainLyrics": null,
                    "syncedLyrics": "[00:02.00]From search"
                  }
                ]
                """.trimIndent(),
            ),
        )

        val lyrics = assertNotNull(provider().fetch(query))

        assertEquals("From search", lyrics.lines.single().text)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `falls back to search when get returns an empty body`() = runTest {
        server.enqueue(jsonResponse(""))
        server.enqueue(
            jsonResponse(
                """
                [
                  {
                    "trackName": "Hello World",
                    "artistName": "The Artist",
                    "duration": 215.0,
                    "plainLyrics": null,
                    "syncedLyrics": "[00:04.00]Recovered"
                  }
                ]
                """.trimIndent(),
            ),
        )

        val lyrics = assertNotNull(provider().fetch(query))

        assertEquals("Recovered", lyrics.lines.single().text)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `returns null when search has no results`() = runTest {
        server.enqueue(response(404))
        server.enqueue(jsonResponse("[]"))

        val lyrics = provider().fetch(query)

        assertNull(lyrics)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `wraps malformed json into invalid lrc error`() = runTest {
        server.enqueue(jsonResponse("<html>not json</html>"))

        val error = assertFailsWith<LyricsError.InvalidLrc> {
            provider().fetch(query)
        }

        assertFalse(error.message.orEmpty().contains("/api/get"))
    }

    @Test
    fun `wraps server error into network failure without leaking url`() = runTest {
        server.enqueue(response(500))

        val error = assertFailsWith<LyricsError.NetworkFailure> {
            provider().fetch(query)
        }

        assertEquals(server.hostName, error.host)
        assertFalse(error.message.orEmpty().contains("/api/get"))
        assertFalse(error.message.orEmpty().contains("artist_name"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `wraps connection failure into network failure without leaking url`() = runTest {
        val unreachable = LrclibProvider(client, "http://127.0.0.1:1", TEST_USER_AGENT)

        val error = assertFailsWith<LyricsError.NetworkFailure> {
            unreachable.fetch(query)
        }

        assertEquals("127.0.0.1", error.host)
        assertFalse(error.message.orEmpty().contains("/api/get"))
    }

    private fun provider(userAgent: String = TEST_USER_AGENT): LrclibProvider =
        LrclibProvider(client, server.url("/").toString(), userAgent)

    private fun jsonResponse(body: String): MockResponse = response(200, body)

    private fun response(code: Int, body: String = ""): MockResponse = MockResponse()
        .setResponseCode(code)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private companion object {
        const val TEST_USER_AGENT = "Prismy/0.1 (test)"

        val query = LyricsQuery(
            videoId = "video-id",
            title = "Hello World",
            artist = "The Artist",
            album = "The Album",
            durationSeconds = 215,
        )

        val syncedResponse = """
            {
              "trackName": "Hello World",
              "artistName": "The Artist",
              "plainLyrics": "Hello\nWorld",
              "syncedLyrics": "[00:01.00]Hello\n[00:02.50]World"
            }
        """.trimIndent()
    }
}
