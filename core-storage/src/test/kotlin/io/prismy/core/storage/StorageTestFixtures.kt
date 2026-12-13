package io.prismy.core.storage

import io.prismy.core.music.Track
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.sql.ResultSet
import java.time.Instant

internal val TEST_INSTANT: Instant = Instant.parse("2024-05-01T12:00:00Z")

internal val POSIX_TEST_SUPPORTED: Boolean =
    FileSystems.getDefault().supportedFileAttributeViews().contains("posix")

internal data class CacheRow(
    val videoId: String,
    val audioRelativePath: String,
    val coverRelativePath: String?,
    val lyricsRelativePath: String?,
    val sizeBytes: Long,
    val lastAccessedAt: Instant,
    val pinned: Boolean,
    val title: String,
)

internal fun openTestDatabase(directory: Path): SqliteDatabase =
    SqliteDatabase.open(directory.resolve("prismy.sqlite")).also { it.migrate() }

internal fun writeTestFile(root: Path, relativePath: String, bytes: Int = 8): Path {
    val file = root.resolve(relativePath)
    file.parent?.let { Files.createDirectories(it) }
    Files.write(file, ByteArray(bytes))
    return file
}

internal fun testTrack(
    videoId: String,
    title: String = "Title $videoId",
    artists: List<String> = listOf("Artist $videoId"),
    album: String? = null,
    durationSeconds: Int? = 180,
    thumbnailUrl: String? = null,
    isExplicit: Boolean = false,
    isAvailable: Boolean = true,
): Track = Track(
    videoId = videoId,
    title = title,
    artists = artists,
    album = album,
    durationSeconds = durationSeconds,
    thumbnailUrl = thumbnailUrl,
    isExplicit = isExplicit,
    isAvailable = isAvailable,
)

internal fun testCacheEntry(
    videoId: String,
    sizeBytes: Long,
    accessedAt: Instant = TEST_INSTANT,
    pinned: Boolean = false,
    audioRelativePath: String = "audio/$videoId.webm",
    coverRelativePath: String? = null,
    lyricsRelativePath: String? = null,
): CacheEntry = CacheEntry(
    videoId = videoId,
    audioRelativePath = audioRelativePath,
    coverRelativePath = coverRelativePath,
    lyricsRelativePath = lyricsRelativePath,
    sizeBytes = sizeBytes,
    lastAccessedAt = accessedAt,
    pinnedOffline = pinned,
    title = "Title $videoId",
    artist = "Artist $videoId",
)

internal fun Database.cacheRows(): List<CacheRow> = withConnection { connection ->
    connection.createStatement().use { statement ->
        statement.executeQuery(
            """
            SELECT video_id, audio_rel_path, cover_rel_path, lyrics_rel_path, size_bytes,
                   last_accessed_at, pinned_offline, title
            FROM cache_entries
            """.trimIndent(),
        ).use { rows ->
            buildList {
                while (rows.next()) add(rows.readCacheRow())
            }
        }
    }
}

internal fun Database.cacheRow(videoId: String): CacheRow? =
    cacheRows().firstOrNull { it.videoId == videoId }

internal fun Database.queryLong(sql: String, vararg stringParameters: String): Long =
    withConnection { connection ->
        connection.prepareStatement(sql).use { statement ->
            stringParameters.forEachIndexed { index, value ->
                statement.setString(index + 1, value)
            }
            statement.executeQuery().use { rows ->
                rows.next()
                rows.getLong(1)
            }
        }
    }

private fun ResultSet.readCacheRow(): CacheRow {
    val sizeBytes = getLong("size_bytes")
    val accessedAt = getLong("last_accessed_at")
    return CacheRow(
        videoId = getString("video_id"),
        audioRelativePath = getString("audio_rel_path"),
        coverRelativePath = getString("cover_rel_path"),
        lyricsRelativePath = getString("lyrics_rel_path"),
        sizeBytes = sizeBytes,
        lastAccessedAt = Instant.ofEpochMilli(accessedAt),
        pinned = getInt("pinned_offline") != 0,
        title = getString("title"),
    )
}
