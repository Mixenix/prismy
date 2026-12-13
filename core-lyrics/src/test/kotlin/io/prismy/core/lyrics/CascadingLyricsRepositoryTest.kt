package io.prismy.core.lyrics

import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CascadingLyricsRepositoryTest {
    private val query = LyricsQuery(videoId = "video-id", title = "Title", artist = "Artist")

    @Test
    fun `returns first provider result and caches it`() = runTest {
        val lyrics = sampleLyrics("first")
        val first = FakeProvider(LyricsSource.LRCLIB) { lyrics }
        val second = FakeProvider(LyricsSource.YOUTUBE_MUSIC) { sampleLyrics("second") }
        val repository = CascadingLyricsRepository(listOf(first, second))

        assertNull(repository.cached(query.videoId))
        assertSame(lyrics, repository.find(query))
        assertEquals(1, first.calls)
        assertEquals(0, second.calls)

        assertSame(lyrics, repository.cached(query.videoId))
        assertSame(lyrics, repository.find(query))
        assertEquals(1, first.calls)
        assertEquals(0, second.calls)
    }

    @Test
    fun `falls back to next provider when first returns null`() = runTest {
        val expected = sampleLyrics("fallback")
        val first = FakeProvider(LyricsSource.LRCLIB) { null }
        val second = FakeProvider(LyricsSource.LOCAL_FILE) { expected }
        val repository = CascadingLyricsRepository(listOf(first, second))

        assertSame(expected, repository.find(query))
        assertEquals(1, first.calls)
        assertEquals(1, second.calls)
        assertSame(expected, repository.cached(query.videoId))
    }

    @Test
    fun `falls back when provider throws`() = runTest {
        val expected = sampleLyrics("survivor")
        val failingNetwork = FakeProvider(LyricsSource.LRCLIB) {
            throw LyricsError.NetworkFailure("lrclib.net", IOException("boom"))
        }
        val failingRuntime = FakeProvider(LyricsSource.YOUTUBE_MUSIC) {
            throw IllegalStateException("boom")
        }
        val healthy = FakeProvider(LyricsSource.LOCAL_FILE) { expected }
        val repository = CascadingLyricsRepository(listOf(failingNetwork, failingRuntime, healthy))

        assertSame(expected, repository.find(query))
        assertEquals(1, failingNetwork.calls)
        assertEquals(1, failingRuntime.calls)
        assertEquals(1, healthy.calls)
    }

    @Test
    fun `returns null when no provider has lyrics`() = runTest {
        val first = FakeProvider(LyricsSource.LRCLIB) { null }
        val second = FakeProvider(LyricsSource.LOCAL_FILE) { null }
        val repository = CascadingLyricsRepository(listOf(first, second))

        assertNull(repository.find(query))
        assertNull(repository.cached(query.videoId))
        assertEquals(1, first.calls)
        assertEquals(1, second.calls)
    }

    @Test
    fun `returns null for empty provider list`() = runTest {
        assertNull(CascadingLyricsRepository(emptyList()).find(query))
    }

    @Test
    fun `invalidate forces a refetch`() = runTest {
        val first = FakeProvider(LyricsSource.LRCLIB) { sampleLyrics("again") }
        val repository = CascadingLyricsRepository(listOf(first))

        repository.find(query)
        repository.invalidate(query.videoId)
        assertNull(repository.cached(query.videoId))
        repository.find(query)

        assertEquals(2, first.calls)
    }

    @Test
    fun `store populates cache and persistence callback`() {
        val stored = mutableListOf<Pair<String, Lyrics>>()
        val repository = CascadingLyricsRepository(emptyList()) { videoId, lyrics ->
            stored += videoId to lyrics
        }
        val lyrics = sampleLyrics("stored")

        repository.store(query.videoId, lyrics)

        assertSame(lyrics, repository.cached(query.videoId))
        assertEquals(listOf(query.videoId to lyrics), stored)
    }

    @Test
    fun `find persists cached lyrics through callback`() = runTest {
        val stored = mutableListOf<String>()
        val lyrics = sampleLyrics("found")
        val provider = FakeProvider(LyricsSource.LRCLIB) { lyrics }
        val repository = CascadingLyricsRepository(listOf(provider)) { videoId, _ ->
            stored += videoId
        }

        repository.find(query)

        assertEquals(listOf(query.videoId), stored)
    }

    @Test
    fun `local provider wins when listed before remote providers`() = runTest {
        val local = sampleLyrics("local", LyricsSource.LOCAL_FILE)
        val localProvider = FakeProvider(LyricsSource.LOCAL_FILE) { local }
        val remoteProvider = FakeProvider(LyricsSource.LRCLIB) { sampleLyrics("remote") }
        val repository = CascadingLyricsRepository(listOf(localProvider, remoteProvider))

        assertSame(local, repository.find(query))
        assertEquals(0, remoteProvider.calls)
    }

    private fun sampleLyrics(text: String, source: LyricsSource = LyricsSource.LRCLIB): Lyrics =
        Lyrics(
            lines = listOf(LyricsLine(startMs = 0, text = text)),
            synced = true,
            source = source,
        )

    private class FakeProvider(
        override val source: LyricsSource,
        private val answer: suspend () -> Lyrics?,
    ) : LyricsProvider {
        var calls = 0
            private set

        override suspend fun fetch(query: LyricsQuery): Lyrics? {
            calls++
            return answer()
        }
    }
}
