package io.prismy.core.lyrics

import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalLrcProviderTest {
    private lateinit var directory: Path
    private val query = LyricsQuery(videoId = "video-id", title = "Title", artist = "Artist")

    @BeforeTest
    fun setUp() {
        directory = Files.createTempDirectory("prismy-lyrics-test")
    }

    @AfterTest
    fun tearDown() {
        directory.toFile().deleteRecursively()
    }

    @Test
    fun `returns null when directory is unknown`() = runTest {
        assertNull(LocalLrcProvider(null).fetch(query))
    }

    @Test
    fun `returns null when directory does not exist`() = runTest {
        val provider = LocalLrcProvider(directory.resolve("absent"))

        assertNull(provider.fetch(query))
    }

    @Test
    fun `returns null when lyrics file is missing`() = runTest {
        val provider = LocalLrcProvider(directory)

        assertNull(provider.fetch(query))
    }

    @Test
    fun `parses lyrics file by video id`() = runTest {
        directory.resolve("${query.videoId}.lrc").writeText(
            "[00:01.00]First\n[00:04.00]Second",
        )

        val lyrics = assertNotNull(LocalLrcProvider(directory).fetch(query))

        assertEquals(LyricsSource.LOCAL_FILE, lyrics.source)
        assertTrue(lyrics.synced)
        assertEquals(listOf("First", "Second"), lyrics.lines.map { it.text })
        assertEquals(listOf(1_000L, 4_000L), lyrics.lines.map { it.startMs })
    }

    @Test
    fun `parses karaoke lyrics file`() = runTest {
        directory.resolve("${query.videoId}.lrc").writeText("[00:10.00]<00:10.00>Hel<00:10.50>lo<00:11.00>")

        val lyrics = assertNotNull(LocalLrcProvider(directory).fetch(query))

        assertTrue(lyrics.hasKaraoke)
        assertEquals("Hello", lyrics.lines.single().text)
        assertEquals(listOf("Hel", "lo"), lyrics.lines.single().words.map { it.text })
    }

    @Test
    fun `returns null for unparsable file content`() = runTest {
        directory.resolve("${query.videoId}.lrc").writeText("no timestamps at all")

        assertNull(LocalLrcProvider(directory).fetch(query))
    }

    @Test
    fun `returns null for empty file`() = runTest {
        directory.resolve("${query.videoId}.lrc").writeText("")

        assertNull(LocalLrcProvider(directory).fetch(query))
    }

    @Test
    fun `rejects video ids that could escape the lyrics directory`() = runTest {
        val provider = LocalLrcProvider(directory)
        val unsafe = query.copy(videoId = "../outside")

        assertNull(provider.fetch(unsafe))
        assertFalse(Files.exists(directory.resolve("../outside.lrc")))
    }
}
