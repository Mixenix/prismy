package io.prismy.cli

import io.prismy.core.lyrics.Lyrics
import io.prismy.core.lyrics.LyricsLine

/** Serializes cached lyrics back to a plain/enhanced LRC document. */
internal fun renderLrc(lyrics: Lyrics): String {
    if (!lyrics.synced || lyrics.lines.isEmpty()) {
        return lyrics.plainText?.trimEnd().orEmpty() + "\n"
    }
    val builder = StringBuilder()
    if (lyrics.offsetMs != 0L) builder.append("[offset:").append(lyrics.offsetMs).append("]\n")
    lyrics.lines.forEach { line -> builder.append(renderLine(line)).append('\n') }
    return builder.toString()
}

private fun renderLine(line: LyricsLine): String {
    val timestamp = formatTimestamp(line.startMs)
    if (line.words.isEmpty()) return "$timestamp${line.text}"
    val words = line.words.joinToString("") { word ->
        "<${formatWordTimestamp(word.startMs)}>${word.text} "
    }.trimEnd()
    return "$timestamp$words"
}

private fun formatWordTimestamp(ms: Long): String {
    val safe = ms.coerceAtLeast(0)
    return "%02d:%02d.%02d".format(
        safe / 60_000,
        (safe / 1_000) % 60,
        (safe % 1_000) / 10,
    )
}

private fun formatTimestamp(ms: Long): String {
    val safe = ms.coerceAtLeast(0)
    return "[%02d:%02d.%02d]".format(
        safe / 60_000,
        (safe / 1_000) % 60,
        (safe % 1_000) / 10,
    )
}
