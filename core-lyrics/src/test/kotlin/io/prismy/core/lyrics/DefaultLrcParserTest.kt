package io.prismy.core.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DefaultLrcParserTest {
    private val parser = DefaultLrcParser()

    @Test
    fun `parses plain timed lines and derives ends`() {
        val lyrics = parser.parse("[00:01.00]First line\n[00:10.50]Second line")

        assertTrue(lyrics.synced)
        assertFalse(lyrics.hasKaraoke)
        assertEquals(2, lyrics.lines.size)
        assertEquals(1_000L, lyrics.lines[0].startMs)
        assertEquals(10_500L, lyrics.lines[0].endMs)
        assertEquals("First line", lyrics.lines[0].text)
        assertTrue(lyrics.lines[0].words.isEmpty())
        assertEquals(10_500L, lyrics.lines[1].startMs)
        assertNull(lyrics.lines[1].endMs)
    }

    @Test
    fun `supports centisecond millisecond and bare fractions`() {
        val lyrics = parser.parse("[00:01.5]A\n[00:02.05]B\n[00:03.123]C\n[00:04]D")

        assertEquals(listOf(1_500L, 2_050L, 3_123L, 4_000L), lyrics.lines.map { it.startMs })
        assertEquals(listOf("A", "B", "C", "D"), lyrics.lines.map { it.text })
    }

    @Test
    fun `splits multiple timestamps on one line`() {
        val lyrics = parser.parse("[00:01.00][00:05.00]Chorus\n[00:09.00]Verse")

        assertEquals(3, lyrics.lines.size)
        assertEquals(listOf(1_000L, 5_000L, 9_000L), lyrics.lines.map { it.startMs })
        assertEquals(listOf("Chorus", "Chorus", "Verse"), lyrics.lines.map { it.text })
    }

    @Test
    fun `handles crlf line endings`() {
        val lyrics = parser.parse("[00:01.00]One\r\n[00:02.00]Two\r\n")

        assertEquals(2, lyrics.lines.size)
        assertEquals("One", lyrics.lines[0].text)
        assertEquals("Two", lyrics.lines[1].text)
    }

    @Test
    fun `applies positive offset to start times`() {
        val lyrics = parser.parse("[offset:+500]\n[00:01.00]A\n[00:02.00]B")

        assertEquals(500L, lyrics.offsetMs)
        assertEquals(listOf(500L, 1_500L), lyrics.lines.map { it.startMs })
        assertEquals(1_500L, lyrics.lines[0].endMs)
    }

    @Test
    fun `applies negative offset to start times`() {
        val lyrics = parser.parse("[offset:-250]\n[00:01.00]A")

        assertEquals(-250L, lyrics.offsetMs)
        assertEquals(1_250L, lyrics.lines.single().startMs)
    }

    @Test
    fun `ignores metadata tags`() {
        val lyrics = parser.parse(
            """
            [ar:Some Artist]
            [ti:Some Title]
            [al:Some Album]
            [00:01.00]Line
            """.trimIndent(),
        )

        assertEquals(1, lyrics.lines.size)
        assertEquals("Line", lyrics.lines.single().text)
        assertEquals(0L, lyrics.offsetMs)
    }

    @Test
    fun `ignores malformed lines without throwing`() {
        val lyrics = parser.parse(
            """
            garbage line
            [00:01.00]Valid
            [99:99.99]Broken seconds
            [xx:yy.zz]Broken timestamp
            [00:03.00]
            [00:04.00]Also valid
            """.trimIndent(),
        )

        assertEquals(listOf("Valid", "Also valid"), lyrics.lines.map { it.text })
        assertEquals(listOf(1_000L, 4_000L), lyrics.lines.map { it.startMs })
        assertEquals(4_000L, lyrics.lines[0].endMs)
    }

    @Test
    fun `sorts lines by start time`() {
        val lyrics = parser.parse("[00:10.00]Later\n[00:01.00]Earlier\n[00:05.00]Middle")

        assertEquals(listOf("Earlier", "Middle", "Later"), lyrics.lines.map { it.text })
        assertEquals(listOf(1_000L, 5_000L, 10_000L), lyrics.lines.map { it.startMs })
    }

    @Test
    fun `parses enhanced words into karaoke segments`() {
        val lyrics = parser.parse(
            "[00:10.00]<00:10.00>Hel<00:10.50>lo <00:11.00>world\n[00:20.00]next",
        )

        assertTrue(lyrics.hasKaraoke)
        val line = lyrics.lines[0]
        assertTrue(line.isEnhanced)
        assertEquals("Hello world", line.text)
        assertEquals(10_000L, line.startMs)
        assertEquals(20_000L, line.endMs)
        assertEquals(listOf("Hel", "lo", "world"), line.words.map { it.text })
        assertEquals(listOf(10_000L, 10_500L, 11_000L), line.words.map { it.startMs })
        assertEquals(listOf(10_500L, 11_000L, 20_000L), line.words.map { it.endMs })
        assertFalse(lyrics.lines[1].isEnhanced)
    }

    @Test
    fun `uses trailing word marker as last line end`() {
        val lyrics = parser.parse("[00:10.00]<00:10.00>Hi<00:12.00>")

        val line = lyrics.lines.single()
        assertEquals(12_000L, line.endMs)
        assertEquals(12_000L, line.words.single().endMs)
        assertEquals("Hi", line.text)
    }

    @Test
    fun `keeps last line end unknown without trailing marker`() {
        val lyrics = parser.parse("[00:10.00]<00:10.00>Hi")

        val line = lyrics.lines.single()
        assertNull(line.endMs)
        assertTrue(line.words.single().endMs > line.words.single().startMs)
    }

    @Test
    fun `applies offset to word timestamps`() {
        val lyrics = parser.parse("[offset:500]\n[00:10.00]<00:10.50>Hi<00:11.00>")

        val line = lyrics.lines.single()
        assertEquals(9_500L, line.startMs)
        assertEquals(10_000L, line.words.single().startMs)
        assertEquals(10_500L, line.words.single().endMs)
    }

    @Test
    fun `ignores blank lines and empty documents`() {
        val blank = parser.parse("\n\n   \n")
        assertFalse(blank.synced)
        assertTrue(blank.lines.isEmpty())

        val garbage = parser.parse("no timestamps here")
        assertFalse(garbage.synced)
        assertTrue(garbage.lines.isEmpty())
    }
}
