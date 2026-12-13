package io.prismy.core.storage

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DefaultCacheDirectoryProviderTest {

    @TempDir
    lateinit var tempDir: Path

    private lateinit var database: Database
    private val fixedClock: Clock = Clock.fixed(TEST_INSTANT, ZoneOffset.UTC)

    @BeforeEach
    fun setUp() {
        database = openTestDatabase(tempDir)
    }

    @AfterEach
    fun tearDown() {
        database.close()
    }

    private fun provider(defaultRoot: Path): DefaultCacheDirectoryProvider =
        DefaultCacheDirectoryProvider(
            defaultRoot = defaultRoot,
            rootStateFile = tempDir.resolve("state/cache-root"),
            database = database,
            clock = fixedClock,
        )

    private fun cacheManager(root: Path): DefaultCacheManager =
        DefaultCacheManager(database, { root }, { Long.MAX_VALUE }, fixedClock)

    private fun normalized(path: Path): Path = path.toAbsolutePath().normalize()

    @Test
    fun `inspect reports a writable location with free space`() = runTest {
        val candidate = tempDir.resolve("fresh-cache")

        val info = provider(tempDir.resolve("default")).inspect(candidate)

        assertTrue(info.writable)
        assertEquals(normalized(candidate), info.root)
        assertTrue(assertNotNull(info.freeBytes) > 0)
        assertTrue(Files.isDirectory(candidate))
    }

    @Test
    fun `inspect reports unavailable locations without throwing`() = runTest {
        val blocked = tempDir.resolve("blocked")
        Files.write(blocked, byteArrayOf(1))
        val provider = provider(tempDir.resolve("default"))

        val blockedInfo = provider.inspect(blocked)
        val nestedInfo = provider.inspect(blocked.resolve("child"))

        assertFalse(blockedInfo.writable)
        assertNull(blockedInfo.freeBytes)
        assertFalse(nestedInfo.writable)
        assertNull(nestedInfo.freeBytes)
    }

    @Test
    fun `move existing copies files switches the root and keeps relative database paths`() = runTest {
        val oldRoot = tempDir.resolve("old-cache")
        val newRoot = tempDir.resolve("new-cache")
        writeTestFile(oldRoot, "audio/vid1.webm", bytes = 16)
        writeTestFile(oldRoot, "covers/vid1.jpg", bytes = 4)
        writeTestFile(oldRoot, "lyrics/vid1.lrc", bytes = 3)
        writeTestFile(oldRoot, "tmp/partial.part", bytes = 2)
        writeTestFile(oldRoot, "audio/vid2.webm", bytes = 50)
        val cache = cacheManager(oldRoot)
        cache.registerAutoCache(testCacheEntry("vid1", sizeBytes = 23))
        cache.pinOffline(testCacheEntry("vid2", sizeBytes = 50, pinned = true))
        val provider = provider(oldRoot)
        val progress = mutableListOf<CacheMigrationProgress>()

        val result = provider.migrateTo(newRoot, CacheMigrationAction.MOVE_EXISTING) {
            progress.add(it)
        }

        assertEquals(normalized(newRoot), assertIs<CacheMigrationResult.Success>(result).root)
        assertEquals(normalized(newRoot), provider.currentRoot.value)
        assertTrue(Files.isRegularFile(newRoot.resolve("audio/vid1.webm")))
        assertTrue(Files.isRegularFile(newRoot.resolve("covers/vid1.jpg")))
        assertTrue(Files.isRegularFile(newRoot.resolve("lyrics/vid1.lrc")))
        assertTrue(Files.isRegularFile(newRoot.resolve("tmp/partial.part")))
        assertTrue(Files.isRegularFile(newRoot.resolve("audio/vid2.webm")))
        assertFalse(Files.exists(oldRoot.resolve("audio/vid1.webm")))
        assertFalse(Files.exists(oldRoot.resolve("audio/vid2.webm")))
        assertTrue(Files.isDirectory(newRoot.resolve("tmp")))

        val vid1 = assertNotNull(database.cacheRow("vid1"))
        assertEquals("audio/vid1.webm", vid1.audioRelativePath)
        assertFalse(vid1.pinned)
        assertEquals(23, vid1.sizeBytes)
        assertTrue(assertNotNull(database.cacheRow("vid2")).pinned)

        val migrated = cacheManager(newRoot)
        assertEquals(23, assertNotNull(migrated.find("vid1")).sizeBytes)
        assertEquals(50, assertNotNull(migrated.find("vid2")).sizeBytes)

        assertTrue(progress.isNotEmpty())
        assertEquals(0, progress.first().copiedFiles)
        assertEquals(5, progress.last().totalFiles)
        assertEquals(5, progress.last().copiedFiles)
        assertEquals(75, progress.last().totalBytes)
        assertEquals(75, progress.last().copiedBytes)
        assertTrue(progress.zipWithNext().all { (first, second) -> second.copiedFiles >= first.copiedFiles })
    }

    @Test
    fun `persisted root survives provider recreation`() = runTest {
        val oldRoot = tempDir.resolve("old-cache")
        val newRoot = tempDir.resolve("new-cache")
        writeTestFile(oldRoot, "audio/vid.webm", bytes = 4)
        val provider = provider(oldRoot)

        provider.migrateTo(newRoot, CacheMigrationAction.MOVE_EXISTING)

        val reopened = provider(tempDir.resolve("unrelated-default"))
        assertEquals(normalized(newRoot), reopened.currentRoot.value)
    }

    @Test
    fun `moving to the same root is a no-op success`() = runTest {
        val root = tempDir.resolve("cache")
        val audio = writeTestFile(root, "audio/vid.webm", bytes = 4)
        val provider = provider(root)

        val result = provider.migrateTo(root, CacheMigrationAction.MOVE_EXISTING)

        assertIs<CacheMigrationResult.Success>(result)
        assertEquals(normalized(root), provider.currentRoot.value)
        assertTrue(Files.exists(audio))
    }

    @Test
    fun `moving with a missing old root succeeds`() = runTest {
        val missingRoot = tempDir.resolve("missing-cache")
        val newRoot = tempDir.resolve("new-cache")
        val provider = provider(missingRoot)

        val result = provider.migrateTo(newRoot, CacheMigrationAction.MOVE_EXISTING)

        assertIs<CacheMigrationResult.Success>(result)
        assertTrue(Files.isDirectory(newRoot.resolve("audio")))
        assertEquals(normalized(newRoot), provider.currentRoot.value)
    }

    @Test
    fun `copy failure keeps the old root and database intact`() = runTest {
        val oldRoot = tempDir.resolve("old-cache")
        val newRoot = tempDir.resolve("new-cache")
        val firstAudio = writeTestFile(oldRoot, "audio/a.webm", bytes = 8)
        val secondAudio = writeTestFile(oldRoot, "audio/b.webm", bytes = 8)
        val cache = cacheManager(oldRoot)
        cache.registerAutoCache(testCacheEntry("b", sizeBytes = 8))
        val provider = provider(oldRoot)

        val result = provider.migrateTo(newRoot, CacheMigrationAction.MOVE_EXISTING) { progress ->
            if (progress.copiedFiles == 1) Files.deleteIfExists(secondAudio)
        }

        assertIs<CacheMigrationResult.Failure>(result)
        assertEquals(normalized(oldRoot), provider.currentRoot.value)
        assertTrue(Files.exists(firstAudio))
        assertFalse(Files.exists(newRoot.resolve("audio/a.webm")))
        assertEquals("audio/b.webm", assertNotNull(database.cacheRow("b")).audioRelativePath)
    }

    @Test
    fun `unavailable old root fails the move and keeps the database`() = runTest {
        val oldRoot = tempDir.resolve("old-cache")
        val newRoot = tempDir.resolve("new-cache")
        Files.write(oldRoot, byteArrayOf(1))
        cacheManager(tempDir.resolve("unused-cache"))
            .registerAutoCache(testCacheEntry("vid", sizeBytes = 8))
        val provider = provider(oldRoot)

        val result = provider.migrateTo(newRoot, CacheMigrationAction.MOVE_EXISTING)

        assertIs<CacheMigrationResult.Failure>(result)
        assertEquals(normalized(oldRoot), provider.currentRoot.value)
        assertEquals("audio/vid.webm", assertNotNull(database.cacheRow("vid")).audioRelativePath)
        assertFalse(Files.exists(newRoot.resolve("audio/vid.webm")))
    }

    @Test
    fun `index existing registers cache entries from the new directory`() = runTest {
        val defaultRoot = tempDir.resolve("default-cache")
        writeTestFile(defaultRoot, "audio/offline.webm", bytes = 4)
        cacheManager(defaultRoot).pinOffline(
            testCacheEntry("offline", sizeBytes = 4, pinned = true),
        )
        val imported = tempDir.resolve("imported-cache")
        writeTestFile(imported, "audio/vid-b.webm", bytes = 10)
        writeTestFile(imported, "covers/vid-b.jpg", bytes = 5)
        writeTestFile(imported, "lyrics/vid-b.lrc", bytes = 5)
        writeTestFile(imported, "audio/vid-a.webm", bytes = 7)
        val provider = provider(defaultRoot)

        val result = provider.migrateTo(imported, CacheMigrationAction.INDEX_EXISTING)

        assertEquals(normalized(imported), assertIs<CacheMigrationResult.Success>(result).root)
        assertEquals(normalized(imported), provider.currentRoot.value)
        val vidB = assertNotNull(database.cacheRow("vid-b"))
        assertEquals("audio/vid-b.webm", vidB.audioRelativePath)
        assertEquals("covers/vid-b.jpg", vidB.coverRelativePath)
        assertEquals("lyrics/vid-b.lrc", vidB.lyricsRelativePath)
        assertEquals(20, vidB.sizeBytes)
        assertEquals(TEST_INSTANT, vidB.lastAccessedAt)
        assertEquals("vid-b", vidB.title)
        assertFalse(vidB.pinned)
        val vidA = assertNotNull(database.cacheRow("vid-a"))
        assertEquals(7, vidA.sizeBytes)
        assertNull(vidA.coverRelativePath)
        assertNull(vidA.lyricsRelativePath)
        val offline = assertNotNull(database.cacheRow("offline"))
        assertTrue(offline.pinned)
        assertEquals(4, offline.sizeBytes)
    }

    @Test
    fun `index existing preserves metadata of known entries`() = runTest {
        val defaultRoot = tempDir.resolve("default-cache")
        writeTestFile(defaultRoot, "audio/keep.webm", bytes = 4)
        cacheManager(defaultRoot).pinOffline(testCacheEntry("keep", sizeBytes = 4, pinned = true))
        val imported = tempDir.resolve("imported-cache")
        writeTestFile(imported, "audio/keep.webm", bytes = 9)
        val provider = provider(defaultRoot)

        val result = provider.migrateTo(imported, CacheMigrationAction.INDEX_EXISTING)

        assertIs<CacheMigrationResult.Success>(result)
        val kept = assertNotNull(database.cacheRow("keep"))
        assertEquals("Title keep", kept.title)
        assertEquals(9, kept.sizeBytes)
        assertTrue(kept.pinned)
    }

    @Test
    fun `start empty clears unpinned rows and leaves old files untouched`() = runTest {
        val oldRoot = tempDir.resolve("old-cache")
        val newRoot = tempDir.resolve("empty-cache")
        writeTestFile(oldRoot, "audio/auto.webm", bytes = 6)
        writeTestFile(oldRoot, "audio/offline.webm", bytes = 30)
        val cache = cacheManager(oldRoot)
        cache.registerAutoCache(testCacheEntry("auto", sizeBytes = 6))
        cache.pinOffline(testCacheEntry("offline", sizeBytes = 30, pinned = true))
        val library = SqliteMusicLibraryRepository(database)
        library.setFavorite(io.prismy.core.music.Track("fav", "Favorite", listOf("Artist")), true)
        library.recordPlay(io.prismy.core.music.Track("hist", "History", listOf("Artist")))
        val provider = provider(oldRoot)

        val result = provider.migrateTo(newRoot, CacheMigrationAction.START_EMPTY)

        assertEquals(normalized(newRoot), assertIs<CacheMigrationResult.Success>(result).root)
        assertEquals(normalized(newRoot), provider.currentRoot.value)
        assertNull(database.cacheRow("auto"))
        assertNull(database.cacheRow("offline"))
        assertEquals(1, library.favorites().size)
        assertEquals(1, library.history().size)
        assertTrue(Files.exists(oldRoot.resolve("audio/auto.webm")))
        assertTrue(Files.exists(oldRoot.resolve("audio/offline.webm")))
        assertTrue(Files.isDirectory(newRoot.resolve("audio")))
        assertTrue(Files.isDirectory(newRoot.resolve("covers")))
        assertTrue(Files.isDirectory(newRoot.resolve("lyrics")))
        assertTrue(Files.isDirectory(newRoot.resolve("tmp")))
    }

    @Test
    fun `failed move keeps the old root and database`() = runTest {
        val oldRoot = tempDir.resolve("old-cache")
        val blockedTarget = tempDir.resolve("blocked-target")
        Files.write(blockedTarget, byteArrayOf(1))
        writeTestFile(oldRoot, "audio/auto.webm", bytes = 6)
        cacheManager(oldRoot).registerAutoCache(testCacheEntry("auto", sizeBytes = 6))
        val provider = provider(oldRoot)

        val result = provider.migrateTo(blockedTarget, CacheMigrationAction.MOVE_EXISTING)

        assertIs<CacheMigrationResult.Failure>(result)
        assertEquals(normalized(oldRoot), provider.currentRoot.value)
        assertNotNull(database.cacheRow("auto"))
        assertTrue(Files.exists(oldRoot.resolve("audio/auto.webm")))
    }

    @Test
    fun `failed start empty keeps the old root and database`() = runTest {
        val oldRoot = tempDir.resolve("old-cache")
        val blockedTarget = tempDir.resolve("blocked-target")
        Files.write(blockedTarget, byteArrayOf(1))
        writeTestFile(oldRoot, "audio/auto.webm", bytes = 6)
        cacheManager(oldRoot).registerAutoCache(testCacheEntry("auto", sizeBytes = 6))
        val provider = provider(oldRoot)

        val result = provider.migrateTo(blockedTarget, CacheMigrationAction.START_EMPTY)

        assertIs<CacheMigrationResult.Failure>(result)
        assertEquals(normalized(oldRoot), provider.currentRoot.value)
        assertNotNull(database.cacheRow("auto"))
    }
}
