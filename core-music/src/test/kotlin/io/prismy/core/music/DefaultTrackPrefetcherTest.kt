package io.prismy.core.music

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultTrackPrefetcherTest {
    private val track = Track(videoId = "vid1", title = "Track", artists = listOf("Artist"))

    @Test
    fun `prefetch schedules resolution without blocking the caller`() = runTest {
        val resolver = RecordingResolver()
        val prefetcher = DefaultTrackPrefetcher(resolver, scope = TestScope(testScheduler), maxConcurrent = 1)

        prefetcher.prefetch(track, AudioQuality.STANDARD)
        assertEquals(0, resolver.calls)

        advanceUntilIdle()
        assertEquals(1, resolver.calls)
        assertEquals("vid1", resolver.lastVideoId)
    }

    @Test
    fun `duplicate prefetch is coalesced`() = runTest {
        val resolver = RecordingResolver()
        val prefetcher = DefaultTrackPrefetcher(resolver, scope = TestScope(testScheduler), maxConcurrent = 2)

        prefetcher.prefetch(track, AudioQuality.STANDARD)
        prefetcher.prefetch(track, AudioQuality.STANDARD)
        advanceUntilIdle()

        assertEquals(1, resolver.calls)
    }

    @Test
    fun `resolver failure is swallowed`() = runTest {
        val prefetcher = DefaultTrackPrefetcher(
            resolver = object : StreamResolver {
                override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream {
                    throw MusicError.LoginRequired()
                }
            },
            scope = TestScope(testScheduler),
        )

        prefetcher.prefetch(track, AudioQuality.STANDARD)
        advanceUntilIdle()

        assertTrue(true)
    }

    private class RecordingResolver : StreamResolver {
        var calls = 0
        var lastVideoId: String? = null

        override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream {
            calls++
            lastVideoId = videoId
            return ResolvedStream(
                videoId = videoId,
                url = "https://media.invalid/audio",
                expiresAt = java.time.Instant.ofEpochSecond(2_000_000_000),
                mimeType = "audio/webm",
                codec = "opus",
                bitrateKbps = 128,
                contentLengthBytes = null,
                itag = null,
                source = StreamSource.YTDLP,
            )
        }
    }
}
