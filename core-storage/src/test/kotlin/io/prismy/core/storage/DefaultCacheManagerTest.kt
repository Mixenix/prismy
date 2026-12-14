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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DefaultCacheManagerTest {

    @TempDir
    lateinit var tempDir: Path

    private lateinit var database: Database
    private lateinit var cacheRoot: Path

    private val fixedClock: Clock = Clock.fixed(TEST_INSTANT, ZoneOffset.UTC)

    @BeforeEach
    fun setUp() {
        cacheRoot = tempDir.resolve("cache")
        database = openTestDatabase(tempDir)
    }

    @AfterEach
    fun tearDown() {
        database.close()
    }

    private fun manager(autoCacheLimitBytes: Long = Long.MAX_VALUE): DefaultCacheManager =
        DefaultCacheManager(database, { cacheRoot }, { autoCacheLimitBytes }, fixedClock)

    @Test
    fun `creates the cache directory layout`() {
        manager()

        for (directory in listOf("audio", "covers", "lyrics", "tmp")) {
            assertTrue(Files.isDirectory(cacheRoot.resolve(directory)), "expected $directory directory")
        }
    }

    @Test
    fun `registers and finds a cached entry`() = runTest {
        val cache = manager()
        writeTestFile(cacheRoot, "audio/track.webm")

        cache.registerAutoCache(testCacheEntry("track", sizeBytes = 16))

        val found = cache.find("track")
        assertNotNull(found)
        assertEquals("audio/track.webm", found.audioRelativePath)
        assertEquals(16, found.sizeBytes)
        assertFalse(found.pinnedOffline)
    }

    @Test
    fun `find returns null for missing audio while keeping the row`() = runTest {
        val cache = manager()
        val audio = writeTestFile(cacheRoot, "audio/gone.webm", bytes = 16)
        cache.registerAutoCache(testCacheEntry("gone", sizeBytes = 16))
        assertNotNull(cache.find("gone"))

        Files.delete(audio)

        assertNull(cache.find("gone"))
        val stats = cache.stats()
        assertEquals(1, stats.entryCount)
        assertEquals(16, stats.autoCacheBytes)
    }

    @Test
    fun `rejects entries whose paths leave the cache root`() = runTest {
        val cache = manager()

        assertFailsWith<IllegalArgumentException> {
            cache.registerAutoCache(
                testCacheEntry("absolute", sizeBytes = 1, audioRelativePath = "/etc/passwd"),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            cache.registerAutoCache(
                testCacheEntry("escape", sizeBytes = 1, audioRelativePath = "../escape.webm"),
            )
        }
    }

    @Test
    fun `find ignores rows with unsafe paths`() = runTest {
        database.withConnection { connection ->
            connection.prepareStatement(
                """
                INSERT INTO cache_entries(
                    video_id, audio_rel_path, size_bytes, last_accessed_at,
                    pinned_offline, title, artist
                ) VALUES ('evil', '../escape.webm', 1, 0, 0, 'Evil', 'Artist')
                """.trimIndent(),
            ).use { it.executeUpdate() }
        }

        assertNull(manager().find("evil"))
    }

    @Test
    fun `auto cache and pinned lists are separate`() = runTest {
        val cache = manager()
        writeTestFile(cacheRoot, "audio/auto.webm")
        writeTestFile(cacheRoot, "audio/pinned.webm")
        cache.registerAutoCache(testCacheEntry("auto", sizeBytes = 20))
        cache.pinOffline(testCacheEntry("pinned", sizeBytes = 30, pinned = true))

        assertEquals(listOf("auto"), cache.autoCache().map { it.videoId })
        assertEquals(listOf("pinned"), cache.pinned().map { it.videoId })
        assertEquals(20, cache.stats().autoCacheBytes)
        assertEquals(30, cache.stats().pinnedBytes)
    }

    @Test
    fun `pins and unpins entries`() = runTest {
        val cache = manager()
        writeTestFile(cacheRoot, "audio/track.webm")
        cache.registerAutoCache(testCacheEntry("track", sizeBytes = 50))

        cache.pinOffline(testCacheEntry("track", sizeBytes = 50, pinned = true))

        assertTrue(assertNotNull(cache.find("track")).pinnedOffline)
        assertEquals(50, cache.stats().pinnedBytes)
        assertEquals(0, cache.stats().autoCacheBytes)

        cache.unpin("track")

        assertFalse(assertNotNull(cache.find("track")).pinnedOffline)
        assertEquals(50, cache.stats().autoCacheBytes)
    }

    @Test
    fun `registering an auto entry does not unpin a pinned track`() = runTest {
        val cache = manager()
        writeTestFile(cacheRoot, "audio/track.webm")
        cache.pinOffline(testCacheEntry("track", sizeBytes = 50, pinned = true))

        cache.registerAutoCache(testCacheEntry("track", sizeBytes = 60))

        assertTrue(assertNotNull(cache.find("track")).pinnedOffline)
        assertEquals(60, cache.stats().pinnedBytes)
    }

    @Test
    fun `touch updates the access timestamp`() = runTest {
        val cache = manager()
        val audio = writeTestFile(cacheRoot, "audio/track.webm")
        cache.registerAutoCache(
            testCacheEntry("track", sizeBytes = 10, accessedAt = TEST_INSTANT.minusSeconds(3600)),
        )

        cache.touch("track")

        assertEquals(TEST_INSTANT, assertNotNull(cache.find("track")).lastAccessedAt)
        assertTrue(Files.exists(audio))
    }

    @Test
    fun `stats split auto and pinned bytes and report disk space`() = runTest {
        val cache = manager()
        writeTestFile(cacheRoot, "audio/auto.webm")
        writeTestFile(cacheRoot, "audio/pinned.webm")
        cache.registerAutoCache(testCacheEntry("auto", sizeBytes = 120))
        cache.pinOffline(testCacheEntry("pinned", sizeBytes = 880, pinned = true))

        val stats = cache.stats()

        assertEquals(120, stats.autoCacheBytes)
        assertEquals(880, stats.pinnedBytes)
        assertEquals(1000, stats.totalBytes)
        assertEquals(2, stats.entryCount)
        assertTrue(assertNotNull(stats.freeDiskBytes) > 0)
        assertTrue(assertNotNull(stats.totalDiskBytes) > 0)
    }

    @Test
    fun `enforces the limit by evicting least recently used unpinned entries`() = runTest {
        val cache = manager(autoCacheLimitBytes = 200)
        writeTestFile(cacheRoot, "audio/keep.webm")
        writeTestFile(cacheRoot, "audio/old.webm")
        writeTestFile(cacheRoot, "audio/middle.webm")
        writeTestFile(cacheRoot, "audio/fresh.webm")
        cache.pinOffline(
            testCacheEntry(
                "keep",
                sizeBytes = 100,
                accessedAt = TEST_INSTANT.minusSeconds(1000),
                pinned = true,
            ),
        )
        cache.registerAutoCache(
            testCacheEntry("old", sizeBytes = 150, accessedAt = TEST_INSTANT.minusSeconds(90)),
        )
        cache.registerAutoCache(
            testCacheEntry("middle", sizeBytes = 150, accessedAt = TEST_INSTANT.minusSeconds(60)),
        )
        cache.registerAutoCache(
            testCacheEntry("fresh", sizeBytes = 150, accessedAt = TEST_INSTANT.minusSeconds(1)),
        )

        cache.enforceAutoCacheLimit()

        assertNull(cache.find("old"))
        assertNull(cache.find("middle"))
        assertNotNull(cache.find("fresh"))
        assertNotNull(cache.find("keep"))
        assertFalse(Files.exists(cacheRoot.resolve("audio/old.webm")))
        assertFalse(Files.exists(cacheRoot.resolve("audio/middle.webm")))
        assertTrue(Files.exists(cacheRoot.resolve("audio/fresh.webm")))
        assertTrue(Files.exists(cacheRoot.resolve("audio/keep.webm")))
        assertEquals(100, cache.stats().pinnedBytes)
        assertEquals(150, cache.stats().autoCacheBytes)
    }

    @Test
    fun `eviction removes rows whose files already vanished`() = runTest {
        val cache = manager(autoCacheLimitBytes = 100)
        cache.registerAutoCache(
            testCacheEntry("stale", sizeBytes = 100, accessedAt = TEST_INSTANT.minusSeconds(90)),
        )
        writeTestFile(cacheRoot, "audio/fresh.webm")
        cache.registerAutoCache(
            testCacheEntry("fresh", sizeBytes = 100, accessedAt = TEST_INSTANT.minusSeconds(1)),
        )

        cache.enforceAutoCacheLimit()

        assertNull(cache.find("stale"))
        assertNotNull(cache.find("fresh"))
        assertNull(database.cacheRow("stale"))
        assertEquals(1, cache.stats().entryCount)
    }

    @Test
    fun `never evicts pinned entries`() = runTest {
        val cache = manager(autoCacheLimitBytes = 10)
        writeTestFile(cacheRoot, "audio/offline.webm")
        cache.pinOffline(testCacheEntry("offline", sizeBytes = 1000, pinned = true))

        cache.enforceAutoCacheLimit()

        assertNotNull(cache.find("offline"))
        assertEquals(1000, cache.stats().pinnedBytes)
    }

    @Test
    fun `a non-positive limit means unlimited`() = runTest {
        val cache = manager(autoCacheLimitBytes = 0)
        writeTestFile(cacheRoot, "audio/first.webm")
        writeTestFile(cacheRoot, "audio/second.webm")
        cache.registerAutoCache(testCacheEntry("first", sizeBytes = 500))
        cache.registerAutoCache(testCacheEntry("second", sizeBytes = 500))

        cache.enforceAutoCacheLimit()

        assertNotNull(cache.find("first"))
        assertNotNull(cache.find("second"))
    }

    @Test
    fun `clearAutoCache keeps pinned entries`() = runTest {
        val cache = manager()
        writeTestFile(cacheRoot, "audio/auto.webm")
        writeTestFile(cacheRoot, "audio/pinned.webm")
        cache.registerAutoCache(testCacheEntry("auto", sizeBytes = 10))
        cache.pinOffline(testCacheEntry("pinned", sizeBytes = 20, pinned = true))

        cache.clearAutoCache()

        assertNull(cache.find("auto"))
        assertNull(database.cacheRow("auto"))
        assertFalse(Files.exists(cacheRoot.resolve("audio/auto.webm")))
        assertNotNull(cache.find("pinned"))
        assertTrue(Files.exists(cacheRoot.resolve("audio/pinned.webm")))
    }

    @Test
    fun `clearTemporaryFiles removes only temporary files`() = runTest {
        val cache = manager()
        writeTestFile(cacheRoot, "audio/keep.webm")
        writeTestFile(cacheRoot, "covers/keep.jpg")
        writeTestFile(cacheRoot, "tmp/partial.part")
        writeTestFile(cacheRoot, "tmp/second.part")

        cache.clearTemporaryFiles()

        assertFalse(Files.exists(cacheRoot.resolve("tmp/partial.part")))
        assertFalse(Files.exists(cacheRoot.resolve("tmp/second.part")))
        assertTrue(Files.exists(cacheRoot.resolve("audio/keep.webm")))
        assertTrue(Files.exists(cacheRoot.resolve("covers/keep.jpg")))
        assertTrue(Files.isDirectory(cacheRoot.resolve("tmp")))
    }

    @Test
    fun `stats tolerate an unavailable cache root`() = runTest {
        Files.write(tempDir.resolve("blocked-root"), byteArrayOf(1))
        val cache = DefaultCacheManager(
            database,
            { tempDir.resolve("blocked-root") },
            { Long.MAX_VALUE },
            fixedClock,
        )

        val stats = cache.stats()

        assertEquals(0, stats.entryCount)
        assertNull(stats.freeDiskBytes)
        assertNull(stats.totalDiskBytes)
    }

    @Test
    fun `registering an entry with an unavailable root does not fail`() = runTest {
        Files.write(tempDir.resolve("blocked-root"), byteArrayOf(1))
        val cache = DefaultCacheManager(
            database,
            { tempDir.resolve("blocked-root") },
            { Long.MAX_VALUE },
            fixedClock,
        )

        cache.registerAutoCache(testCacheEntry("track", sizeBytes = 12))

        assertNull(cache.find("track"))
        assertEquals(1, cache.stats().entryCount)
        assertEquals(12, cache.stats().autoCacheBytes)
    }
}
