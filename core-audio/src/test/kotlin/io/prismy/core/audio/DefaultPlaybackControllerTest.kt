package io.prismy.core.audio

import io.prismy.core.music.AudioQuality
import io.prismy.core.music.MusicError
import io.prismy.core.music.Track
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultPlaybackControllerTest {

    private class Harness(
        val resolver: FakeStreamResolver,
        val server: FakeLocalStreamServer,
        val player: FakeAudioPlayer,
        val cache: RecordingStreamCachePort,
        val events: MutableSharedFlow<MpvEvent>,
        val controller: DefaultPlaybackController,
    ) {
        fun urls(): List<String> = player.loadedUrls.map { it.first }
    }

    private fun TestScope.harness(
        resolver: FakeStreamResolver = FakeStreamResolver(),
        seed: Int = 11,
    ): Harness {
        val server = FakeLocalStreamServer()
        val player = FakeAudioPlayer()
        val cache = RecordingStreamCachePort()
        val events = MutableSharedFlow<MpvEvent>(extraBufferCapacity = 64)
        val controller = DefaultPlaybackController(
            resolver = resolver,
            server = server,
            player = player,
            cache = cache,
            playerEvents = events,
            clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC),
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            random = Random(seed),
        )
        return Harness(resolver, server, player, cache, events, controller)
    }

    private val trackA = Track(videoId = "a", title = "A")
    private val trackB = Track(videoId = "b", title = "B")
    private val trackC = Track(videoId = "c", title = "C")

    private fun localUrl(videoId: String, extension: String = "webm"): String =
        "http://127.0.0.1:45678/stream/$videoId?ext=$extension"

    @Test
    fun `play now uses a cached file without resolving or starting the server`() = runTest {
        val harness = harness()
        val cachedFile = Files.createTempFile("prismy-cached", ".webm")
        Files.write(cachedFile, byteArrayOf(1, 2, 3))
        harness.cache.cachedFiles[trackA.videoId] = cachedFile

        harness.controller.playNow(trackA)

        assertContentEquals(
            listOf(cachedFile.toUri().toString() to 0L),
            harness.player.loadedUrls.map { it.first to it.second },
        )
        assertTrue(harness.resolver.resolvedVideoIds.isEmpty())
        assertEquals(0, harness.server.startCount.get())
        assertTrue(harness.player.calls.contains("play"))
        assertEquals(trackA, harness.controller.playbackState.value.track)
        assertEquals("a", harness.controller.queue.value.current?.videoId)
        cachedFile.toFile().deleteRecursively()
    }

    @Test
    fun `play now resolves a stream and loads the local server url`() = runTest {
        val harness = harness()

        harness.controller.playNow(trackA)

        assertEquals(
            listOf(localUrl("a") to 0L),
            harness.player.loadedUrls.map { it.first to it.second },
        )
        assertEquals(listOf("a"), harness.resolver.resolvedVideoIds)
        assertEquals(1, harness.server.startCount.get())
        assertEquals(listOf("a" to "webm"), harness.server.urlRequests)
        assertEquals("a", harness.controller.queue.value.current?.videoId)
        assertEquals(PlaybackStatus.PLAYING, harness.controller.playbackState.value.status)
    }

    @Test
    fun `selected audio quality reaches the resolver`() = runTest {
        val harness = harness()
        harness.controller.audioQualityProvider = { AudioQuality.MAX }

        harness.controller.playNow(trackA)

        assertEquals(listOf(AudioQuality.MAX), harness.resolver.resolvedQualities)
    }

    @Test
    fun `already expired resolved stream is resolved again`() = runTest {
        val harness = harness(FakeStreamResolver(expiresAt = Instant.EPOCH))

        harness.controller.playNow(trackA)

        assertEquals(listOf("a", "a"), harness.resolver.resolvedVideoIds)
        assertEquals(1, harness.player.loadedUrls.size)
    }

    @Test
    fun `resolve failure is reported as a stream start error`() = runTest {
        val harness = harness(
            FakeStreamResolver(failure = { MusicError.StreamResolveFailed("a", "synthetic failure") }),
        )

        val failure = assertFailsWith<AudioError.StreamStartFailed> {
            harness.controller.playNow(trackA)
        }

        assertEquals("a", failure.videoId)
        assertEquals(PlaybackStatus.ERROR, harness.controller.playbackState.value.status)
        assertEquals(failure.message, harness.controller.playbackState.value.error?.message)
        assertTrue(harness.player.loadedUrls.isEmpty())
    }

    @Test
    fun `next and previous move through the queue using history`() = runTest {
        val harness = harness()
        harness.controller.setQueue(listOf(trackA, trackB, trackC))
        harness.controller.playNow(trackA)

        harness.controller.next()
        harness.controller.next()
        assertEquals("c", harness.controller.queue.value.current?.videoId)
        assertEquals(localUrl("c"), harness.urls().last())

        harness.controller.previous()
        assertEquals("b", harness.controller.queue.value.current?.videoId)
        assertEquals(localUrl("b"), harness.urls().last())
    }

    @Test
    fun `next at the end without repeat keeps the current track`() = runTest {
        val harness = harness()
        harness.controller.setQueue(listOf(trackA, trackB))
        harness.controller.playNow(trackB)

        harness.controller.next()

        assertEquals("b", harness.controller.queue.value.current?.videoId)
        assertEquals(1, harness.player.loadedUrls.size)
    }

    @Test
    fun `repeat all wraps next and previous`() = runTest {
        val harness = harness()
        harness.controller.setQueue(listOf(trackA, trackB))
        harness.controller.setRepeatMode(RepeatMode.ALL)
        harness.controller.playNow(trackB)

        harness.controller.next()
        assertEquals("a", harness.controller.queue.value.current?.videoId)

        harness.controller.previous()
        assertEquals("b", harness.controller.queue.value.current?.videoId)
    }

    @Test
    fun `ended track advances or repeats according to the repeat mode`() = runTest {
        val harness = harness()
        harness.controller.setQueue(listOf(trackA, trackB))
        harness.controller.setRepeatMode(RepeatMode.ONE)
        harness.controller.playNow(trackA)

        harness.events.emit(MpvEvent.EndFile(EndReason.EOF))

        assertEquals(2, harness.player.loadedUrls.size)
        assertEquals(localUrl("a"), harness.urls().last())
        assertEquals("a", harness.controller.queue.value.current?.videoId)

        harness.controller.setRepeatMode(RepeatMode.ALL)
        harness.controller.playNow(trackB)
        harness.events.emit(MpvEvent.EndFile(EndReason.EOF))

        assertEquals("a", harness.controller.queue.value.current?.videoId)
        assertEquals(localUrl("a"), harness.urls().last())
    }

    @Test
    fun `end of queue with repeat off ends playback`() = runTest {
        val harness = harness()
        harness.controller.setQueue(listOf(trackA))
        harness.controller.playNow(trackA)

        harness.events.emit(MpvEvent.EndFile(EndReason.EOF))

        assertEquals(1, harness.player.loadedUrls.size)
        assertEquals(PlaybackStatus.ENDED, harness.controller.playbackState.value.status)
        assertEquals("a", harness.controller.queue.value.current?.videoId)
    }

    @Test
    fun `playback error reloads the same track at the last position once`() = runTest {
        val harness = harness()
        harness.controller.setQueue(listOf(trackA, trackB))
        harness.controller.playNow(trackA)
        harness.player.setPosition(42_000)
        harness.player.setStatus(PlaybackStatus.PLAYING)

        harness.events.emit(MpvEvent.EndFile(EndReason.ERROR))

        assertEquals(2, harness.resolver.resolvedVideoIds.size)
        assertEquals(2, harness.player.loadedUrls.size)
        assertEquals(localUrl("a"), harness.urls().last())
        assertEquals(42_000, harness.player.loadedUrls.last().second)
        assertEquals("a", harness.controller.queue.value.current?.videoId)
        assertEquals(2, harness.server.startCount.get())
        assertTrue(harness.player.calls.contains("play"))
    }

    @Test
    fun `a second playback error does not loop and reports recovery failure`() = runTest {
        val harness = harness()
        harness.controller.setQueue(listOf(trackA, trackB))
        harness.controller.playNow(trackA)
        harness.player.setPosition(10_000)
        harness.events.emit(MpvEvent.EndFile(EndReason.ERROR))

        harness.events.emit(MpvEvent.EndFile(EndReason.ERROR))

        assertEquals(2, harness.player.loadedUrls.size)
        val state = harness.controller.playbackState.value
        assertEquals(PlaybackStatus.ERROR, state.status)
        assertEquals(AudioError.StreamRecoveryFailed("a").message, state.error?.message)
        assertEquals("a", harness.controller.queue.value.current?.videoId)
        assertEquals(2, harness.resolver.resolvedVideoIds.size)
    }

    @Test
    fun `mpv error message triggers the same recovery path`() = runTest {
        val harness = harness()
        harness.controller.setQueue(listOf(trackA, trackB))
        harness.controller.playNow(trackA)
        harness.player.setPosition(7_500)

        harness.events.emit(MpvEvent.ErrorMessage("HTTP error 403"))

        assertEquals(2, harness.player.loadedUrls.size)
        assertEquals(7_500, harness.player.loadedUrls.last().second)
        assertEquals("a", harness.controller.queue.value.current?.videoId)
    }

    @Test
    fun `recovery failure is reported without skipping the track`() = runTest {
        val harness = harness()
        harness.controller.setQueue(listOf(trackA, trackB))
        harness.controller.playNow(trackA)
        harness.player.setPosition(15_000)
        harness.resolver.failure = { MusicError.StreamResolveFailed("a", "still failing") }

        harness.events.emit(MpvEvent.EndFile(EndReason.ERROR))

        assertEquals(1, harness.player.loadedUrls.size)
        assertEquals("a", harness.controller.queue.value.current?.videoId)
        val state = harness.controller.playbackState.value
        assertEquals(PlaybackStatus.ERROR, state.status)
        assertEquals(AudioError.StreamRecoveryFailed("a").message, state.error?.message)
    }

    @Test
    fun `volume seek stop and play pause delegation reach the player`() = runTest {
        val harness = harness()
        harness.controller.setQueue(listOf(trackA))
        harness.controller.playNow(trackA)

        harness.controller.setVolume(35)
        harness.controller.seekTo(1_000)
        harness.controller.togglePlayPause()
        harness.controller.togglePlayPause()
        harness.controller.stop()

        assertTrue(harness.player.calls.contains("volume:35"))
        assertTrue(harness.player.calls.contains("seek:1000"))
        assertTrue(harness.player.calls.contains("pause"))
        assertTrue(harness.player.calls.contains("stop"))
        assertEquals(35, harness.controller.playbackState.value.volumePercent)
        assertEquals(PlaybackStatus.IDLE, harness.controller.playbackState.value.status)
    }

    @Test
    fun `repeat shuffle and queue state stay consistent`() = runTest {
        val harness = harness()
        harness.controller.setQueue(listOf(trackA, trackB, trackC))

        harness.controller.setRepeatMode(RepeatMode.ALL)
        harness.controller.setShuffle(true)

        val queue = harness.controller.queue.value
        assertEquals(RepeatMode.ALL, queue.repeatMode)
        assertTrue(queue.shuffleEnabled)
        assertEquals(3, queue.shuffleOrder.size)
        assertEquals(0, queue.shuffleOrder.first())
    }

    @Test
    fun `set queue does not start playback`() = runTest {
        val harness = harness()

        harness.controller.setQueue(listOf(trackA, trackB), startIndex = 1)

        assertTrue(harness.player.loadedUrls.isEmpty())
        assertEquals("b", harness.controller.queue.value.current?.videoId)
        assertNull(harness.controller.playbackState.value.track)
    }

    @Test
    fun `toggle from ended restarts the current track`() = runTest {
        val harness = harness()
        harness.controller.setQueue(listOf(trackA))
        harness.controller.playNow(trackA)
        harness.player.setStatus(PlaybackStatus.ENDED)

        harness.controller.togglePlayPause()

        assertEquals(2, harness.player.loadedUrls.size)
        assertEquals(localUrl("a"), harness.urls().last())
    }

    @Test
    fun `playing a new track resets the recovery allowance`() = runTest {
        val harness = harness()
        harness.controller.setQueue(listOf(trackA, trackB))
        harness.controller.playNow(trackA)
        harness.player.setPosition(1_000)
        harness.events.emit(MpvEvent.EndFile(EndReason.ERROR))

        harness.controller.playNow(trackB)
        harness.player.setPosition(2_000)
        harness.events.emit(MpvEvent.EndFile(EndReason.ERROR))

        assertEquals(4, harness.player.loadedUrls.size)
        assertEquals("b", harness.controller.queue.value.current?.videoId)
    }
}
