package io.prismy.core.linux

import kotlinx.coroutines.flow.StateFlow
import java.nio.file.Path

interface MprisService {
    val state: StateFlow<MprisPlaybackState>

    suspend fun start()

    suspend fun stop()

    suspend fun updateMetadata(metadata: MprisMetadata, lengthMicros: Long?)

    suspend fun updatePlaybackStatus(status: MprisPlaybackStatus, positionMicros: Long)

    suspend fun updateVolume(volume: Double)

    suspend fun updateLoopStatus(loopStatus: MprisLoopStatus) = Unit

    suspend fun updateShuffle(shuffle: Boolean) = Unit
}

interface DirectoryPicker {
    val available: Boolean

    suspend fun pickDirectory(title: String, initialDirectory: Path? = null): DirectoryPickResult
}

interface SystemTrayService {
    suspend fun install()

    suspend fun remove()
}
