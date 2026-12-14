package io.prismy.core.audio

import io.prismy.core.music.AudioQuality
import io.prismy.core.music.ResolvedStream
import io.prismy.core.music.TrackPrefetcher
import io.prismy.core.music.StreamResolver
import io.prismy.core.music.Track
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.file.Files
import java.time.Clock
import kotlin.random.Random

/**
 * Single source of truth for playback. Decides between a cached local file and the local HTTP
 * stream server, drives [AudioPlayer], and performs the one-shot recovery scenario required by
 * FR-AUD-6: on an mpv playback error the stream URL is re-resolved through the current
 * [StreamResolver] and playback restarts at the last known position without skipping the track.
 */
class DefaultPlaybackController(
    private val resolver: StreamResolver,
    private val server: LocalStreamServer,
    private val player: AudioPlayer,
    private val cache: StreamCachePort = NoOpStreamCachePort(),
    private val playerEvents: Flow<MpvEvent> = emptyFlow(),
    private val clock: Clock = Clock.systemUTC(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    random: Random = Random.Default,
) : PlaybackController {
    /** Connected by the composition root: next-track prefetch and selected audio quality. */
    var trackPrefetcher: TrackPrefetcher? = null
    var audioQualityProvider: () -> AudioQuality = { AudioQuality.STANDARD }
    var yieldGate: PlaybackYieldGate? = null

    private val engine = PlaybackQueueEngine(random)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val mutex = Mutex()

    private val _playbackState = MutableStateFlow(player.state.value.copy(track = null))
    override val playbackState: StateFlow<PlaybackState> = _playbackState.asStateFlow()
    override val queue: StateFlow<PlaybackQueue> = engine.queue

    @Volatile
    private var playingTrack: Track? = null

    @Volatile
    private var recoveryAttempted = false

    init {
        scope.launch {
            player.state.collect { state ->
                _playbackState.value = state.copy(track = playingTrack ?: state.track)
                when (state.status) {
                    PlaybackStatus.LOADING, PlaybackStatus.BUFFERING -> yieldGate?.markStarting()
                    else -> yieldGate?.markStarted()
                }
                maybePrefetchNext(state)
            }
        }
        scope.launch {
            playerEvents.collect { event -> onMpvEvent(event) }
        }
    }

    override suspend fun playNow(track: Track) {
        mutex.withLock {
            val selected = engine.selectTrack(track) ?: engine.appendAndSelect(track)
            playTrack(selected, startAtMs = 0)
        }
    }

    override suspend fun setQueue(tracks: List<Track>, startIndex: Int) {
        mutex.withLock {
            engine.setQueue(tracks, startIndex)
        }
    }

    override suspend fun togglePlayPause() {
        mutex.withLock {
            when (player.state.value.status) {
                PlaybackStatus.PLAYING -> player.pause()
                PlaybackStatus.PAUSED,
                PlaybackStatus.LOADING,
                PlaybackStatus.BUFFERING,
                -> player.play()
                else -> engine.current?.let { playTrack(it, startAtMs = 0) }
            }
        }
    }

    override suspend fun next() {
        mutex.withLock {
            val target = engine.next() ?: return@withLock
            playTrack(target, startAtMs = 0)
        }
    }

    override suspend fun previous() {
        mutex.withLock {
            val target = engine.previous() ?: return@withLock
            playTrack(target, startAtMs = 0)
        }
    }

    override suspend fun seekTo(positionMs: Long) {
        player.seekTo(positionMs)
    }

    override suspend fun stop() {
        mutex.withLock {
            player.stop()
        }
    }

    override suspend fun setRepeatMode(mode: RepeatMode) {
        mutex.withLock {
            engine.setRepeatMode(mode)
        }
    }

    override suspend fun setShuffle(enabled: Boolean) {
        mutex.withLock {
            engine.setShuffle(enabled)
        }
    }

    override suspend fun setVolume(percent: Int) {
        player.setVolume(percent)
    }

    fun close() {
        scope.cancel()
    }

    private suspend fun playTrack(track: Track, startAtMs: Long) {
        recoveryAttempted = false
        playingTrack = track
        _playbackState.value = PlaybackState(
            status = PlaybackStatus.LOADING,
            track = track,
            positionMs = startAtMs,
            volumePercent = player.state.value.volumePercent,
        )
        try {
            val cachedFile = cache.cachedFile(track.videoId)?.takeIf { Files.isRegularFile(it) }
            if (cachedFile != null) {
                player.load(cachedFile.toUri().toString(), startAtMs)
            } else {
                val stream = resolveFresh(track.videoId)
                server.start()
                player.load(
                    server.urlFor(track.videoId, StreamMimeTypes.extensionFor(stream.mimeType)),
                    startAtMs,
                )
            }
            player.play()
        } catch (failure: Exception) {
            val error = failure.toAudioError(track.videoId)
            _playbackState.value = _playbackState.value.copy(
                status = PlaybackStatus.ERROR,
                track = track,
                error = error,
            )
            throw error
        }
    }

    private suspend fun onMpvEvent(event: MpvEvent) {
        when (event) {
            is MpvEvent.EndFile -> when (event.reason) {
                EndReason.ERROR -> recoverCurrentTrack()
                EndReason.EOF -> handleTrackEnded()
                else -> Unit
            }
            is MpvEvent.ErrorMessage -> recoverCurrentTrack()
            else -> Unit
        }
    }

    private suspend fun handleTrackEnded() {
        mutex.withLock {
            val nextTrack = engine.onTrackEnded() ?: run {
                _playbackState.value = _playbackState.value.copy(
                    status = PlaybackStatus.ENDED,
                    track = playingTrack,
                )
                return@withLock
            }
            try {
                playTrack(nextTrack, startAtMs = 0)
            } catch (_: AudioError) {
            }
        }
    }

    private suspend fun recoverCurrentTrack() {
        mutex.withLock {
            val track = playingTrack ?: engine.current ?: return@withLock
            if (recoveryAttempted) {
                _playbackState.value = _playbackState.value.copy(
                    status = PlaybackStatus.ERROR,
                    track = track,
                    error = AudioError.StreamRecoveryFailed(track.videoId),
                )
                return@withLock
            }
            recoveryAttempted = true
            playingTrack = track
            val position = player.state.value.positionMs.coerceAtLeast(0)
            _playbackState.value = _playbackState.value.copy(
                status = PlaybackStatus.BUFFERING,
                track = track,
                positionMs = position,
                error = null,
            )
            try {
                val stream = resolveFresh(track.videoId)
                server.start()
                player.load(
                    server.urlFor(track.videoId, StreamMimeTypes.extensionFor(stream.mimeType)),
                    position,
                )
                player.play()
            } catch (failure: Exception) {
                val error = failure as? AudioError ?: AudioError.StreamRecoveryFailed(track.videoId)
                _playbackState.value = _playbackState.value.copy(
                    status = PlaybackStatus.ERROR,
                    track = track,
                    error = error,
                )
            }
        }
    }

    private suspend fun resolveFresh(videoId: String): ResolvedStream {
        var stream = resolver.resolve(videoId, audioQualityProvider())
        if (!clock.instant().isBefore(stream.expiresAt)) {
            stream = resolver.resolve(videoId)
        }
        return stream
    }

    private fun maybePrefetchNext(state: PlaybackState) {
        val prefetcher = trackPrefetcher ?: return
        val track = playingTrack ?: return
        if (state.status != PlaybackStatus.PLAYING) return
        val duration = state.durationMs
        val position = state.positionMs
        val nearEnd = duration > 0 && (position >= duration * 0.7 || duration - position <= 20_000)
        if (!nearEnd) return
        val queue = engine.queue.value
        val next = queue.items.getOrNull(queue.currentIndex + 1) ?: return
        if (next.videoId == track.videoId) return
        scope.launch { prefetcher.prefetch(next, audioQualityProvider()) }
    }

    private fun Exception.toAudioError(videoId: String): AudioError =
        this as? AudioError ?: AudioError.StreamStartFailed(videoId, this)
}
