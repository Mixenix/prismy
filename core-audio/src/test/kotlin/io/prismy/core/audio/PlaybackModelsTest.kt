package io.prismy.core.audio

import io.prismy.core.music.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlaybackQueueTest {
    private val tracks = listOf(
        Track(videoId = "a", title = "A"),
        Track(videoId = "b", title = "B"),
        Track(videoId = "c", title = "C"),
    )

    @Test
    fun `current track follows the index`() {
        val queue = PlaybackQueue(items = tracks, currentIndex = 1)

        assertEquals("b", queue.current?.videoId)
        assertEquals(listOf("c"), queue.upcoming.map(Track::videoId))
    }

    @Test
    fun `empty queue has no current track`() {
        val queue = PlaybackQueue()

        assertNull(queue.current)
        assertEquals(true, queue.isEmpty)
    }
}

class EqualizerDefaultsTest {
    @Test
    fun `default equalizer is disabled with flat ten bands`() {
        val settings = EqualizerSettings()

        assertEquals(10, settings.bands.size)
        assertEquals(0f, settings.bands.first().gainDb)
        assertEquals(false, settings.enabled)
    }
}
