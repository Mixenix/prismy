package io.prismy.core.storage

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.time.Clock

/**
 * [CacheManager] backed by the `cache_entries` table and files below the configured cache root.
 *
 * The database only ever stores paths relative to the cache root; every stored path is normalised
 * and checked to stay inside the current root before it is read or deleted, so a hostile or stale
 * row cannot escape the cache directory.
 *
 * Missing files are tolerated: [find] returns `null` when the audio file of an entry disappeared
 * while the database row is kept for statistics and later LRU cleanup. Deletion failures during
 * eviction also keep the row, matching the "retry later" storage contract.
 */
class DefaultCacheManager(
    database: Database,
    private val cacheRoot: () -> Path,
    private val autoCacheLimitBytes: () -> Long = { CacheSettings().autoCacheLimitBytes },
    private val clock: Clock = Clock.systemUTC(),
) : CacheManager {

    private val entries = CacheEntryDao(database)

    init {
        quietly { ensureDirectories() }
    }

    override suspend fun find(videoId: String): CacheEntry? = io {
        val entry = entries.find(videoId) ?: return@io null
        entry.takeIf { audioFileExists(it) }
    }

    override suspend fun pinned(): List<CacheEntry> = io {
        entries.pinned().filter { audioFileExists(it) }
    }

    override suspend fun autoCache(): List<CacheEntry> = io {
        entries.autoCache().filter { audioFileExists(it) }
    }

    override suspend fun registerAutoCache(entry: CacheEntry) {
        io {
            requireInsideCache(entry)
            ensureDirectoriesQuietly()
            entries.upsert(entry, pinned = null)
        }
    }

    override suspend fun pinOffline(entry: CacheEntry) {
        io {
            requireInsideCache(entry)
            ensureDirectoriesQuietly()
            entries.upsert(entry, pinned = true)
        }
    }

    override suspend fun unpin(videoId: String) {
        io { entries.setPinned(videoId, pinned = false) }
    }

    override suspend fun touch(videoId: String) {
        io { entries.touch(videoId, clock.instant()) }
    }

    override suspend fun stats(): CacheStats = io {
        val totals = entries.totals()
        val disk = diskSpace(root())
        CacheStats(
            autoCacheBytes = totals.autoCacheBytes,
            pinnedBytes = totals.pinnedBytes,
            freeDiskBytes = disk?.usableBytes,
            totalDiskBytes = disk?.totalBytes,
            entryCount = totals.entryCount,
        )
    }

    override suspend fun enforceAutoCacheLimit() {
        io {
            val limit = autoCacheLimitBytes()
            if (limit <= 0) return@io
            var autoBytes = entries.totals().autoCacheBytes
            if (autoBytes <= limit) return@io
            for (entry in entries.unpinnedByLeastRecent()) {
                if (autoBytes <= limit) break
                if (deleteFiles(entry)) {
                    entries.delete(entry.videoId)
                    autoBytes -= entry.sizeBytes
                }
            }
        }
    }

    override suspend fun clearAutoCache() {
        io {
            for (entry in entries.unpinnedByLeastRecent()) {
                if (deleteFiles(entry)) entries.delete(entry.videoId)
            }
        }
    }

    override suspend fun clearTemporaryFiles() {
        io {
            val temporaryDirectory = root().resolve(TEMP_DIRECTORY)
            if (!Files.isDirectory(temporaryDirectory)) return@io
            try {
                Files.list(temporaryDirectory).use { children ->
                    children.forEach { child ->
                        try {
                            Files.deleteIfExists(child)
                        } catch (_: IOException) {
                        }
                    }
                }
            } catch (_: IOException) {
            } catch (_: SecurityException) {
            }
        }
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private fun root(): Path = cacheRoot().toAbsolutePath().normalize()

    private fun ensureDirectories() {
        val root = root()
        for (directory in CACHE_DIRECTORIES) Files.createDirectories(root.resolve(directory))
    }

    private fun ensureDirectoriesQuietly() {
        quietly { ensureDirectories() }
    }

    private fun audioFileExists(entry: CacheEntry): Boolean {
        val audio = absolutePath(entry.audioRelativePath) ?: return false
        return try {
            Files.isRegularFile(audio)
        } catch (_: SecurityException) {
            false
        }
    }

    private fun absolutePath(relativePath: String): Path? {
        val relative = try {
            Path.of(relativePath)
        } catch (_: InvalidPathException) {
            return null
        }
        if (relative.isAbsolute) return null
        val root = root()
        val resolved = root.resolve(relative).normalize()
        return resolved.takeIf { it.startsWith(root) && it != root }
    }

    private fun requireInsideCache(entry: CacheEntry) {
        val paths = listOfNotNull(
            entry.audioRelativePath,
            entry.coverRelativePath,
            entry.lyricsRelativePath,
        )
        for (relativePath in paths) {
            require(absolutePath(relativePath) != null) {
                "cache entry paths must stay inside the cache directory"
            }
        }
    }

    /**
     * Deletes the files of [entry] and returns `true` when the row may be removed. Already
     * missing files count as deleted; a real filesystem failure keeps the row for a later retry.
     */
    private fun deleteFiles(entry: CacheEntry): Boolean {
        var failed = false
        val paths = listOfNotNull(
            entry.audioRelativePath,
            entry.coverRelativePath,
            entry.lyricsRelativePath,
        )
        for (relativePath in paths) {
            val path = absolutePath(relativePath) ?: continue
            try {
                Files.deleteIfExists(path)
            } catch (_: IOException) {
                failed = true
            } catch (_: SecurityException) {
                failed = true
            }
        }
        return !failed
    }

    private fun diskSpace(root: Path): DiskSpace? = try {
        if (!Files.isDirectory(root)) {
            null
        } else {
            val store = Files.getFileStore(root)
            DiskSpace(usableBytes = store.usableSpace, totalBytes = store.totalSpace)
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private data class DiskSpace(val usableBytes: Long, val totalBytes: Long)

    private companion object {
        val CACHE_DIRECTORIES = listOf("audio", "covers", "lyrics", "tmp")
        const val TEMP_DIRECTORY = "tmp"
    }
}
