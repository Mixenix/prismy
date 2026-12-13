package io.prismy.core.storage

import io.prismy.core.music.AudioQuality
import io.prismy.core.music.Track
import java.nio.file.Path
import java.time.Instant

data class AppDirectories(
    val configDir: Path,
    val dataDir: Path,
    val defaultCacheDir: Path,
)

data class CacheEntry(
    val videoId: String,
    val audioRelativePath: String,
    val coverRelativePath: String? = null,
    val lyricsRelativePath: String? = null,
    val sizeBytes: Long,
    val lastAccessedAt: Instant,
    val pinnedOffline: Boolean,
    val title: String,
    val artist: String,
    val durationMs: Long? = null,
)

data class CacheStats(
    val autoCacheBytes: Long = 0,
    val pinnedBytes: Long = 0,
    val freeDiskBytes: Long? = null,
    val totalDiskBytes: Long? = null,
    val entryCount: Int = 0,
) {
    val totalBytes: Long get() = autoCacheBytes + pinnedBytes
}

data class CacheSettings(
    val autoCacheEnabled: Boolean = true,
    val autoCacheLimitBytes: Long = 2L * 1024 * 1024 * 1024,
    val quality: AudioQuality = AudioQuality.STANDARD,
)

data class CacheLocationInfo(
    val root: Path,
    val writable: Boolean,
    val freeBytes: Long? = null,
)

enum class CacheMigrationAction {
    MOVE_EXISTING,
    INDEX_EXISTING,
    START_EMPTY,
}

data class CacheMigrationProgress(
    val copiedFiles: Int,
    val totalFiles: Int,
    val copiedBytes: Long,
    val totalBytes: Long,
)

sealed interface CacheMigrationResult {
    data class Success(val root: Path) : CacheMigrationResult
    data class Failure(val reason: String, val cause: Throwable? = null) : CacheMigrationResult
}

data class OfflineDownload(
    val track: Track,
    val state: DownloadState = DownloadState.QUEUED,
    val progressPercent: Int = 0,
    val error: String? = null,
)

enum class DownloadState {
    QUEUED,
    DOWNLOADING,
    COMPLETED,
    FAILED,
    CANCELLED,
}

data class PlaylistRecord(
    val id: String,
    val name: String,
    val trackCount: Int = 0,
    val createdAt: Instant,
)

data class HistoryEntry(
    val track: Track,
    val playedAt: Instant,
)
