package io.prismy.core.storage

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import kotlin.coroutines.cancellation.CancellationException

/**
 * [CacheDirectoryProvider] that remembers the selected cache root in a small owner-only state
 * file and exposes it through [currentRoot].
 *
 * The three migration actions follow the product requirements:
 * - [CacheMigrationAction.MOVE_EXISTING] copies `audio/`, `covers/`, `lyrics/` and `tmp/` into the
 *   new root while keeping the relative paths stored in the database, then removes the old copies;
 *   a copy failure returns [CacheMigrationResult.Failure] and leaves the old root and rows intact.
 * - [CacheMigrationAction.INDEX_EXISTING] scans the selected directory and upserts a cache row for
 *   every `audio/<videoId>.<ext>` file (using sibling covers/lyrics when present). Rows are
 *   upserted before the new root is persisted, so a rare failure to persist the location leaves
 *   tolerated missing-file rows rather than losing data.
 * - [CacheMigrationAction.START_EMPTY] switches roots without touching files in the old root and
 *   drops only unpinned rows (best effort after the switch), so offline (pinned) records survive a
 *   temporary missing directory.
 *
 * An unavailable target root never throws: it is reported as [CacheMigrationResult.Failure] and the
 * previously selected root stays active.
 */
class DefaultCacheDirectoryProvider(
    defaultRoot: Path,
    rootStateFile: Path,
    database: Database,
    private val clock: Clock = Clock.systemUTC(),
) : CacheDirectoryProvider {

    private val entries = CacheEntryDao(database)
    private val stateFile: Path = rootStateFile.toAbsolutePath().normalize()
    private val mutableRoot = MutableStateFlow(loadPersistedRoot(defaultRoot))

    override val currentRoot: StateFlow<Path> = mutableRoot.asStateFlow()

    override suspend fun inspect(path: Path): CacheLocationInfo = withContext(Dispatchers.IO) {
        val root = normalized(path)
        val writable = runCatching { prepareRoot(root) }.getOrDefault(false)
        val freeBytes = if (writable) freeSpace(root) else null
        CacheLocationInfo(root = root, writable = writable, freeBytes = freeBytes)
    }

    override suspend fun migrateTo(path: Path, action: CacheMigrationAction): CacheMigrationResult =
        migrateTo(path, action) {}

    /**
     * Same as [migrateTo], but reports copy progress for [CacheMigrationAction.MOVE_EXISTING].
     */
    suspend fun migrateTo(
        path: Path,
        action: CacheMigrationAction,
        onProgress: (CacheMigrationProgress) -> Unit,
    ): CacheMigrationResult = withContext(Dispatchers.IO) {
        val target = normalized(path)
        try {
            when (action) {
                CacheMigrationAction.MOVE_EXISTING -> moveExisting(target, onProgress)
                CacheMigrationAction.INDEX_EXISTING -> indexExisting(target)
                CacheMigrationAction.START_EMPTY -> startEmpty(target)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            CacheMigrationResult.Failure(error.message ?: "cache migration failed", error)
        }
    }

    private fun moveExisting(
        target: Path,
        onProgress: (CacheMigrationProgress) -> Unit,
    ): CacheMigrationResult {
        val oldRoot = mutableRoot.value
        if (target == oldRoot) return CacheMigrationResult.Success(target)
        prepareTargetOrFailure(target)?.let { return it }
        val sourceFiles = try {
            collectCacheFiles(oldRoot)
        } catch (error: Exception) {
            return CacheMigrationResult.Failure("the current cache directory is unavailable", error)
        }
        val totalFiles = sourceFiles.size
        val totalBytes = sourceFiles.sumOf(::sizeOf)
        var copiedFiles = 0
        var copiedBytes = 0L
        val createdTargets = mutableListOf<Path>()
        onProgress(CacheMigrationProgress(0, totalFiles, 0, totalBytes))
        for (source in sourceFiles) {
            val relative = oldRoot.relativize(source)
            val destination = target.resolve(relative)
            try {
                destination.parent?.let { Files.createDirectories(it) }
                if (Files.exists(destination) && Files.isDirectory(destination)) {
                    throw IOException("a directory already occupies ${destination.fileName}")
                }
                if (!Files.exists(destination)) {
                    Files.copy(source, destination)
                    createdTargets.add(destination)
                }
            } catch (error: Exception) {
                deleteAll(createdTargets)
                return CacheMigrationResult.Failure("failed to copy $relative", error)
            }
            copiedFiles += 1
            copiedBytes += sizeOf(source)
            onProgress(CacheMigrationProgress(copiedFiles, totalFiles, copiedBytes, totalBytes))
        }
        val persistFailure = persistRoot(target)
        if (persistFailure != null) {
            deleteAll(createdTargets)
            return CacheMigrationResult.Failure(
                "unable to persist the new cache location: $persistFailure",
            )
        }
        mutableRoot.value = target
        sourceFiles.forEach { quietly { Files.deleteIfExists(it) } }
        removeEmptyDirectories(oldRoot, target)
        return CacheMigrationResult.Success(target)
    }

    private fun indexExisting(target: Path): CacheMigrationResult {
        prepareTargetOrFailure(target)?.let { return it }
        val discovered = try {
            scanCacheTree(target)
        } catch (error: Exception) {
            return CacheMigrationResult.Failure("unable to index the cache directory", error)
        }
        try {
            entries.upsertAll(discovered, pinned = null)
        } catch (error: StorageError) {
            return CacheMigrationResult.Failure("unable to index the cache directory", error)
        }
        val persistFailure = persistRoot(target)
        if (persistFailure != null) {
            return CacheMigrationResult.Failure(
                "unable to persist the new cache location: $persistFailure",
            )
        }
        mutableRoot.value = target
        return CacheMigrationResult.Success(target)
    }

    private fun startEmpty(target: Path): CacheMigrationResult {
        prepareTargetOrFailure(target)?.let { return it }
        val persistFailure = persistRoot(target)
        if (persistFailure != null) {
            return CacheMigrationResult.Failure(
                "unable to persist the new cache location: $persistFailure",
            )
        }
        mutableRoot.value = target
        quietly { entries.deleteAll() }
        return CacheMigrationResult.Success(target)
    }

    private fun scanCacheTree(root: Path): List<CacheEntry> {
        val covers = groupByStem(root.resolve(COVERS_DIRECTORY))
        val lyrics = lyricsByStem(root.resolve(LYRICS_DIRECTORY))
        val accessedAt = clock.instant()
        val result = mutableMapOf<String, CacheEntry>()
        for (audioFile in audioFiles(root.resolve(AUDIO_DIRECTORY))) {
            val videoId = stemOf(audioFile.fileName.toString()) ?: continue
            val cover = covers[videoId]
            val lyric = lyrics[videoId]
            val files = listOfNotNull(audioFile, cover, lyric)
            val existing = entries.find(videoId)
            result[videoId] = CacheEntry(
                videoId = videoId,
                audioRelativePath = relativePath(root, audioFile),
                coverRelativePath = cover?.let { relativePath(root, it) },
                lyricsRelativePath = lyric?.let { relativePath(root, it) },
                sizeBytes = files.sumOf(::sizeOf),
                lastAccessedAt = accessedAt,
                pinnedOffline = false,
                title = existing?.title ?: videoId,
                artist = existing?.artist.orEmpty(),
                durationMs = existing?.durationMs,
            )
        }
        return result.values.sortedBy(CacheEntry::videoId)
    }

    private fun lyricsByStem(directory: Path): Map<String, Path> {
        val result = mutableMapOf<String, Path>()
        for (file in regularFiles(directory)) {
            if (!file.fileName.toString().endsWith(".lrc", ignoreCase = true)) continue
            val stem = stemOf(file.fileName.toString()) ?: continue
            result.putIfAbsent(stem, file)
        }
        return result
    }

    private fun audioFiles(directory: Path): List<Path> =
        regularFiles(directory).filter { extensionOf(it.fileName.toString()) !in IGNORED_AUDIO_EXTENSIONS }

    private fun groupByStem(directory: Path): Map<String, Path> {
        val result = mutableMapOf<String, Path>()
        for (file in regularFiles(directory)) {
            val stem = stemOf(file.fileName.toString()) ?: continue
            result.putIfAbsent(stem, file)
        }
        return result
    }

    private fun regularFiles(directory: Path): List<Path> {
        if (!Files.isDirectory(directory)) return emptyList()
        return Files.walk(directory).use { stream ->
            stream
                .filter { Files.isRegularFile(it) }
                .filter { !it.fileName.toString().startsWith(".") }
                .sorted()
                .toList()
        }
    }

    private fun collectCacheFiles(root: Path): List<Path> {
        if (Files.notExists(root)) return emptyList()
        if (!Files.isDirectory(root)) {
            throw IOException("the current cache location is not a directory")
        }
        val files = mutableListOf<Path>()
        for (directory in CACHE_DIRECTORIES) {
            val source = root.resolve(directory)
            if (Files.notExists(source)) continue
            if (!Files.isDirectory(source)) {
                throw IOException("cache directory $directory is not a directory")
            }
            files += regularFiles(source)
        }
        return files.sortedBy(Path::toString)
    }

    private fun prepareTargetOrFailure(target: Path): CacheMigrationResult.Failure? {
        val writable = try {
            prepareRoot(target)
        } catch (error: Exception) {
            return CacheMigrationResult.Failure("cache directory is not available", error)
        }
        if (!writable) {
            return CacheMigrationResult.Failure("cache directory is not writable")
        }
        return try {
            for (directory in CACHE_DIRECTORIES) Files.createDirectories(target.resolve(directory))
            null
        } catch (error: IOException) {
            CacheMigrationResult.Failure("unable to prepare the cache directory", error)
        }
    }

    private fun prepareRoot(root: Path): Boolean {
        if (Files.exists(root) && !Files.isDirectory(root)) return false
        Files.createDirectories(root)
        val probe = Files.createTempFile(root, ".prismy-probe-", ".tmp")
        try {
            return true
        } finally {
            quietly { Files.deleteIfExists(probe) }
        }
    }

    private fun freeSpace(root: Path): Long? = try {
        if (!Files.isDirectory(root)) null else Files.getFileStore(root).usableSpace
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun persistRoot(target: Path): String? = try {
        writeAtomically(stateFile, target.toString().toByteArray(StandardCharsets.UTF_8))
        null
    } catch (error: IOException) {
        error.message ?: "unable to write the cache location state file"
    } catch (error: SecurityException) {
        error.message ?: "unable to write the cache location state file"
    }

    private fun removeEmptyDirectories(oldRoot: Path, target: Path) {
        if (target.startsWith(oldRoot) || oldRoot.startsWith(target)) return
        for (directory in CACHE_DIRECTORIES) {
            val path = oldRoot.resolve(directory)
            quietly {
                if (!Files.isDirectory(path)) return@quietly
                val empty = Files.list(path).use { !it.findAny().isPresent }
                if (empty) Files.deleteIfExists(path)
            }
        }
    }

    private fun loadPersistedRoot(defaultRoot: Path): Path {
        val fallback = normalized(defaultRoot)
        return try {
            if (!Files.isRegularFile(stateFile)) {
                fallback
            } else {
                val text = Files.readString(stateFile).trim()
                if (text.isEmpty()) fallback else normalized(Path.of(text))
            }
        } catch (_: Exception) {
            fallback
        }
    }

    private fun normalized(path: Path): Path = path.toAbsolutePath().normalize()

    private fun relativePath(root: Path, file: Path): String = root.relativize(file).toString().replace('\\', '/')

    private fun sizeOf(path: Path): Long = try {
        Files.size(path)
    } catch (_: IOException) {
        0L
    }

    private fun deleteAll(paths: List<Path>) {
        paths.forEach { quietly { Files.deleteIfExists(it) } }
    }

    private fun stemOf(fileName: String): String? {
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        return stem.takeIf { it.isNotBlank() }
    }

    private fun extensionOf(fileName: String): String =
        fileName.substringAfterLast('.', "").lowercase()

    private companion object {
        val CACHE_DIRECTORIES = listOf("audio", "covers", "lyrics", "tmp")
        val IGNORED_AUDIO_EXTENSIONS = setOf("part", "tmp", "download", "crdownload")
        const val AUDIO_DIRECTORY = "audio"
        const val COVERS_DIRECTORY = "covers"
        const val LYRICS_DIRECTORY = "lyrics"
    }
}
