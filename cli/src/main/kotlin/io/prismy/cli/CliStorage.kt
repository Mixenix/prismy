package io.prismy.cli

import io.prismy.core.audio.StreamCachePort
import io.prismy.core.music.Track
import io.prismy.core.storage.CacheEntry
import io.prismy.core.storage.CacheManager
import io.prismy.core.storage.DefaultCacheDirectoryProvider
import io.prismy.core.storage.DefaultCacheManager
import io.prismy.core.storage.EncryptedSecretStore
import io.prismy.core.storage.SqliteDatabase
import io.prismy.core.storage.SqliteMusicLibraryRepository
import io.prismy.core.storage.SqliteSettingsStore
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant

/**
 * Composition-root storage bundle for the CLI. Keeps the encrypted secret store, the local
 * database and the cache-root provider together so M3 commands share one consistent view.
 */
internal class CliStorage(paths: CliPaths) : AutoCloseable {
    private val database = SqliteDatabase.open(paths.databaseFile).also { it.migrate() }
    val secrets = EncryptedSecretStore(paths.appDataDirectory)
    val cacheDirectory = DefaultCacheDirectoryProvider(
        defaultRoot = paths.defaultCacheDirectory,
        rootStateFile = paths.cacheRootStateFile,
        database = database,
    )
    val settings = SqliteSettingsStore(database)
    val library = SqliteMusicLibraryRepository(database)
    val cache: CacheManager = DefaultCacheManager(
        database = database,
        cacheRoot = { cacheDirectory.currentRoot.value },
    )

    fun cacheRoot(): Path = cacheDirectory.currentRoot.value

    fun cachePort(currentTrack: () -> Track?): StreamCachePort =
        CacheManagerStreamCacheAdapter(cache, ::cacheRoot, currentTrack)

    override fun close() {
        database.close()
    }
}

/**
 * Bridges the audio module's synchronous [StreamCachePort] to the storage cache. The local
 * stream server hands over a fully downloaded temporary file; it is moved atomically into
 * `audio/` and registered as an automatic (evictable) cache entry.
 */
internal class CacheManagerStreamCacheAdapter(
    private val cache: CacheManager,
    private val root: () -> Path,
    private val currentTrack: () -> Track?,
) : StreamCachePort {

    override fun cachedFile(videoId: String): Path? = runBlocking {
        cache.find(videoId)?.let { entry ->
            val file = root().toAbsolutePath().normalize().resolve(entry.audioRelativePath).normalize()
            file.takeIf { file.startsWith(root().toAbsolutePath().normalize()) && Files.isRegularFile(file) }
        }
    }

    override fun onCompleted(videoId: String, extension: String, sizeBytes: Long, file: Path) {
        runBlocking {
            val cacheRoot = root().toAbsolutePath().normalize()
            val audioDirectory = cacheRoot.resolve("audio")
            Files.createDirectories(audioDirectory)
            val safeExtension = extension.lowercase().filter { it.isLetterOrDigit() }.ifBlank { "bin" }
            val target = audioDirectory.resolve("$videoId.$safeExtension")
            Files.move(file, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            val track = currentTrack()
            cache.registerAutoCache(
                CacheEntry(
                    videoId = videoId,
                    audioRelativePath = "audio/$videoId.$safeExtension",
                    coverRelativePath = null,
                    lyricsRelativePath = null,
                    sizeBytes = if (sizeBytes > 0) sizeBytes else runCatching { Files.size(target) }.getOrDefault(0),
                    lastAccessedAt = Instant.now(),
                    pinnedOffline = false,
                    title = track?.title ?: videoId,
                    artist = track?.artistLine.orEmpty(),
                    durationMs = track?.durationSeconds?.let { it * 1000L },
                ),
            )
        }
    }
}
