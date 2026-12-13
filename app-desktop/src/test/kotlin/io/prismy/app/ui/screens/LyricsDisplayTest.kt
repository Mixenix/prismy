package io.prismy.app.ui.screens

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import io.prismy.core.lyrics.KaraokeWord
import io.prismy.core.lyrics.Lyrics
import io.prismy.core.lyrics.LyricsLine
import io.prismy.core.lyrics.LyricsSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LyricsDisplayTest {
    private fun lyrics(synced: Boolean, plain: String? = null, words: Boolean = false): Lyrics = Lyrics(
        lines = listOf(
            LyricsLine(
                startMs = 0,
                endMs = 1000,
                text = "line",
                words = if (words) listOf(KaraokeWord(0, 500, "line")) else emptyList(),
            ),
        ),
        plainText = plain,
        synced = synced,
        source = LyricsSource.LRCLIB,
    )

    @Test
    fun `plain lyrics keep readable explicit line height for unspecified styles`() {
        val height = plainLyricsLineHeight(TextStyle.Default)
        assertTrue(height.isSpecified)
        assertEquals(28.sp, height)
    }

    @Test
    fun `specified style line height is scaled`() {
        val height = plainLyricsLineHeight(TextStyle(lineHeight = 20.sp))
        assertTrue(height.isSpecified)
    }

    @Test
    fun `plain synced karaoke and empty modes have text`() {
        assertEquals("plain body", plainLyricsText(lyrics(synced = false, plain = "plain body")))
        assertEquals("line", plainLyricsText(lyrics(synced = true)))
        assertEquals("line", plainLyricsText(lyrics(synced = true, words = true)))
        assertEquals("Текст для этого трека не найден", plainLyricsText(null))
        assertEquals(
            "Текст для этого трека не найден",
            plainLyricsText(Lyrics(emptyList(), synced = false, source = LyricsSource.LRCLIB)),
        )
    }
}
