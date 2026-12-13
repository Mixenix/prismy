package io.prismy.core.lyrics

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LyricsTest {
    @Test
    fun `karaoke detection requires timed words`() {
        val plain = Lyrics(
            lines = listOf(LyricsLine(startMs = 0, text = "hello")),
            synced = true,
            source = LyricsSource.LRCLIB,
        )
        val enhanced = plain.copy(
            lines = listOf(
                LyricsLine(
                    startMs = 0,
                    text = "hello",
                    words = listOf(KaraokeWord(0, 500, "hel"), KaraokeWord(500, 900, "lo")),
                ),
            ),
        )

        assertFalse(plain.hasKaraoke)
        assertTrue(enhanced.hasKaraoke)
        assertTrue(enhanced.lines.single().isEnhanced)
    }
}
