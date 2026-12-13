package io.prismy.core.audio

import io.prismy.core.music.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.random.Random

/**
 * Owns the playback queue state (`PlaybackQueue`) and the navigation rules for it.
 *
 * Manual [next]/[previous] always move through the queue; [onTrackEnded] additionally replays
 * the current track in [RepeatMode.ONE]. Boundaries without repetition return `null` and leave
 * the selection untouched. Shuffle order is generated from the injected [random] so the
 * navigation is deterministic for tests.
 */
class PlaybackQueueEngine(private val random: Random = Random.Default) {

    private val _queue = MutableStateFlow(PlaybackQueue())
    val queue: StateFlow<PlaybackQueue> = _queue.asStateFlow()

    private val history = ArrayDeque<Int>()

    val current: Track? get() = _queue.value.current

    val historyIndices: List<Int> get() = history.toList()

    fun setQueue(tracks: List<Track>, startIndex: Int = 0): PlaybackQueue {
        val index = if (tracks.isEmpty()) -1 else startIndex.coerceIn(0, tracks.lastIndex)
        history.clear()
        val previous = _queue.value
        val order = if (previous.shuffleEnabled) shuffleOrder(tracks.size, index) else emptyList()
        return publish(
            previous.copy(
                items = tracks,
                currentIndex = index,
                shuffleOrder = order,
            ),
        )
    }

    fun setRepeatMode(mode: RepeatMode): PlaybackQueue =
        publish(_queue.value.copy(repeatMode = mode))

    fun setShuffle(enabled: Boolean): PlaybackQueue {
        val previous = _queue.value
        if (previous.shuffleEnabled == enabled) return previous
        history.clear()
        val order = if (enabled) shuffleOrder(previous.items.size, previous.currentIndex) else emptyList()
        return publish(previous.copy(shuffleEnabled = enabled, shuffleOrder = order))
    }

    fun selectTrack(track: Track): Track? {
        val previous = _queue.value
        val index = previous.items.indexOfFirst { it.videoId == track.videoId }
        if (index < 0) return null
        history.clear()
        val order = if (previous.shuffleEnabled) shuffleOrder(previous.items.size, index) else emptyList()
        publish(previous.copy(currentIndex = index, shuffleOrder = order))
        return previous.items[index]
    }

    fun appendAndSelect(track: Track): Track {
        val previous = _queue.value
        val items = previous.items + track
        val index = items.lastIndex
        history.clear()
        val order = if (previous.shuffleEnabled) shuffleOrder(items.size, index) else emptyList()
        publish(previous.copy(items = items, currentIndex = index, shuffleOrder = order))
        return track
    }

    fun next(): Track? {
        val previous = _queue.value
        val from = previous.currentIndex
        if (from !in previous.items.indices) return null
        val target = nextIndex(previous, from) ?: return null
        remember(from)
        return publish(previous.copy(currentIndex = target)).current
    }

    fun previous(): Track? {
        val previous = _queue.value
        val from = previous.currentIndex
        if (from !in previous.items.indices) return null
        if (history.isNotEmpty()) {
            val restored = history.removeLast().coerceIn(0, previous.items.lastIndex)
            return publish(previous.copy(currentIndex = restored)).current
        }
        val target = previousIndex(previous, from) ?: return null
        return publish(previous.copy(currentIndex = target)).current
    }

    fun onTrackEnded(): Track? {
        val previous = _queue.value
        if (previous.current == null) return null
        if (previous.repeatMode == RepeatMode.ONE) return previous.current
        return next()
    }

    fun removeCurrent(): Track? {
        val previous = _queue.value
        val removed = previous.currentIndex
        if (removed !in previous.items.indices) return previous.current
        val items = previous.items.toMutableList().apply { removeAt(removed) }
        history.clear()
        if (items.isEmpty()) {
            publish(previous.copy(items = emptyList(), currentIndex = -1, shuffleOrder = emptyList()))
            return null
        }
        val index = removed.coerceAtMost(items.lastIndex)
        val order = if (previous.shuffleEnabled) {
            val remapped = previous.shuffleOrder
                .filter { it != removed }
                .map { if (it > removed) it - 1 else it }
            listOf(index) + remapped.filter { it != index }
        } else {
            emptyList()
        }
        publish(previous.copy(items = items, currentIndex = index, shuffleOrder = order))
        return items[index]
    }

    private fun nextIndex(queue: PlaybackQueue, from: Int): Int? {
        val order = queue.shuffleOrder
        return if (queue.shuffleEnabled && order.isNotEmpty()) {
            val position = order.indexOf(from).takeIf { it >= 0 } ?: return null
            when {
                position + 1 < order.size -> order[position + 1]
                queue.repeatMode == RepeatMode.ALL -> order.first()
                else -> null
            }
        } else {
            when {
                from + 1 < queue.items.size -> from + 1
                queue.repeatMode == RepeatMode.ALL -> 0
                else -> null
            }
        }
    }

    private fun previousIndex(queue: PlaybackQueue, from: Int): Int? {
        val order = queue.shuffleOrder
        return if (queue.shuffleEnabled && order.isNotEmpty()) {
            val position = order.indexOf(from).takeIf { it >= 0 } ?: return null
            when {
                position > 0 -> order[position - 1]
                queue.repeatMode == RepeatMode.ALL -> order.last()
                else -> null
            }
        } else {
            when {
                from > 0 -> from - 1
                queue.repeatMode == RepeatMode.ALL -> queue.items.lastIndex
                else -> null
            }
        }
    }

    private fun shuffleOrder(size: Int, first: Int): List<Int> {
        if (size <= 0) return emptyList()
        if (first !in 0 until size) return (0 until size).shuffled(random)
        val rest = (0 until size).filter { it != first }.shuffled(random)
        return listOf(first) + rest
    }

    private fun remember(index: Int) {
        history.addLast(index)
        while (history.size > MAX_HISTORY) history.removeFirst()
    }

    private fun publish(queue: PlaybackQueue): PlaybackQueue {
        _queue.value = queue
        return queue
    }

    private companion object {
        const val MAX_HISTORY = 200
    }
}
