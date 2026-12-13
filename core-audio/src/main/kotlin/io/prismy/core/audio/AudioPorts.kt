package io.prismy.core.audio

import io.prismy.core.music.Track
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface MpvIpcClient {
    suspend fun connect()

    suspend fun disconnect()

    suspend fun command(vararg arguments: Any): Any?

    fun events(): Flow<MpvEvent>
}

interface AudioPlayer {
    val state: StateFlow<PlaybackState>

    suspend fun load(streamUrl: String, startAtMs: Long = 0)

    suspend fun play()

    suspend fun pause()

    suspend fun togglePause()

    suspend fun stop()

    suspend fun seekTo(positionMs: Long)

    suspend fun setVolume(percent: Int)

    suspend fun setMuted(muted: Boolean)

    suspend fun setSpeed(speed: Double)

    suspend fun setPitch(pitch: Double)

    suspend fun setEqualizer(settings: EqualizerSettings)

    suspend fun setNormalization(enabled: Boolean)

    suspend fun release()
}

/**
 * Serves `http://127.0.0.1:<port>/stream/<videoId>` for mpv while tapping the proxied
 * upstream stream into the cache directory. mpv never talks to the network itself.
 */
interface LocalStreamServer {
    suspend fun start(): Int

    suspend fun stop()

    fun urlFor(videoId: String, fileExtension: String): String
}

interface PlaybackController {
    val playbackState: StateFlow<PlaybackState>
    val queue: StateFlow<PlaybackQueue>

    suspend fun playNow(track: Track)

    suspend fun setQueue(tracks: List<Track>, startIndex: Int = 0)

    suspend fun togglePlayPause()

    suspend fun next()

    suspend fun previous()

    suspend fun seekTo(positionMs: Long)

    suspend fun stop()

    suspend fun setRepeatMode(mode: RepeatMode)

    suspend fun setShuffle(enabled: Boolean)

    suspend fun setVolume(percent: Int)
}
