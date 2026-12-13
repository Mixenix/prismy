package io.prismy.cli

import io.prismy.core.audio.DefaultLocalStreamServer
import io.prismy.core.audio.DefaultPlaybackController
import io.prismy.core.audio.MpvAudioPlayer
import io.prismy.core.audio.MpvPlayerConfig
import io.prismy.core.audio.PlaybackController
import io.prismy.core.audio.PlaybackStatus
import io.prismy.core.audio.RepeatMode
import io.prismy.core.audio.StreamCachePort
import io.prismy.core.linux.DefaultMprisService
import io.prismy.core.linux.MprisCommandListener
import io.prismy.core.linux.MprisLoopStatus
import io.prismy.core.linux.MprisMetadata
import io.prismy.core.linux.MprisPlaybackStatus
import io.prismy.core.music.StreamResolver
import io.prismy.core.music.Track
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.roundToInt

/**
 * Runs one track through the local stream server and mirrors the state to MPRIS 2. Cached
 * playback passes a resolver that always fails; the controller then uses the cache file and
 * never touches the network.
 */
internal suspend fun playWithMpris(
    track: Track,
    resolver: StreamResolver,
    client: OkHttpClient,
    cache: StreamCachePort,
    workingDirectory: Path,
    silent: Boolean,
    artUrl: String?,
): Int {
    val server = DefaultLocalStreamServer(
        client = client,
        resolver = resolver,
        workingDirectory = workingDirectory,
        cache = cache,
    )
    val mpvConfig = MpvPlayerConfig(
        extraArguments = if (silent) listOf("--ao=null") else emptyList(),
    )
    val player = MpvAudioPlayer(config = mpvConfig)
    val controller = DefaultPlaybackController(
        resolver = resolver,
        server = server,
        player = player,
        cache = cache,
        playerEvents = player.events,
    )
    val mpris = DefaultMprisService(commandListener = ControllerMprisListener(controller))
    val mprisStarted = try {
        mpris.start()
        true
    } catch (_: Exception) {
        false
    }
    if (!mprisStarted) {
        System.err.println("MPRIS is unavailable; continuing without media integration")
    }

    suspend fun updateMetadata() {
        if (!mprisStarted) return
        try {
            mpris.updateMetadata(
                MprisMetadata(
                    trackId = "/org/prismy/track/${track.videoId}",
                    title = track.title,
                    artists = track.artists,
                    album = track.album,
                    artUrl = artUrl,
                    lengthMicros = track.durationSeconds?.let { it * 1_000_000L },
                ),
                track.durationSeconds?.let { it * 1_000_000L },
            )
        } catch (_: Exception) {
            // MPRIS updates are best effort
        }
    }

    suspend fun updateState(status: PlaybackStatus, positionMs: Long, volumePercent: Int) {
        if (!mprisStarted) return
        val mprisStatus = when (status) {
            PlaybackStatus.PLAYING -> MprisPlaybackStatus.PLAYING
            PlaybackStatus.PAUSED -> MprisPlaybackStatus.PAUSED
            else -> MprisPlaybackStatus.STOPPED
        }
        try {
            mpris.updatePlaybackStatus(mprisStatus, positionMs.coerceAtLeast(0) * 1000)
            mpris.updateVolume((volumePercent / 100.0).coerceIn(0.0, 1.0))
        } catch (_: Exception) {
            // MPRIS updates are best effort
        }
    }

    val cleanup = Thread({
        try {
            runBlocking { server.stop() }
        } catch (_: Exception) {
            // best effort
        }
        try {
            runBlocking { player.release() }
        } catch (_: Exception) {
            // best effort
        }
        try {
            java.nio.file.Files.deleteIfExists(mpvConfig.socketPath)
        } catch (_: Exception) {
            // stale socket is harmless
        }
        if (mprisStarted) {
            try {
                runBlocking { mpris.stop() }
            } catch (_: Exception) {
                // best effort
            }
        }
    }, "prismy-cli-play-shutdown")
    Runtime.getRuntime().addShutdownHook(cleanup)
    try {
        println("Playing: ${track.title} — ${track.artistLine}")
        updateMetadata()
        try {
            controller.playNow(track)
        } catch (error: Exception) {
            System.err.println("Playback failed: ${error.message ?: error::class.simpleName}")
            return 1
        }
        val deadline = System.currentTimeMillis() +
            ((track.durationSeconds ?: 300).coerceIn(30, 900) + 60) * 1_000L
        updateState(PlaybackStatus.LOADING, 0, controller.playbackState.value.playerVolume())
        while (System.currentTimeMillis() < deadline) {
            delay(500)
            val state = controller.playbackState.value
            updateState(state.status, state.positionMs, state.playerVolume())
            when (state.status) {
                PlaybackStatus.ENDED -> return 0
                PlaybackStatus.ERROR -> {
                    System.err.println("Playback failed: ${state.error?.message ?: "unknown error"}")
                    return 1
                }
                else -> Unit
            }
        }
        return 0
    } finally {
        try {
            Runtime.getRuntime().removeShutdownHook(cleanup)
        } catch (_: IllegalStateException) {
            // shutting down
        }
        try {
            controller.close()
        } catch (_: Exception) {
            // best effort
        }
        try {
            player.release()
        } catch (_: Exception) {
            // best effort
        }
        try {
            java.nio.file.Files.deleteIfExists(mpvConfig.socketPath)
        } catch (_: Exception) {
            // stale socket is harmless
        }
        try {
            server.stop()
        } catch (_: Exception) {
            // best effort
        }
        if (mprisStarted) {
            try {
                mpris.stop()
            } catch (_: Exception) {
                // best effort
            }
        }
    }
}

private fun io.prismy.core.audio.PlaybackState.playerVolume(): Int = volumePercent

internal fun coverFileUrl(cacheRoot: Path, relativePath: String?): String? {
    if (relativePath == null) return null
    val file = cacheRoot.toAbsolutePath().normalize().resolve(relativePath).normalize()
    return if (file.startsWith(cacheRoot.toAbsolutePath().normalize()) && Files.isRegularFile(file)) {
        file.toUri().toString()
    } else {
        null
    }
}

private class ControllerMprisListener(
    private val controller: PlaybackController,
) : MprisCommandListener {
    override suspend fun onPlay() {
        if (controller.playbackState.value.status != PlaybackStatus.PLAYING) {
            controller.togglePlayPause()
        }
    }

    override suspend fun onPause() {
        if (controller.playbackState.value.status == PlaybackStatus.PLAYING) {
            controller.togglePlayPause()
        }
    }

    override suspend fun onPlayPause() = controller.togglePlayPause()

    override suspend fun onStop() = controller.stop()

    override suspend fun onNext() = controller.next()

    override suspend fun onPrevious() = controller.previous()

    override suspend fun onSeek(offsetMicros: Long) {
        val currentMicros = controller.playbackState.value.positionMs * 1000
        controller.seekTo(((currentMicros + offsetMicros).coerceAtLeast(0)) / 1000)
    }

    override suspend fun onSetPosition(trackId: String, positionMicros: Long) {
        controller.seekTo(positionMicros.coerceAtLeast(0) / 1000)
    }

    override suspend fun onSetVolume(volume: Double) {
        controller.setVolume((volume.coerceIn(0.0, 1.0) * 100).roundToInt())
    }

    override suspend fun onSetLoop(loopStatus: MprisLoopStatus) {
        val mode = when (loopStatus) {
            MprisLoopStatus.NONE -> RepeatMode.OFF
            MprisLoopStatus.TRACK -> RepeatMode.ONE
            MprisLoopStatus.PLAYLIST -> RepeatMode.ALL
        }
        controller.setRepeatMode(mode)
    }

    override suspend fun onSetShuffle(shuffle: Boolean) {
        controller.setShuffle(shuffle)
    }
}
