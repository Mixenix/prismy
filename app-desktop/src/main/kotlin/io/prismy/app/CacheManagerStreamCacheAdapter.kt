package io.prismy.app

import io.prismy.core.audio.StreamCachePort
import io.prismy.core.storage.CacheEntry
import io.prismy.core.storage.CacheManager
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant

/** Publishes completed streams into the persistent audio cache and SQLite cache_entries. */
class CacheManagerStreamCacheAdapter(
    private val cache: CacheManager,
    private val root: () -> Path,
    private val enabled: () -> Boolean,
    private val onChanged: () -> Unit = {},
) : StreamCachePort {
    override fun cachedFile(videoId: String): Path? {
        val entry = runBlocking { cache.find(videoId) } ?: return null
        val base = root().toAbsolutePath().normalize()
        val file = base.resolve(entry.audioRelativePath).normalize()
        return file.takeIf { it.startsWith(base) && Files.isRegularFile(it) }
    }

    private fun log(videoId: String, sizeBytes: Long, result: String) {
        System.err.println("prismy-autocache: videoId=$videoId bytes=$sizeBytes enabled=${enabled()} result=$result")
    }

    override fun onCompleted(videoId: String, extension: String, sizeBytes: Long, file: Path) {
        if (!enabled()) {
            log(videoId, sizeBytes, "skipped:disabled")
            return
        }
        try {
            publish(videoId, extension, sizeBytes, file)
            log(videoId, sizeBytes, "published")
        } catch (failure: Exception) {
            log(videoId, sizeBytes, "skipped:${failure::class.simpleName}")
            throw failure
        }
    }

    private fun publish(videoId: String, extension: String, sizeBytes: Long, file: Path) {
        runBlocking {
            val base = root().toAbsolutePath().normalize()
            val target = base.resolve("audio").resolve("$videoId.${extension.filter { it.isLetterOrDigit() }.ifBlank { "bin" }}")
            Files.createDirectories(target.parent)
            if (file.toAbsolutePath().normalize() != target.toAbsolutePath().normalize()) {
                // Copy, not move: an in-flight local HTTP response may still hold the .part
                // open. The stream server removes the .part after its readers finish.
                Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING)
            }
            cache.registerAutoCache(
                CacheEntry(
                    videoId = videoId,
                    audioRelativePath = "audio/${target.fileName}",
                    sizeBytes = if (sizeBytes > 0) sizeBytes else runCatching { Files.size(target) }.getOrDefault(0),
                    lastAccessedAt = Instant.now(),
                    pinnedOffline = false,
                    title = videoId,
                    artist = "",
                ),
            )
        }
        onChanged()
    }
}
