package io.prismy.core.linux

import java.nio.file.Path

enum class MprisPlaybackStatus(val dbusValue: String) {
    PLAYING("Playing"),
    PAUSED("Paused"),
    STOPPED("Stopped"),
}

data class MprisMetadata(
    val trackId: String? = null,
    val title: String? = null,
    val artists: List<String> = emptyList(),
    val album: String? = null,
    val artUrl: String? = null,
    val lengthMicros: Long? = null,
)

data class MprisPlaybackState(
    val status: MprisPlaybackStatus = MprisPlaybackStatus.STOPPED,
    val metadata: MprisMetadata = MprisMetadata(),
    val positionMicros: Long = 0,
    val volume: Double = 1.0,
    val canSeek: Boolean = true,
)

data class DirectoryPickResult(
    val selectedPath: Path?,
    val cancelled: Boolean = false,
)
