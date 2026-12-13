package io.prismy.core.linux

interface MprisCommandListener {
    suspend fun onPlay() {}

    suspend fun onPause() {}

    suspend fun onPlayPause() {}

    suspend fun onStop() {}

    suspend fun onNext() {}

    suspend fun onPrevious() {}

    suspend fun onSeek(offsetMicros: Long) {}

    suspend fun onSetPosition(trackId: String, positionMicros: Long) {}

    suspend fun onSetVolume(volume: Double) {}

    suspend fun onSetLoop(loopStatus: MprisLoopStatus) {}

    suspend fun onSetShuffle(shuffle: Boolean) {}
}
