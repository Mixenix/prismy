package io.prismy.core.linux

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Used on Windows/macOS: no D-Bus is available there. */
class NoOpMprisService : MprisService {
    private val mutableState = MutableStateFlow(MprisPlaybackState())
    override val state: StateFlow<MprisPlaybackState> = mutableState.asStateFlow()
    override suspend fun start() = Unit
    override suspend fun stop() = Unit
    override suspend fun updateMetadata(metadata: MprisMetadata, lengthMicros: Long?) = Unit
    override suspend fun updatePlaybackStatus(status: MprisPlaybackStatus, positionMicros: Long) = Unit
    override suspend fun updateVolume(volume: Double) = Unit
    override suspend fun updateLoopStatus(loopStatus: MprisLoopStatus) = Unit
    override suspend fun updateShuffle(shuffle: Boolean) = Unit
}
