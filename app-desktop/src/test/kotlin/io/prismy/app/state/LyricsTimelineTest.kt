package io.prismy.app.state

import io.prismy.core.lyrics.KaraokeWord
import io.prismy.core.lyrics.Lyrics
import io.prismy.core.lyrics.LyricsLine
import io.prismy.core.lyrics.LyricsSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LyricsTimelineTest {
    private val lines = listOf(
        LyricsLine(1_000, 2_000, "one", listOf(KaraokeWord(1_000, 2_000, "one"))),
        LyricsLine(2_000, 3_500, "two", listOf(
            KaraokeWord(2_000, 2_500, "tw"),
            KaraokeWord(2_500, 3_500, "o"),
        )),
        LyricsLine(3_500, 5_000, "three"),
    )

    @Test
    fun `finds the active line and karaoke word`() {
        assertEquals(0, LyricsTimeline.activeLineIndex(lines, 1_200))
        assertEquals(1, LyricsTimeline.activeLineIndex(lines, 2_600))
        assertEquals(2, LyricsTimeline.activeLineIndex(lines, 4_100))
        val active = LyricsTimeline.active(Lyrics(lines, true, LyricsSource.LRCLIB), 2_700)
        assertEquals(1, active.lineIndex)
        assertEquals(1, active.wordIndex)
    }

    @Test
    fun `before the first line nothing is active`() {
        assertEquals(-1, LyricsTimeline.activeLineIndex(lines, 200))
        assertNull(LyricsTimeline.activeWordIndex(lines[0], 200))
    }

    @Test
    fun `offset shifts the timeline`() {
        val lyrics = Lyrics(lines, true, LyricsSource.LRCLIB, offsetMs = 500)
        assertEquals(1, LyricsTimeline.active(lyrics, 1_700).lineIndex)
    }

    @Test
    fun `line progress is bounded`() {
        assertEquals(0.25f, LyricsTimeline.progressInLine(lines[0], 1_250))
        assertEquals(0f, LyricsTimeline.progressInLine(lines[0], 0))
        assertEquals(1f, LyricsTimeline.progressInLine(lines[0], 9_000))
    }
}
