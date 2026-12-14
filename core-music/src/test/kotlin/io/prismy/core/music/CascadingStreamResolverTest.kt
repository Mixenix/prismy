package io.prismy.core.music

import io.prismy.core.music.newpipe.NewPipeGateway
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CascadingStreamResolverTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-13T12:00:00Z"), ZoneOffset.UTC)

    private fun stream(videoId: String, source: StreamSource) = ResolvedStream(
        videoId = videoId,
        url = "https://media.invalid/$videoId",
        expiresAt = clock.instant().plusSeconds(3600),
        mimeType = "audio/webm",
        codec = "opus",
        bitrateKbps = 128,
        contentLengthBytes = 100,
        itag = 251,
        source = source,
    )

    @Test
    fun `visionos is tried before the signed-in account even when authenticated`() = runTest {
        val calls = mutableListOf<String>()
        val resolver = CascadingStreamResolver(
            innerTube = { _, _ -> calls += "innertube"; stream("vid1", StreamSource.INNERTUBE_ANDROID_VR) },
            visionOs = { _, _ -> calls += "visionos"; stream("vid1", StreamSource.INNERTUBE_VISIONOS) },
            account = { _, _ -> calls += "account"; stream("vid1", StreamSource.INNERTUBE_ACCOUNT) },
            clock = clock,
        )

        val result = resolver.resolve("vid1", AudioQuality.STANDARD)

        assertEquals(StreamSource.INNERTUBE_VISIONOS, result.source)
        assertEquals(listOf("visionos"), calls)
    }

    @Test
    fun `account is used as fallback when visionos reports login required`() = runTest {
        val resolver = CascadingStreamResolver(
            innerTube = { _, _ -> null },
            visionOs = { _, _ -> throw MusicError.LoginRequired() },
            account = { _, _ -> stream("vid1", StreamSource.INNERTUBE_ACCOUNT) },
            clock = clock,
        )

        assertEquals(StreamSource.INNERTUBE_ACCOUNT, resolver.resolve("vid1", AudioQuality.STANDARD).source)
    }

    @Test
    fun `uses newpipe when innertube returns nothing`() = runTest {
        val newPipe = FakeNewPipe(resolved = stream("vid1", StreamSource.NEWPIPE))
        val resolver = CascadingStreamResolver(
            innerTube = { _, _ -> null },
            newPipe = newPipe,
            clock = clock,
        )

        val result = resolver.resolve("vid1", AudioQuality.STANDARD)

        assertEquals(StreamSource.NEWPIPE, result.source)
        assertEquals(1, newPipe.resolveCalls)
    }

    @Test
    fun `caches resolved stream and does not hit providers again`() = runTest {
        var innerTubeCalls = 0
        val resolver = CascadingStreamResolver(
            innerTube = { _, _ ->
                innerTubeCalls++
                stream("vid1", StreamSource.INNERTUBE_ANDROID_VR)
            },
            cache = InMemoryStreamUrlCache(clock),
            clock = clock,
        )

        resolver.resolve("vid1", AudioQuality.STANDARD)
        resolver.resolve("vid1", AudioQuality.STANDARD)

        assertEquals(1, innerTubeCalls)
    }

    @Test
    fun `external source is used after newpipe`() = runTest {
        val external = ExternalAudioSource { videoId, _ -> stream(videoId, StreamSource.YTDLP) }
        val resolver = CascadingStreamResolver(
            innerTube = { _, _ -> null },
            newPipe = FakeNewPipe(resolved = null),
            external = external,
            cache = InMemoryStreamUrlCache(clock),
            clock = clock,
        )

        val result = resolver.resolve("vid1", AudioQuality.STANDARD)

        assertEquals(StreamSource.YTDLP, result.source)
    }

    @Test
    fun `all sources failing reports attempt labels without urls`() = runTest {
        val resolver = CascadingStreamResolver(
            innerTube = { _, _ -> throw MusicError.LoginRequired() },
            newPipe = FakeNewPipe(resolved = null),
            clock = clock,
        )

        val error = assertFailsWith<MusicError.AllStreamSourcesExhausted> {
            resolver.resolve("vid1", AudioQuality.STANDARD)
        }

        assertTrue(error.attempts.any { it.startsWith("innertube") })
        assertTrue(error.attempts.any { it.startsWith("newpipe") })
        assertTrue(error.attempts.none { it.contains("https://") })
    }

    private class FakeNewPipe(private val resolved: ResolvedStream?) : NewPipeGateway {
        var resolveCalls = 0

        override suspend fun search(query: String, filter: SearchFilter, limit: Int): List<Track> = emptyList()

        override suspend fun suggestions(query: String): List<String> = emptyList()

        override suspend fun track(videoId: String): Track? = null

        override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream? {
            resolveCalls++
            return resolved
        }
    }
}

class ResolverSpeedTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-13T12:00:00Z"), ZoneOffset.UTC)

    private fun stream(videoId: String) = ResolvedStream(
        videoId = videoId,
        url = "https://media.invalid/$videoId",
        expiresAt = clock.instant().plusSeconds(3600),
        mimeType = "audio/webm",
        codec = "opus",
        bitrateKbps = 128,
        contentLengthBytes = 100,
        itag = 251,
        source = StreamSource.INNERTUBE_VISIONOS,
    )

    @Test
    fun `concurrent resolves for one video share one provider call`() = runTest {
        var calls = 0
        val resolver = CascadingStreamResolver(
            innerTube = { _, _ ->
                calls++
                kotlinx.coroutines.delay(100)
                stream("same")
            },
            clock = clock,
        )
        kotlinx.coroutines.coroutineScope {
            val first = async { resolver.resolve("same", AudioQuality.STANDARD) }
            val second = async { resolver.resolve("same", AudioQuality.STANDARD) }
            assertEquals(first.await().url, second.await().url)
        }
        assertEquals(1, calls)
    }

    @Test
    fun `bot check puts source into a thirty minute backoff`() = runTest {
        var calls = 0
        val resolver = CascadingStreamResolver(
            innerTube = { _, _ ->
                calls++
                throw MusicError.LoginRequired()
            },
            clock = clock,
        )
        assertFailsWith<MusicError.AllStreamSourcesExhausted> { resolver.resolve("a", AudioQuality.STANDARD) }
        assertFailsWith<MusicError.AllStreamSourcesExhausted> { resolver.resolve("b", AudioQuality.STANDARD) }
        assertEquals(1, calls)
    }
}
