package io.prismy.app.state

import io.prismy.core.lyrics.Lyrics
import io.prismy.core.lyrics.LyricsLine
import kotlin.math.abs

data class ActiveLyric(
    val lineIndex: Int,
    val wordIndex: Int?,
)

/** Pure timeline mapping used by the Now Playing lyric view. */
object LyricsTimeline {
    fun activeLineIndex(lines: List<LyricsLine>, positionMs: Long, offsetMs: Long = 0): Int {
        if (lines.isEmpty()) return -1
        val position = (positionMs + offsetMs).coerceAtLeast(0)
        var found = -1
        for (index in lines.indices) {
            if (lines[index].startMs <= position) found = index else break
        }
        return found
    }

    fun activeWordIndex(line: LyricsLine?, positionMs: Long, offsetMs: Long = 0): Int? {
        if (line == null || line.words.isEmpty()) return null
        val position = (positionMs + offsetMs).coerceAtLeast(0)
        return line.words.indexOfLast { it.startMs <= position }.takeIf { it >= 0 }
    }

    fun active(lyrics: Lyrics?, positionMs: Long): ActiveLyric {
        val lines = lyrics?.lines.orEmpty()
        val index = activeLineIndex(lines, positionMs, lyrics?.offsetMs ?: 0)
        return ActiveLyric(index, activeWordIndex(lines.getOrNull(index), positionMs, lyrics?.offsetMs ?: 0))
    }

    /** Nearest line to center the lyric viewport on; empty lyrics map to -1. */
    fun scrollTarget(lines: List<LyricsLine>, positionMs: Long): Int =
        activeLineIndex(lines, positionMs).coerceAtLeast(0)

    fun progressInLine(line: LyricsLine?, positionMs: Long): Float {
        line ?: return 0f
        val end = line.endMs ?: line.words.lastOrNull()?.endMs ?: (line.startMs + 4_000)
        if (end <= line.startMs) return 0f
        return ((positionMs - line.startMs).toFloat() / (end - line.startMs)).coerceIn(0f, 1f)
    }

    fun isNearLine(line: LyricsLine, positionMs: Long, windowMs: Long = 4_000): Boolean =
        abs(positionMs - line.startMs) <= windowMs
}
