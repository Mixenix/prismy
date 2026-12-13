package io.prismy.cli

import io.prismy.core.music.Track
import io.prismy.core.storage.DefaultCacheManager
import io.prismy.core.storage.SqliteDatabase
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CacheManagerStreamCacheAdapterTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `completed download is moved into cache and registered as auto cache`() = runTest {
        val root = directory.resolve("cache")
        val database = SqliteDatabase.open(directory.resolve("db.sqlite")).also { it.migrate() }
        try {
            val manager = DefaultCacheManager(database, { root })
            val track = Track(videoId = "vid1", title = "Hello", artists = listOf("Adele"))
            val adapter = CacheManagerStreamCacheAdapter(manager, { root }, { track })
            val part = root.resolve("tmp").resolve("vid1.webm.part")
            Files.createDirectories(part.parent)
            Files.write(part, byteArrayOf(1, 2, 3, 4))

            adapter.onCompleted("vid1", "webm", 4, part)

            assertTrue(Files.exists(root.resolve("audio/vid1.webm")))
            val entry = assertNotNull(manager.find("vid1"))
            assertEquals("Hello", entry.title)
            assertEquals("audio/vid1.webm", entry.audioRelativePath)
            assertEquals(root.resolve("audio/vid1.webm"), adapter.cachedFile("vid1"))
        } finally {
            database.close()
        }
    }

    @Test
    fun `cached file is null when the entry has no audio file`() = runTest {
        val root = directory.resolve("cache")
        val database = SqliteDatabase.open(directory.resolve("db.sqlite")).also { it.migrate() }
        try {
            val manager = DefaultCacheManager(database, { root })
            val adapter = CacheManagerStreamCacheAdapter(manager, { root }, { null })

            assertEquals(null, adapter.cachedFile("missing"))
        } finally {
            database.close()
        }
    }
}
