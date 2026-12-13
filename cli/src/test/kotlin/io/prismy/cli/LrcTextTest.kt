package io.prismy.cli

import io.prismy.core.lyrics.KaraokeWord
import io.prismy.core.lyrics.Lyrics
import io.prismy.core.lyrics.LyricsLine
import io.prismy.core.lyrics.LyricsSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LrcTextTest {
    @Test
    fun `plain lyrics are written as lrc lines`() {
        val text = renderLrc(
            Lyrics(
                lines = listOf(LyricsLine(1000, text = "Hello"), LyricsLine(2500, text = "world")),
                synced = true,
                source = LyricsSource.LRCLIB,
            ),
        )

        assertEquals("[00:01.00]Hello\n[00:02.50]world\n", text)
    }

    @Test
    fun `enhanced words and offset are preserved`() {
        val text = renderLrc(
            Lyrics(
                lines = listOf(
                    LyricsLine(
                        startMs = 61_230,
                        text = "Hello world",
                        words = listOf(
                            KaraokeWord(61_230, 61_500, "Hello"),
                            KaraokeWord(61_500, 62_000, "world"),
                        ),
                    ),
                ),
                synced = true,
                source = LyricsSource.LRCLIB,
                offsetMs = 120,
            ),
        )

        assertTrue(text.startsWith("[offset:120]\n"))
        assertTrue(text.contains("[01:01.23]<01:01.23>Hello <01:01.50>world"))
    }

    @Test
    fun `unsynced lyrics fall back to plain text`() {
        val text = renderLrc(
            Lyrics(
                lines = emptyList(),
                synced = false,
                source = LyricsSource.LRCLIB,
                plainText = "line one\nline two",
            ),
        )

        assertEquals("line one\nline two\n", text)
    }
}
