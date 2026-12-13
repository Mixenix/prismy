package io.prismy.core.linux

import kotlin.test.Test
import kotlin.test.assertEquals

class MprisPlaybackStatusTest {
    @Test
    fun `dbus values use the mpris spelling`() {
        assertEquals("Playing", MprisPlaybackStatus.PLAYING.dbusValue)
        assertEquals("Paused", MprisPlaybackStatus.PAUSED.dbusValue)
        assertEquals("Stopped", MprisPlaybackStatus.STOPPED.dbusValue)
    }
}
