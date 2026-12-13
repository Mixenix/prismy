package io.prismy.core.linux

import java.nio.file.Path

enum class MprisPlaybackStatus(val dbusValue: String) {
    PLAYING("Playing"),
    PAUSED("Paused"),
    STOPPED("Stopped"),
}

enum class MprisLoopStatus(val dbusValue: String, val repeatModeName: String) {
    NONE("None", "OFF"),
    TRACK("Track", "ONE"),
    PLAYLIST("Playlist", "ALL");

    companion object {
        fun fromDbusValue(value: String): MprisLoopStatus? =
            entries.firstOrNull { it.dbusValue == value }

        fun fromRepeatModeName(name: String): MprisLoopStatus =
            entries.firstOrNull { it.repeatModeName.equals(name, ignoreCase = true) } ?: NONE
    }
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
    val loopStatus: MprisLoopStatus = MprisLoopStatus.NONE,
    val shuffle: Boolean = false,
    val rate: Double = 1.0,
    val canPlay: Boolean = true,
    val canPause: Boolean = true,
    val canGoNext: Boolean = true,
    val canGoPrevious: Boolean = true,
    val canControl: Boolean = true,
)

data class DirectoryPickResult(
    val selectedPath: Path?,
    val cancelled: Boolean = false,
)
