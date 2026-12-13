package io.prismy.core.lyrics

/**
 * Parses plain and enhanced LRC. A positive `[offset:]` advances timestamps, as defined by the
 * LRC convention. When a karaoke line has neither a following timestamp nor a trailing word
 * marker, its last word end is estimated from the word length.
 */
class DefaultLrcParser : LrcParser {

    override fun parse(lrcText: String): Lyrics {
        val rawLines = lrcText.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val offsetMs = readOffsetMs(rawLines)
        val entries = rawLines
            .flatMap { parseLine(it, offsetMs) }
            .sortedBy { it.startMs }
        return Lyrics(
            lines = deriveLines(entries),
            synced = entries.isNotEmpty(),
            source = LyricsSource.LOCAL_FILE,
            offsetMs = offsetMs,
        )
    }

    private fun readOffsetMs(rawLines: List<String>): Long {
        var offsetMs = 0L
        for (rawLine in rawLines) {
            val metadata = METADATA_TAG.matchEntire(rawLine.trim()) ?: continue
            if (!metadata.groupValues[1].equals("offset", ignoreCase = true)) continue
            offsetMs = metadata.groupValues[2].trim().removePrefix("+").toLongOrNull() ?: offsetMs
        }
        return offsetMs
    }

    private fun parseLine(rawLine: String, offsetMs: Long): List<RawLine> {
        val line = rawLine.trim()
        if (line.isEmpty()) return emptyList()

        var cursor = 0
        val starts = mutableListOf<Long>()
        while (true) {
            val timestamp = LINE_TIMESTAMP.matchAt(line, cursor) ?: break
            starts += timestamp.toTimeMs() ?: return emptyList()
            cursor = timestamp.range.last + 1
            while (cursor < line.length && line[cursor] == ' ') cursor++
        }
        if (starts.isEmpty()) return emptyList()

        val content = line.substring(cursor).trim()
        if (content.isEmpty()) return emptyList()
        val parsedContent = parseContent(content, starts.first())
            ?: ParsedContent(WORD_TIMESTAMP.replace(content, "").trim(), emptyList(), null)
        if (parsedContent.text.isEmpty() && parsedContent.words.isEmpty()) return emptyList()

        val baseStartMs = starts.first()
        return starts.map { startMs ->
            val shiftMs = startMs - baseStartMs
            RawLine(
                startMs = adjust(startMs, offsetMs),
                text = parsedContent.text,
                words = parsedContent.words.map { it.copy(startMs = adjust(it.startMs + shiftMs, offsetMs)) },
                explicitEndMs = parsedContent.explicitEndMs?.let { adjust(it + shiftMs, offsetMs) },
            )
        }
    }

    private fun parseContent(content: String, lineStartMs: Long): ParsedContent? {
        val tags = WORD_TIMESTAMP.findAll(content).toList()
        if (tags.isEmpty()) return ParsedContent(content, emptyList(), null)
        val starts = tags.map { it.toTimeMs() ?: return null }

        val words = mutableListOf<RawWord>()
        val prefix = content.substring(0, tags.first().range.first).trim()
        if (prefix.isNotEmpty()) words += RawWord(lineStartMs, prefix)

        var explicitEndMs: Long? = null
        tags.forEachIndexed { index, tag ->
            val wordEnd = tags.getOrNull(index + 1)?.range?.first ?: content.length
            val wordText = content.substring(tag.range.last + 1, wordEnd).trim()
            if (wordText.isEmpty()) {
                if (index == tags.lastIndex) explicitEndMs = starts[index]
            } else {
                words += RawWord(starts[index], wordText)
            }
        }
        return ParsedContent(
            text = WORD_TIMESTAMP.replace(content, "").trim(),
            words = words.sortedBy { it.startMs },
            explicitEndMs = explicitEndMs,
        )
    }

    private fun deriveLines(entries: List<RawLine>): List<LyricsLine> =
        entries.mapIndexed { index, entry ->
            val lineEndMs = entries.getOrNull(index + 1)?.startMs ?: entry.explicitEndMs
            LyricsLine(
                startMs = entry.startMs,
                endMs = lineEndMs,
                text = entry.text,
                words = deriveWords(entry.words, lineEndMs),
            )
        }

    private fun deriveWords(words: List<RawWord>, lineEndMs: Long?): List<KaraokeWord> =
        words.mapIndexed { index, word ->
            val endMs = words.getOrNull(index + 1)?.startMs ?: lineEndMs ?: estimateEndMs(word)
            KaraokeWord(
                startMs = word.startMs,
                endMs = maxOf(endMs, word.startMs),
                text = word.text,
            )
        }

    private fun estimateEndMs(word: RawWord): Long =
        word.startMs + (word.text.length * ESTIMATED_MS_PER_CHARACTER).coerceIn(250L, 5_000L)

    private fun adjust(timeMs: Long, offsetMs: Long): Long = (timeMs - offsetMs).coerceAtLeast(0L)

    private fun MatchResult.toTimeMs(): Long? {
        val minutes = groupValues[1].toLongOrNull() ?: return null
        val seconds = groupValues[2].toLongOrNull() ?: return null
        if (seconds > 59) return null
        val fraction = groupValues[3]
        val millis = if (fraction.isEmpty()) 0L else fraction.padEnd(3, '0').toLong()
        return minutes * 60_000L + seconds * 1_000L + millis
    }

    private data class ParsedContent(
        val text: String,
        val words: List<RawWord>,
        val explicitEndMs: Long?,
    )

    private data class RawWord(val startMs: Long, val text: String)

    private data class RawLine(
        val startMs: Long,
        val text: String,
        val words: List<RawWord>,
        val explicitEndMs: Long?,
    )

    private companion object {
        const val ESTIMATED_MS_PER_CHARACTER = 100L

        val METADATA_TAG = Regex("""^\[([A-Za-z][A-Za-z0-9_]*)\s*:\s*(.*)]$""")
        val LINE_TIMESTAMP = Regex("""\[(\d{1,4}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
        val WORD_TIMESTAMP = Regex("""<(\d{1,4}):(\d{1,2})(?:[.:](\d{1,3}))?>""")
    }
}
