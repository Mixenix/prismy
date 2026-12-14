package io.prismy.core.storage

import io.prismy.core.music.Track
import kotlinx.coroutines.flow.StateFlow
import java.nio.file.Path

interface AppDirectoriesProvider {
    fun resolve(): AppDirectories
}

interface CacheDirectoryProvider {
    val currentRoot: StateFlow<Path>

    suspend fun inspect(path: Path): CacheLocationInfo

    suspend fun migrateTo(path: Path, action: CacheMigrationAction): CacheMigrationResult
}

interface CacheManager {
    suspend fun find(videoId: String): CacheEntry?

    suspend fun pinned(): List<CacheEntry>

    suspend fun autoCache(): List<CacheEntry>

    suspend fun registerAutoCache(entry: CacheEntry)

    suspend fun pinOffline(entry: CacheEntry)

    suspend fun unpin(videoId: String)

    suspend fun touch(videoId: String)

    suspend fun stats(): CacheStats

    suspend fun enforceAutoCacheLimit()

    suspend fun clearAutoCache()

    suspend fun clearTemporaryFiles()
}

interface MusicLibraryRepository {
    suspend fun favorites(): List<Track>

    suspend fun isFavorite(videoId: String): Boolean

    suspend fun setFavorite(track: Track, favorite: Boolean)

    suspend fun playlists(): List<PlaylistRecord>

    suspend fun createPlaylist(name: String): PlaylistRecord

    suspend fun renamePlaylist(playlistId: String, name: String)

    suspend fun deletePlaylist(playlistId: String)

    suspend fun addToPlaylist(playlistId: String, track: Track)

    suspend fun removeFromPlaylist(playlistId: String, videoId: String)

    suspend fun playlistTracks(playlistId: String): List<Track>

    suspend fun history(limit: Int = 100): List<HistoryEntry>

    suspend fun recordPlay(track: Track)

    /** Clears the listening history only; downloads and cache stay intact. */
    suspend fun clearHistory()
}

interface OfflineDownloadManager {
    val downloads: StateFlow<List<OfflineDownload>>

    suspend fun enqueue(tracks: List<Track>)

    suspend fun cancel(videoId: String)
}

interface SettingsStore {
    suspend fun get(key: String): String?

    suspend fun put(key: String, value: String)

    suspend fun remove(key: String)
}

interface SecretStore {
    suspend fun put(secretId: String, value: ByteArray)

    suspend fun get(secretId: String): ByteArray?

    suspend fun delete(secretId: String)
}
