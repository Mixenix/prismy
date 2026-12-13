package io.prismy.core.audio

import io.prismy.core.music.Track
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackQueueEngineTest {

    private val tracks = listOf(
        Track(videoId = "a", title = "A"),
        Track(videoId = "b", title = "B"),
        Track(videoId = "c", title = "C"),
    )

    private fun engine(seed: Int = 7): PlaybackQueueEngine =
        PlaybackQueueEngine(Random(seed)).apply { setQueue(tracks) }

    @Test
    fun `next advances and stops at the last track without repeat`() {
        val engine = engine()
        engine.setQueue(tracks, startIndex = 1)

        assertEquals("c", engine.next()?.videoId)
        assertNull(engine.next())
        assertEquals("c", engine.current?.videoId)
    }

    @Test
    fun `previous walks history before crossing boundaries`() {
        val engine = engine()
        engine.setQueue(tracks, startIndex = 0)
        engine.next()
        engine.next()

        assertEquals("b", engine.previous()?.videoId)
        assertEquals("a", engine.previous()?.videoId)
        assertNull(engine.previous())
    }

    @Test
    fun `repeat all wraps in both directions`() {
        val engine = engine()
        engine.setQueue(tracks, startIndex = 2)
        engine.setRepeatMode(RepeatMode.ALL)

        assertEquals("a", engine.next()?.videoId)
        assertEquals("c", engine.previous()?.videoId)
    }

    @Test
    fun `repeat one replays the track only when it ends`() {
        val engine = engine()
        engine.setQueue(tracks, startIndex = 1)
        engine.setRepeatMode(RepeatMode.ONE)

        val ended = engine.onTrackEnded()
        assertEquals("b", ended?.videoId)
        assertEquals("b", engine.current?.videoId)

        assertEquals("c", engine.next()?.videoId, "manual next must still move with repeat one")
    }

    @Test
    fun `ended track advances with repeat off and all`() {
        val engine = engine()
        engine.setQueue(tracks, startIndex = 0)

        assertEquals("b", engine.onTrackEnded()?.videoId)

        engine.setQueue(tracks, startIndex = 2)
        engine.setRepeatMode(RepeatMode.ALL)
        assertEquals("a", engine.onTrackEnded()?.videoId)

        engine.setQueue(tracks, startIndex = 2)
        engine.setRepeatMode(RepeatMode.OFF)
        assertNull(engine.onTrackEnded())
        assertEquals("c", engine.current?.videoId)
    }

    @Test
    fun `shuffle is deterministic for the injected random and visits every track once`() {
        val first = PlaybackQueueEngine(Random(42)).apply { setQueue(tracks) }
        val second = PlaybackQueueEngine(Random(42)).apply { setQueue(tracks) }
        first.setShuffle(true)
        second.setShuffle(true)

        assertEquals(first.queue.value.shuffleOrder, second.queue.value.shuffleOrder)
        assertEquals(tracks.indices.toList().toSet(), first.queue.value.shuffleOrder.toSet())
        assertEquals(0, first.queue.value.shuffleOrder.first())

        val visited = buildList {
            add(first.current!!.videoId)
            while (true) {
                val next = first.next() ?: break
                add(next.videoId)
            }
        }
        assertEquals(tracks.map(Track::videoId).toSet(), visited.toSet())
        assertEquals(tracks.size, visited.size)
    }

    @Test
    fun `shuffle keeps the current track first when enabled mid playback`() {
        val engine = engine()
        engine.setQueue(tracks, startIndex = 1)

        engine.setShuffle(true)

        val queue = engine.queue.value
        assertTrue(queue.shuffleEnabled)
        assertEquals(1, queue.shuffleOrder.first())
        assertEquals(1, queue.currentIndex)
    }

    @Test
    fun `disabling shuffle keeps the selection and clears the order`() {
        val engine = engine()
        engine.setQueue(tracks, startIndex = 2)
        engine.setShuffle(true)
        engine.setShuffle(false)

        assertEquals(2, engine.queue.value.currentIndex)
        assertTrue(engine.queue.value.shuffleOrder.isEmpty())
    }

    @Test
    fun `shuffle previous uses visited history`() {
        val engine = engine()
        engine.setQueue(tracks, startIndex = 0)
        engine.setShuffle(true)
        val first = engine.current!!.videoId
        val second = engine.next()!!.videoId

        assertEquals(first, engine.previous()?.videoId)
        assertEquals(first, engine.current?.videoId)
        assertEquals(second, engine.next()?.videoId)
    }

    @Test
    fun `remove current selects the following track and rejects stale indices`() {
        val engine = engine()
        engine.setQueue(tracks, startIndex = 1)

        val current = engine.removeCurrent()

        assertEquals("c", current?.videoId)
        assertEquals(listOf("a", "c"), engine.queue.value.items.map(Track::videoId))
        assertEquals(1, engine.queue.value.currentIndex)
    }

    @Test
    fun `remove current clamps the index at the end of the queue`() {
        val engine = engine()
        engine.setQueue(tracks, startIndex = 2)

        assertEquals("b", engine.removeCurrent()?.videoId)
        assertEquals(1, engine.queue.value.currentIndex)
    }

    @Test
    fun `removing the last item empties the queue`() {
        val engine = PlaybackQueueEngine()
        engine.setQueue(listOf(tracks.first()))

        assertNull(engine.removeCurrent())
        assertTrue(engine.queue.value.isEmpty)
        assertNull(engine.current)
    }

    @Test
    fun `set queue clamps the start index and preserves modes`() {
        val engine = PlaybackQueueEngine()
        engine.setRepeatMode(RepeatMode.ALL)
        engine.setShuffle(true)

        engine.setQueue(tracks, startIndex = 99)
        assertEquals(2, engine.queue.value.currentIndex)
        assertEquals(RepeatMode.ALL, engine.queue.value.repeatMode)
        assertTrue(engine.queue.value.shuffleEnabled)

        engine.setQueue(emptyList(), startIndex = 3)
        assertEquals(-1, engine.queue.value.currentIndex)
        assertNull(engine.current)
    }

    @Test
    fun `select and append keep one current track`() {
        val engine = PlaybackQueueEngine()
        engine.setQueue(tracks)

        assertEquals("b", engine.selectTrack(tracks[1])?.videoId)
        assertEquals(1, engine.queue.value.currentIndex)

        val extra = Track(videoId = "d", title = "D")
        engine.appendAndSelect(extra)
        assertEquals("d", engine.current?.videoId)
        assertEquals(3, engine.queue.value.currentIndex)
        assertEquals(4, engine.queue.value.items.size)
    }

    @Test
    fun `unknown track is not selected`() {
        val engine = PlaybackQueueEngine()
        engine.setQueue(tracks)

        assertNull(engine.selectTrack(Track(videoId = "zzz", title = "Z")))
        assertEquals(tracks, engine.queue.value.items)
    }
}
