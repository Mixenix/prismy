package io.prismy.core.audio

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class PlaybackYieldGateTest {
    @Test
    fun `gate waits while playback is buffering and releases after start`() = runTest {
        val gate = PlaybackYieldGate(timeoutMs = 2_000, pollMs = 10)
        gate.markStarting()
        val waiting = async {
            gate.awaitPlaying()
            "released"
        }
        delay(30)
        assertEquals(false, waiting.isCompleted)
        gate.markStarted()
        assertEquals("released", waiting.await())
    }

    @Test
    fun `gate falls through after its timeout`() = runTest {
        val gate = PlaybackYieldGate(timeoutMs = 50, pollMs = 10)
        gate.markStarting()
        gate.awaitPlaying()
    }
}
