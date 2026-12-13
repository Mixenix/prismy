package io.prismy.core.audio

import io.prismy.core.music.Track

enum class PlaybackStatus {
    IDLE,
    LOADING,
    PLAYING,
    PAUSED,
    BUFFERING,
    ENDED,
    ERROR,
}

enum class RepeatMode {
    OFF,
    ONE,
    ALL,
}

data class PlaybackState(
    val status: PlaybackStatus = PlaybackStatus.IDLE,
    val track: Track? = null,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val volumePercent: Int = 100,
    val muted: Boolean = false,
    val speed: Double = 1.0,
    val pitch: Double = 1.0,
    val buffering: Boolean = false,
    val error: AudioError? = null,
)

data class PlaybackQueue(
    val items: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val shuffleEnabled: Boolean = false,
    val shuffleOrder: List<Int> = emptyList(),
) {
    val current: Track? get() = items.getOrNull(currentIndex)

    val isEmpty: Boolean get() = items.isEmpty()

    val upcoming: List<Track>
        get() = when {
            currentIndex in items.indices -> items.drop(currentIndex + 1)
            else -> items
        }
}

data class EqBand(
    val frequencyHz: Int,
    val gainDb: Float,
)

data class EqualizerSettings(
    val enabled: Boolean = false,
    val bands: List<EqBand> = DEFAULT_BANDS,
) {
    companion object {
        val DEFAULT_BANDS = listOf(
            EqBand(31, 0f),
            EqBand(62, 0f),
            EqBand(125, 0f),
            EqBand(250, 0f),
            EqBand(500, 0f),
            EqBand(1_000, 0f),
            EqBand(2_000, 0f),
            EqBand(4_000, 0f),
            EqBand(8_000, 0f),
            EqBand(16_000, 0f),
        )
    }
}

data class PlaybackSettings(
    val volumePercent: Int = 100,
    val speed: Double = 1.0,
    val pitch: Double = 1.0,
    val normalizationEnabled: Boolean = true,
    val equalizer: EqualizerSettings = EqualizerSettings(),
)

data class StreamHandle(
    val url: String,
    val port: Int,
    val videoId: String,
)

enum class EndReason {
    EOF,
    STOP,
    ERROR,
    QUIT,
    REDIRECT,
    UNKNOWN,
}

sealed interface MpvEvent {
    data class FileLoaded(val durationMs: Long) : MpvEvent
    data class EndFile(val reason: EndReason) : MpvEvent
    data class PausedChanged(val paused: Boolean) : MpvEvent
    data class PlaybackRestart(val positionMs: Long) : MpvEvent
    data class PropertyChanged(val name: String, val value: Any?) : MpvEvent
    data class ErrorMessage(val message: String) : MpvEvent
}
