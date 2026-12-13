package io.prismy.core.storage

import io.prismy.core.music.Track
import java.nio.file.Path

/** Local files produced for one track inside the temporary directory passed to [OfflineContentSource.download]. */
data class OfflineContent(
    val audioFile: Path,
    val audioExtension: String,
    val coverFile: Path? = null,
    val lyricsText: String? = null,
)

/**
 * Source seam for [DefaultOfflineDownloadManager].
 *
 * The implementation owns network access, resolves the tracks behind albums and playlists, and
 * materialises a single track into the directory provided by the manager. The manager only moves
 * the returned files into the pinned cache area and registers the cache entry, which keeps this
 * slice testable without network access.
 */
interface OfflineContentSource {
    suspend fun albumTracks(albumId: String): List<Track>

    suspend fun playlistTracks(playlistId: String): List<Track>

    suspend fun download(
        track: Track,
        directory: Path,
        onProgress: (percent: Int) -> Unit,
    ): OfflineContent
}
