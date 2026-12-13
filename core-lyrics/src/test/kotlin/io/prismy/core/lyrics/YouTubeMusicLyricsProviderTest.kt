package io.prismy.core.lyrics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YouTubeMusicLyricsProviderTest {
    private val query = LyricsQuery(videoId = VIDEO_ID, title = "Title", artist = "Artist")

    @Test
    fun `uses Android synced lyrics when the transport provides them`() = runTest {
        val transport = FakeTransport(
            nextAnswer = { watchNextPayload(lyricsTab()) },
            browseAnswer = { _, _ -> error("plain browse must not be needed for synced lyrics") },
            syncedAnswer = { timedLyricsPayload() },
        )

        val lyrics = assertNotNull(YouTubeMusicLyricsProvider(transport).fetch(query))

        assertTrue(lyrics.synced)
        assertEquals(LyricsSource.YOUTUBE_MUSIC, lyrics.source)
        assertEquals(2, lyrics.lines.size)
        assertEquals(1_000L, lyrics.lines[0].startMs)
        assertEquals("Hello", lyrics.lines[0].text)
        assertEquals(2_500L, lyrics.lines[1].startMs)
        assertEquals("World", lyrics.lines[1].text)
        assertTrue(transport.browseCalls.isEmpty())
    }

    @Test
    fun `discovers lyrics tab and browses with params`() = runTest {
        val transport = FakeTransport(
            nextAnswer = { watchNextPayload(upNextTab(), lyricsTab()) },
            browseAnswer = { _, _ -> descriptionShelfPayload("First line\nSecond line") },
        )

        val lyrics = assertNotNull(YouTubeMusicLyricsProvider(transport).fetch(query))

        assertEquals(LyricsSource.YOUTUBE_MUSIC, lyrics.source)
        assertEquals(listOf(VIDEO_ID), transport.nextCalls)
        assertEquals(listOf<Pair<String, String?>>(LYRICS_BROWSE_ID to LYRICS_PARAMS), transport.browseCalls)
        assertFalse(lyrics.synced)
        assertEquals("First line\nSecond line", lyrics.plainText)
        assertTrue(lyrics.lines.isEmpty())
    }

    @Test
    fun `finds russian lyrics tab ignoring case`() = runTest {
        val transport = FakeTransport(
            nextAnswer = { watchNextPayload(upNextTab(), lyricsTab(title = "тЕкСт")) },
            browseAnswer = { _, _ -> descriptionShelfPayload("Строка") },
        )

        val lyrics = assertNotNull(YouTubeMusicLyricsProvider(transport).fetch(query))

        assertEquals("Строка", lyrics.plainText)
        assertEquals(listOf<Pair<String, String?>>(LYRICS_BROWSE_ID to LYRICS_PARAMS), transport.browseCalls)
    }

    @Test
    fun `passes null params when browse endpoint has none`() = runTest {
        val transport = FakeTransport(
            nextAnswer = { watchNextPayload(lyricsTab(params = null)) },
            browseAnswer = { _, _ -> descriptionShelfPayload("Text") },
        )

        assertNotNull(YouTubeMusicLyricsProvider(transport).fetch(query))

        assertEquals(listOf<Pair<String, String?>>(LYRICS_BROWSE_ID to null), transport.browseCalls)
    }

    @Test
    fun `parses synced lrc lyrics from description shelf`() = runTest {
        val transport = FakeTransport(
            nextAnswer = { watchNextPayload(lyricsTab()) },
            browseAnswer = { _, _ -> descriptionShelfPayload("[00:01.00]Hello\n[00:02.50]World") },
        )

        val lyrics = assertNotNull(YouTubeMusicLyricsProvider(transport).fetch(query))

        assertEquals(LyricsSource.YOUTUBE_MUSIC, lyrics.source)
        assertTrue(lyrics.synced)
        assertEquals(listOf("Hello", "World"), lyrics.lines.map { it.text })
        assertEquals(listOf(1_000L, 2_500L), lyrics.lines.map { it.startMs })
        assertNull(lyrics.plainText)
    }

    @Test
    fun `parses karaoke word timestamps`() = runTest {
        val transport = FakeTransport(
            nextAnswer = { watchNextPayload(lyricsTab()) },
            browseAnswer = { _, _ ->
                descriptionShelfPayload("[00:10.00]<00:10.00>Hel<00:10.50>lo<00:11.00>")
            },
        )

        val lyrics = assertNotNull(YouTubeMusicLyricsProvider(transport).fetch(query))

        assertTrue(lyrics.synced)
        assertTrue(lyrics.hasKaraoke)
        assertEquals("Hello", lyrics.lines.single().text)
        assertEquals(listOf("Hel", "lo"), lyrics.lines.single().words.map { it.text })
    }

    @Test
    fun `returns plain lyrics and normalizes crlf line endings`() = runTest {
        val transport = FakeTransport(
            nextAnswer = { watchNextPayload(lyricsTab()) },
            browseAnswer = { _, _ -> descriptionShelfPayload("Line one\r\nLine two\r\n") },
        )

        val lyrics = assertNotNull(YouTubeMusicLyricsProvider(transport).fetch(query))

        assertFalse(lyrics.synced)
        assertEquals("Line one\nLine two", lyrics.plainText)
    }

    @Test
    fun `parses music lyrics renderer variant`() = runTest {
        val transport = FakeTransport(
            nextAnswer = { watchNextPayload(lyricsTab()) },
            browseAnswer = { _, _ -> lyricsRendererPayload("[00:03.00]Variant line") },
        )

        val lyrics = assertNotNull(YouTubeMusicLyricsProvider(transport).fetch(query))

        assertEquals(LyricsSource.YOUTUBE_MUSIC, lyrics.source)
        assertTrue(lyrics.synced)
        assertEquals(listOf("Variant line"), lyrics.lines.map { it.text })
        assertEquals(listOf(3_000L), lyrics.lines.map { it.startMs })
    }

    @Test
    fun `parses description shelf model variant`() = runTest {
        val transport = FakeTransport(
            nextAnswer = { watchNextPayload(lyricsTab()) },
            browseAnswer = { _, _ ->
                descriptionShelfPayload("Model line one\nModel line two", MODEL_DESCRIPTION_SHELF)
            },
        )

        val lyrics = assertNotNull(YouTubeMusicLyricsProvider(transport).fetch(query))

        assertEquals("Model line one\nModel line two", lyrics.plainText)
        assertFalse(lyrics.synced)
    }

    @Test
    fun `returns null when lyrics tab is absent`() = runTest {
        val transport = FakeTransport(
            nextAnswer = { watchNextPayload(upNextTab(), relatedTab()) },
        )

        assertNull(YouTubeMusicLyricsProvider(transport).fetch(query))
        assertTrue(transport.browseCalls.isEmpty())
    }

    @Test
    fun `returns null when lyrics tab has no browse id`() = runTest {
        val transport = FakeTransport(
            nextAnswer = { watchNextPayload(lyricsTab(browseId = null)) },
        )

        assertNull(YouTubeMusicLyricsProvider(transport).fetch(query))
        assertTrue(transport.browseCalls.isEmpty())
    }

    @Test
    fun `returns null when lyrics text is blank`() = runTest {
        val transport = FakeTransport(
            nextAnswer = { watchNextPayload(lyricsTab()) },
            browseAnswer = { _, _ -> descriptionShelfPayload("  \n\t ") },
        )

        assertNull(YouTubeMusicLyricsProvider(transport).fetch(query))
    }

    @Test
    fun `returns null when browse payload has no lyrics renderer`() = runTest {
        val transport = FakeTransport(
            nextAnswer = { watchNextPayload(lyricsTab()) },
            browseAnswer = { _, _ -> emptyBrowsePayload() },
        )

        assertNull(YouTubeMusicLyricsProvider(transport).fetch(query))
    }

    @Test
    fun `returns null when next transport fails`() = runTest {
        val transport = FakeTransport(nextAnswer = { throw IOException("next failed") })

        assertNull(YouTubeMusicLyricsProvider(transport).fetch(query))
        assertTrue(transport.browseCalls.isEmpty())
    }

    @Test
    fun `returns null when browse transport fails`() = runTest {
        val transport = FakeTransport(
            nextAnswer = { watchNextPayload(lyricsTab()) },
            browseAnswer = { _, _ -> throw IOException("browse failed") },
        )

        assertNull(YouTubeMusicLyricsProvider(transport).fetch(query))
        assertEquals(listOf<Pair<String, String?>>(LYRICS_BROWSE_ID to LYRICS_PARAMS), transport.browseCalls)
    }

    @Test
    fun `rejects non public video ids without touching the transport`() = runTest {
        val transport = FakeTransport()
        val provider = YouTubeMusicLyricsProvider(transport)
        val unsafeIds = listOf(
            "",
            "../outside",
            "id/segment",
            "with space",
            "id?x=1",
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
        )

        for (videoId in unsafeIds) {
            assertNull(provider.fetch(query.copy(videoId = videoId)), "videoId=$videoId")
        }
        assertTrue(transport.nextCalls.isEmpty())
    }

    @Test
    fun `rethrows cancellation from transport`() = runTest {
        val transport = FakeTransport(
            nextAnswer = { throw CancellationException("cancelled") },
        )

        assertFailsWith<CancellationException> {
            YouTubeMusicLyricsProvider(transport).fetch(query)
        }
        assertEquals(listOf(VIDEO_ID), transport.nextCalls)
    }

    @Test
    fun `never prints lyrics or urls`() = runTest {
        val capturedOut = ByteArrayOutputStream()
        val capturedErr = ByteArrayOutputStream()
        val originalOut = System.out
        val originalErr = System.err
        System.setOut(PrintStream(capturedOut, true, Charsets.UTF_8))
        System.setErr(PrintStream(capturedErr, true, Charsets.UTF_8))
        try {
            val success = FakeTransport(
                nextAnswer = { watchNextPayload(lyricsTab()) },
                browseAnswer = { _, _ -> descriptionShelfPayload(SECRET_LYRIC) },
            )
            val lyrics = assertNotNull(YouTubeMusicLyricsProvider(success).fetch(query))
            assertEquals(SECRET_LYRIC, lyrics.plainText)

            val failing = FakeTransport(
                nextAnswer = {
                    throw IOException("https://music.youtube.com/youtubei/v1/next?key=secret failed")
                },
            )
            assertNull(YouTubeMusicLyricsProvider(failing).fetch(query))
        } finally {
            System.setOut(originalOut)
            System.setErr(originalErr)
        }

        assertEquals("", capturedOut.toString(Charsets.UTF_8))
        assertEquals("", capturedErr.toString(Charsets.UTF_8))
    }

    private fun watchNextPayload(vararg tabs: JsonObject): JsonObject = buildJsonObject {
        put(
            "contents",
            buildJsonObject {
                put(
                    "singleColumnMusicWatchNextResultsRenderer",
                    buildJsonObject {
                        put(
                            "tabbedRenderer",
                            buildJsonObject {
                                put(
                                    "watchNextTabbedResultsRenderer",
                                    buildJsonObject {
                                        put(
                                            "tabs",
                                            buildJsonArray {
                                                tabs.forEach { add(it) }
                                            },
                                        )
                                    },
                                )
                            },
                        )
                    },
                )
            },
        )
    }

    private fun tabRenderer(title: String, browseEndpoint: JsonObject): JsonObject = buildJsonObject {
        put(
            "tabRenderer",
            buildJsonObject {
                put("title", title)
                put("selected", false)
                put(
                    "endpoint",
                    buildJsonObject { put("browseEndpoint", browseEndpoint) },
                )
            },
        )
    }

    private fun lyricsTab(
        title: String = "Lyrics",
        browseId: String? = LYRICS_BROWSE_ID,
        params: String? = LYRICS_PARAMS,
    ): JsonObject = tabRenderer(
        title,
        buildJsonObject {
            browseId?.let { put("browseId", it) }
            params?.let { put("params", it) }
        },
    )

    private fun upNextTab(): JsonObject = tabRenderer(
        "Up next",
        buildJsonObject { put("browseId", "UP_NEXT_BROWSE_ID") },
    )

    private fun relatedTab(): JsonObject = tabRenderer(
        "Related",
        buildJsonObject { put("browseId", "RELATED_BROWSE_ID") },
    )

    private fun descriptionShelfPayload(
        text: String,
        rendererKey: String = "musicDescriptionShelfRenderer",
    ): JsonObject = buildJsonObject {
        put(
            "contents",
            buildJsonObject {
                put(
                    "sectionListRenderer",
                    buildJsonObject {
                        put(
                            "contents",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put(
                                            rendererKey,
                                            buildJsonObject {
                                                put("header", runs("Lyrics"))
                                                put("description", runs(text))
                                                put("footer", runs("Source: lyrics provider"))
                                            },
                                        )
                                    },
                                )
                            },
                        )
                    },
                )
            },
        )
    }

    private fun lyricsRendererPayload(text: String): JsonObject = buildJsonObject {
        put(
            "contents",
            buildJsonObject {
                put(
                    "sectionListRenderer",
                    buildJsonObject {
                        put(
                            "contents",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put(
                                            "musicLyricsRenderer",
                                            buildJsonObject { put("lyrics", runs(text)) },
                                        )
                                    },
                                )
                            },
                        )
                    },
                )
            },
        )
    }

    private fun emptyBrowsePayload(): JsonObject = buildJsonObject {
        put(
            "contents",
            buildJsonObject { put("sectionListRenderer", buildJsonObject {}) },
        )
    }

    private fun runs(text: String): JsonObject = buildJsonObject {
        put(
            "runs",
            buildJsonArray {
                add(buildJsonObject { put("text", text) })
            },
        )
    }

    private class FakeTransport(
        private val nextAnswer: (String) -> JsonObject = { error("next must not be called") },
        private val browseAnswer: (String, String?) -> JsonObject =
            { _, _ -> error("browse must not be called") },
        private val syncedAnswer: (String) -> JsonObject? = { null },
    ) : YouTubeMusicLyricsTransport {
        val nextCalls = mutableListOf<String>()
        val browseCalls = mutableListOf<Pair<String, String?>>()

        override suspend fun next(videoId: String): JsonObject {
            nextCalls += videoId
            return nextAnswer(videoId)
        }

        override suspend fun browse(browseId: String, params: String?): JsonObject {
            browseCalls += browseId to params
            return browseAnswer(browseId, params)
        }

        override suspend fun syncedBrowse(browseId: String): JsonObject? = syncedAnswer(browseId)
    }

    private fun timedLyricsPayload(): JsonObject = buildJsonObject {
        put("timedLyricsData", buildJsonArray {
            add(buildJsonObject {
                put("cueRange", buildJsonObject { put("startTimeMilliseconds", "1000") })
                put("lyricLine", "Hello")
            })
            add(buildJsonObject {
                put("cueRange", buildJsonObject { put("startTimeMilliseconds", "2500") })
                put("lyricLine", "World")
            })
        })
    }

    private companion object {
        const val VIDEO_ID = "dQw4w9WgXcQ"
        const val LYRICS_BROWSE_ID = "MPLYtLYRICS"
        const val LYRICS_PARAMS = "params-token"
        const val SECRET_LYRIC = "SECRET_LYRIC_LINE"
        const val MODEL_DESCRIPTION_SHELF = "musicDescriptionShelfModel"
    }
}
