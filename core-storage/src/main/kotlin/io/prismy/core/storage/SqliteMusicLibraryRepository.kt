package io.prismy.core.storage

import io.prismy.core.music.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * SQLite implementation of [MusicLibraryRepository].
 *
 * Track metadata is stored once in `library_tracks`; favorites and playlists reference it by
 * `video_id`, while history keeps a title/artist snapshot so the listening log survives metadata
 * changes. Operations that touch more than one table run in a single transaction.
 */
class SqliteMusicLibraryRepository(
    private val database: Database,
    private val clock: Clock = Clock.systemUTC(),
) : MusicLibraryRepository {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun favorites(): List<Track> = io {
        database.withConnection { connection ->
            connection.prepareStatement(
                """
                SELECT $TRACK_COLUMNS
                FROM favorites f
                JOIN library_tracks t ON t.video_id = f.video_id
                ORDER BY f.added_at DESC, f.rowid DESC
                """.trimIndent(),
            ).use { statement ->
                statement.executeQuery().use { rows -> rows.readTracks() }
            }
        }
    }

    override suspend fun isFavorite(videoId: String): Boolean = io {
        database.withConnection { connection ->
            connection.prepareStatement("SELECT 1 FROM favorites WHERE video_id = ?").use { statement ->
                statement.setString(1, videoId)
                statement.executeQuery().use { rows -> rows.next() }
            }
        }
    }

    override suspend fun setFavorite(track: Track, favorite: Boolean) {
        io {
            database.withConnection { connection ->
                connection.inTransaction {
                    if (favorite) {
                        val now = clock.instant()
                        upsertTrack(connection, track, addedAt = now)
                        connection.prepareStatement(
                            "INSERT OR IGNORE INTO favorites(video_id, added_at) VALUES (?, ?)",
                        ).use { statement ->
                            statement.setString(1, track.videoId)
                            statement.setLong(2, now.toEpochMilli())
                            statement.executeUpdate()
                        }
                    } else {
                        connection.prepareStatement(
                            "DELETE FROM favorites WHERE video_id = ?",
                        ).use { statement ->
                            statement.setString(1, track.videoId)
                            statement.executeUpdate()
                        }
                    }
                }
            }
        }
    }

    override suspend fun playlists(): List<PlaylistRecord> = io {
        database.withConnection { connection ->
            connection.prepareStatement(
                """
                SELECT p.id, p.name, p.created_at,
                       (SELECT COUNT(*) FROM playlist_tracks pt WHERE pt.playlist_id = p.id)
                           AS track_count
                FROM playlists p
                ORDER BY p.created_at ASC, p.rowid ASC
                """.trimIndent(),
            ).use { statement ->
                statement.executeQuery().use { rows ->
                    buildList {
                        while (rows.next()) {
                            add(
                                PlaylistRecord(
                                    id = rows.getString("id"),
                                    name = rows.getString("name"),
                                    trackCount = rows.getInt("track_count"),
                                    createdAt = Instant.ofEpochMilli(rows.getLong("created_at")),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    override suspend fun createPlaylist(name: String): PlaylistRecord = io {
        val id = UUID.randomUUID().toString()
        val createdAt = clock.instant()
        database.withConnection { connection ->
            connection.prepareStatement(
                "INSERT INTO playlists(id, name, created_at) VALUES (?, ?, ?)",
            ).use { statement ->
                statement.setString(1, id)
                statement.setString(2, name)
                statement.setLong(3, createdAt.toEpochMilli())
                statement.executeUpdate()
            }
        }
        PlaylistRecord(id = id, name = name, trackCount = 0, createdAt = createdAt)
    }

    override suspend fun renamePlaylist(playlistId: String, name: String) {
        io {
            database.withConnection { connection ->
                connection.prepareStatement(
                    "UPDATE playlists SET name = ? WHERE id = ?",
                ).use { statement ->
                    statement.setString(1, name)
                    statement.setString(2, playlistId)
                    statement.executeUpdate()
                }
            }
        }
    }

    override suspend fun deletePlaylist(playlistId: String) {
        io {
            database.withConnection { connection ->
                connection.prepareStatement("DELETE FROM playlists WHERE id = ?").use { statement ->
                    statement.setString(1, playlistId)
                    statement.executeUpdate()
                }
            }
        }
    }

    override suspend fun addToPlaylist(playlistId: String, track: Track) {
        io {
            database.withConnection { connection ->
                connection.inTransaction {
                    val playlistExists = connection.prepareStatement(
                        "SELECT 1 FROM playlists WHERE id = ?",
                    ).use { statement ->
                        statement.setString(1, playlistId)
                        statement.executeQuery().use { rows -> rows.next() }
                    }
                    if (!playlistExists) {
                        throw StorageError.DatabaseFailure("playlist does not exist")
                    }
                    val now = clock.instant()
                    upsertTrack(connection, track, addedAt = now)
                    val position = connection.prepareStatement(
                        """
                        SELECT COALESCE(MAX(position), -1) + 1
                        FROM playlist_tracks WHERE playlist_id = ?
                        """.trimIndent(),
                    ).use { statement ->
                        statement.setString(1, playlistId)
                        statement.executeQuery().use { rows ->
                            rows.next()
                            rows.getInt(1)
                        }
                    }
                    connection.prepareStatement(
                        """
                        INSERT OR IGNORE INTO playlist_tracks(playlist_id, video_id, position, added_at)
                        VALUES (?, ?, ?, ?)
                        """.trimIndent(),
                    ).use { statement ->
                        statement.setString(1, playlistId)
                        statement.setString(2, track.videoId)
                        statement.setInt(3, position)
                        statement.setLong(4, now.toEpochMilli())
                        statement.executeUpdate()
                    }
                }
            }
        }
    }

    override suspend fun removeFromPlaylist(playlistId: String, videoId: String) {
        io {
            database.withConnection { connection ->
                connection.prepareStatement(
                    "DELETE FROM playlist_tracks WHERE playlist_id = ? AND video_id = ?",
                ).use { statement ->
                    statement.setString(1, playlistId)
                    statement.setString(2, videoId)
                    statement.executeUpdate()
                }
            }
        }
    }

    override suspend fun playlistTracks(playlistId: String): List<Track> = io {
        database.withConnection { connection ->
            connection.prepareStatement(
                """
                SELECT $TRACK_COLUMNS
                FROM playlist_tracks pt
                JOIN library_tracks t ON t.video_id = pt.video_id
                WHERE pt.playlist_id = ?
                ORDER BY pt.position ASC
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, playlistId)
                statement.executeQuery().use { rows -> rows.readTracks() }
            }
        }
    }

    override suspend fun history(limit: Int): List<HistoryEntry> = io {
        if (limit <= 0) return@io emptyList()
        database.withConnection { connection ->
            connection.prepareStatement(
                """
                SELECT video_id, title, artist, played_at
                FROM history
                ORDER BY played_at DESC, id DESC
                LIMIT ?
                """.trimIndent(),
            ).use { statement ->
                statement.setInt(1, limit)
                statement.executeQuery().use { rows ->
                    buildList {
                        while (rows.next()) {
                            add(
                                HistoryEntry(
                                    track = Track(
                                        videoId = rows.getString("video_id"),
                                        title = rows.getString("title"),
                                        artists = rows.getString("artist")
                                            .takeIf { it.isNotBlank() }
                                            ?.let(::listOf)
                                            ?: emptyList(),
                                    ),
                                    playedAt = Instant.ofEpochMilli(rows.getLong("played_at")),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    override suspend fun recordPlay(track: Track) {
        io {
            database.withConnection { connection ->
                connection.inTransaction {
                    val now = clock.instant()
                    connection.prepareStatement(UPSERT_PLAYED_TRACK).use { statement ->
                        bindTrack(statement, track, addedAt = now, lastPlayedAt = now)
                        statement.executeUpdate()
                    }
                    connection.prepareStatement(
                        "INSERT INTO history(video_id, title, artist, played_at) VALUES (?, ?, ?, ?)",
                    ).use { statement ->
                        statement.setString(1, track.videoId)
                        statement.setString(2, track.title)
                        statement.setString(3, track.artistLine)
                        statement.setLong(4, now.toEpochMilli())
                        statement.executeUpdate()
                    }
                }
            }
        }
    }

    override suspend fun clearHistory() {
        io {
            database.withConnection { connection ->
                connection.prepareStatement("DELETE FROM history").use { it.executeUpdate() }
            }
        }
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private fun upsertTrack(connection: Connection, track: Track, addedAt: Instant) {
        connection.prepareStatement(UPSERT_TRACK).use { statement ->
            bindTrack(statement, track, addedAt = addedAt, lastPlayedAt = null)
            statement.executeUpdate()
        }
    }

    private fun bindTrack(
        statement: PreparedStatement,
        track: Track,
        addedAt: Instant,
        lastPlayedAt: Instant?,
    ) {
        statement.setString(1, track.videoId)
        statement.setString(2, track.title)
        statement.setString(3, encodeArtists(track.artists))
        statement.setString(4, track.album)
        val duration = track.durationSeconds
        if (duration == null) {
            statement.setNull(5, Types.INTEGER)
        } else {
            statement.setInt(5, duration)
        }
        statement.setString(6, track.thumbnailUrl)
        statement.setInt(7, if (track.isExplicit) 1 else 0)
        statement.setInt(8, if (track.isAvailable) 1 else 0)
        statement.setLong(9, addedAt.toEpochMilli())
        if (lastPlayedAt == null) {
            statement.setNull(10, Types.INTEGER)
        } else {
            statement.setLong(10, lastPlayedAt.toEpochMilli())
        }
    }

    private fun encodeArtists(artists: List<String>): String =
        json.encodeToString(ListSerializer(String.serializer()), artists)

    private fun decodeArtists(encoded: String): List<String> = try {
        json.decodeFromString(ListSerializer(String.serializer()), encoded)
    } catch (_: Exception) {
        emptyList()
    }

    private fun ResultSet.readTracks(): List<Track> = buildList {
        while (next()) add(readTrack())
    }

    private fun ResultSet.readTrack(): Track {
        val durationSeconds = getInt("duration_s")
        val hasDuration = !wasNull()
        return Track(
            videoId = getString("video_id"),
            title = getString("title"),
            artists = decodeArtists(getString("artists_json")),
            album = getString("album"),
            durationSeconds = if (hasDuration) durationSeconds else null,
            thumbnailUrl = getString("thumbnail_url"),
            isExplicit = getInt("is_explicit") != 0,
            isAvailable = getInt("is_available") != 0,
        )
    }

    private companion object {
        const val TRACK_COLUMNS =
            "t.video_id, t.title, t.artists_json, t.album, t.duration_s, " +
                "t.thumbnail_url, t.is_explicit, t.is_available"

        val UPSERT_TRACK = """
            INSERT INTO library_tracks(
                video_id, title, artists_json, album, duration_s, thumbnail_url,
                is_explicit, is_available, added_at, last_played_at, play_count
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)
            ON CONFLICT(video_id) DO UPDATE SET
                title = excluded.title,
                artists_json = excluded.artists_json,
                album = excluded.album,
                duration_s = excluded.duration_s,
                thumbnail_url = excluded.thumbnail_url,
                is_explicit = excluded.is_explicit,
                is_available = excluded.is_available
        """.trimIndent()

        val UPSERT_PLAYED_TRACK = """
            INSERT INTO library_tracks(
                video_id, title, artists_json, album, duration_s, thumbnail_url,
                is_explicit, is_available, added_at, last_played_at, play_count
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1)
            ON CONFLICT(video_id) DO UPDATE SET
                title = excluded.title,
                artists_json = excluded.artists_json,
                album = excluded.album,
                duration_s = excluded.duration_s,
                thumbnail_url = excluded.thumbnail_url,
                is_explicit = excluded.is_explicit,
                is_available = excluded.is_available,
                last_played_at = excluded.last_played_at,
                play_count = play_count + 1
        """.trimIndent()
    }
}
