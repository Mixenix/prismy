package io.prismy.core.audio

import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Background work waits while the current track is still starting/buffering, so it does not
 * compete with the VPN/stream connection for the first seconds.
 */
class PlaybackYieldGate(
    private val timeoutMs: Long = 8_000,
    private val pollMs: Long = 150,
) {
    private val starting = AtomicBoolean(false)

    fun markStarting() {
        starting.set(true)
    }

    fun markStarted() {
        starting.set(false)
    }

    suspend fun awaitPlaying() {
        var waited = 0L
        while (starting.get() && waited < timeoutMs) {
            delay(pollMs)
            waited += pollMs
        }
    }
}
