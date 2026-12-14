package io.prismy.core.storage

import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types
import java.time.Instant

internal data class CacheTotals(
    val autoCacheBytes: Long,
    val pinnedBytes: Long,
    val entryCount: Int,
)

internal class CacheEntryDao(private val database: Database) {

    fun pinned(): List<CacheEntry> = database.withConnection { connection ->
        connection.prepareStatement("$SELECT_ENTRIES WHERE pinned_offline = 1 ORDER BY last_accessed_at DESC, video_id ASC").use { statement ->
            statement.executeQuery().use { rows ->
                buildList {
                    while (rows.next()) add(readEntry(rows))
                }
            }
        }
    }

    fun autoCache(): List<CacheEntry> = database.withConnection { connection ->
        connection.prepareStatement(
            "$SELECT_ENTRIES WHERE pinned_offline = 0 ORDER BY last_accessed_at DESC, video_id ASC",
        ).use { statement ->
            statement.executeQuery().use { rows ->
                buildList {
                    while (rows.next()) add(readEntry(rows))
                }
            }
        }
    }

    fun find(videoId: String): CacheEntry? = database.withConnection { connection ->
        connection.prepareStatement("$SELECT_ENTRIES WHERE video_id = ?").use { statement ->
            statement.setString(1, videoId)
            statement.executeQuery().use { rows ->
                if (rows.next()) readEntry(rows) else null
            }
        }
    }

    fun upsert(entry: CacheEntry, pinned: Boolean?) = upsertAll(listOf(entry), pinned)

    /**
     * Upserts [entries]. A `null` [pinned] keeps the pin flag already stored for an existing row
     * (so refreshing metadata never silently unpins offline tracks), while a concrete value forces
     * that flag.
     */
    fun upsertAll(entries: List<CacheEntry>, pinned: Boolean?) {
        if (entries.isEmpty()) return
        val sql = if (pinned == null) UPSERT_PRESERVING_PIN else UPSERT_FORCING_PIN
        database.withConnection { connection ->
            connection.inTransaction {
                connection.prepareStatement(sql).use { statement ->
                    for (entry in entries) {
                        bindUpsert(statement, entry, pinned ?: entry.pinnedOffline)
                        statement.addBatch()
                    }
                    statement.executeBatch()
                }
            }
        }
    }

    fun setPinned(videoId: String, pinned: Boolean) {
        database.withConnection { connection ->
            connection.prepareStatement(
                "UPDATE cache_entries SET pinned_offline = ? WHERE video_id = ?",
            ).use { statement ->
                statement.setInt(1, if (pinned) 1 else 0)
                statement.setString(2, videoId)
                statement.executeUpdate()
            }
        }
    }

    fun touch(videoId: String, accessedAt: Instant) {
        database.withConnection { connection ->
            connection.prepareStatement(
                "UPDATE cache_entries SET last_accessed_at = ? WHERE video_id = ?",
            ).use { statement ->
                statement.setLong(1, accessedAt.toEpochMilli())
                statement.setString(2, videoId)
                statement.executeUpdate()
            }
        }
    }

    fun delete(videoId: String) {
        database.withConnection { connection ->
            connection.prepareStatement("DELETE FROM cache_entries WHERE video_id = ?").use { statement ->
                statement.setString(1, videoId)
                statement.executeUpdate()
            }
        }
    }

    fun deleteAll(): Int = database.withConnection { connection ->
        connection.prepareStatement("DELETE FROM cache_entries").use { it.executeUpdate() }
    }

    fun deleteUnpinned(): Int = database.withConnection { connection ->
        connection.createStatement().use {
            it.executeUpdate("DELETE FROM cache_entries WHERE pinned_offline = 0")
        }
    }

    fun unpinnedByLeastRecent(): List<CacheEntry> = database.withConnection { connection ->
        connection.prepareStatement(
            "$SELECT_ENTRIES WHERE pinned_offline = 0 ORDER BY last_accessed_at ASC, video_id ASC",
        ).use { statement ->
            statement.executeQuery().use { rows ->
                buildList {
                    while (rows.next()) add(readEntry(rows))
                }
            }
        }
    }

    fun totals(): CacheTotals = database.withConnection { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(
                """
                SELECT COUNT(*),
                       COALESCE(SUM(CASE WHEN pinned_offline = 1 THEN size_bytes ELSE 0 END), 0),
                       COALESCE(SUM(CASE WHEN pinned_offline = 0 THEN size_bytes ELSE 0 END), 0)
                FROM cache_entries
                """.trimIndent(),
            ).use { rows ->
                rows.next()
                CacheTotals(
                    autoCacheBytes = rows.getLong(3),
                    pinnedBytes = rows.getLong(2),
                    entryCount = rows.getInt(1),
                )
            }
        }
    }

    private fun readEntry(rows: ResultSet): CacheEntry {
        val durationMs = rows.getLong("duration_ms")
        val hasDuration = !rows.wasNull()
        return CacheEntry(
            videoId = rows.getString("video_id"),
            audioRelativePath = rows.getString("audio_rel_path"),
            coverRelativePath = rows.getString("cover_rel_path"),
            lyricsRelativePath = rows.getString("lyrics_rel_path"),
            sizeBytes = rows.getLong("size_bytes"),
            lastAccessedAt = Instant.ofEpochMilli(rows.getLong("last_accessed_at")),
            pinnedOffline = rows.getInt("pinned_offline") != 0,
            title = rows.getString("title"),
            artist = rows.getString("artist"),
            durationMs = if (hasDuration) durationMs else null,
        )
    }

    private fun bindUpsert(statement: PreparedStatement, entry: CacheEntry, pinnedOnInsert: Boolean) {
        statement.setString(1, entry.videoId)
        statement.setString(2, entry.audioRelativePath)
        statement.setString(3, entry.coverRelativePath)
        statement.setString(4, entry.lyricsRelativePath)
        statement.setLong(5, entry.sizeBytes)
        statement.setLong(6, entry.lastAccessedAt.toEpochMilli())
        statement.setInt(7, if (pinnedOnInsert) 1 else 0)
        statement.setString(8, entry.title)
        statement.setString(9, entry.artist)
        val duration = entry.durationMs
        if (duration == null) {
            statement.setNull(10, Types.INTEGER)
        } else {
            statement.setLong(10, duration)
        }
    }

    private companion object {
        const val SELECT_ENTRIES =
            "SELECT video_id, audio_rel_path, cover_rel_path, lyrics_rel_path, size_bytes, " +
                "last_accessed_at, pinned_offline, title, artist, duration_ms FROM cache_entries"

        val UPSERT_PRESERVING_PIN = """
            INSERT INTO cache_entries(
                video_id, audio_rel_path, cover_rel_path, lyrics_rel_path, size_bytes,
                last_accessed_at, pinned_offline, title, artist, duration_ms
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(video_id) DO UPDATE SET
                audio_rel_path = excluded.audio_rel_path,
                cover_rel_path = excluded.cover_rel_path,
                lyrics_rel_path = excluded.lyrics_rel_path,
                size_bytes = excluded.size_bytes,
                last_accessed_at = excluded.last_accessed_at,
                title = excluded.title,
                artist = excluded.artist,
                duration_ms = excluded.duration_ms
        """.trimIndent()

        val UPSERT_FORCING_PIN = """
            INSERT INTO cache_entries(
                video_id, audio_rel_path, cover_rel_path, lyrics_rel_path, size_bytes,
                last_accessed_at, pinned_offline, title, artist, duration_ms
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(video_id) DO UPDATE SET
                audio_rel_path = excluded.audio_rel_path,
                cover_rel_path = excluded.cover_rel_path,
                lyrics_rel_path = excluded.lyrics_rel_path,
                size_bytes = excluded.size_bytes,
                last_accessed_at = excluded.last_accessed_at,
                pinned_offline = excluded.pinned_offline,
                title = excluded.title,
                artist = excluded.artist,
                duration_ms = excluded.duration_ms
        """.trimIndent()
    }
}
