package io.prismy.core.storage

internal data class Migration(
    val version: Int,
    val statements: List<String>,
)

/**
 * Forward-only schema migrations. A migration is applied in one transaction together with the
 * `schema_version` update, so a failing migration never leaves a half-migrated database behind.
 */
internal object SchemaMigrations {
    val ALL: List<Migration> = listOf(
        Migration(
            version = 1,
            statements = listOf(
                """
                CREATE TABLE cache_entries (
                    video_id TEXT PRIMARY KEY NOT NULL,
                    audio_rel_path TEXT NOT NULL,
                    cover_rel_path TEXT,
                    lyrics_rel_path TEXT,
                    size_bytes INTEGER NOT NULL,
                    last_accessed_at INTEGER NOT NULL,
                    pinned_offline INTEGER NOT NULL DEFAULT 0,
                    title TEXT NOT NULL,
                    artist TEXT NOT NULL,
                    duration_ms INTEGER
                )
                """.trimIndent(),
                """
                CREATE INDEX cache_entries_lru_index
                    ON cache_entries(pinned_offline, last_accessed_at)
                """.trimIndent(),
                """
                CREATE TABLE library_tracks (
                    video_id TEXT PRIMARY KEY NOT NULL,
                    title TEXT NOT NULL,
                    artists_json TEXT NOT NULL,
                    album TEXT,
                    duration_s INTEGER,
                    thumbnail_url TEXT,
                    is_explicit INTEGER NOT NULL DEFAULT 0,
                    is_available INTEGER NOT NULL DEFAULT 1,
                    added_at INTEGER NOT NULL,
                    last_played_at INTEGER,
                    play_count INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
                """
                CREATE TABLE favorites (
                    video_id TEXT PRIMARY KEY NOT NULL
                        REFERENCES library_tracks(video_id) ON DELETE CASCADE,
                    added_at INTEGER NOT NULL
                )
                """.trimIndent(),
                """
                CREATE TABLE playlists (
                    id TEXT PRIMARY KEY NOT NULL,
                    name TEXT NOT NULL,
                    created_at INTEGER NOT NULL
                )
                """.trimIndent(),
                """
                CREATE TABLE playlist_tracks (
                    playlist_id TEXT NOT NULL
                        REFERENCES playlists(id) ON DELETE CASCADE,
                    video_id TEXT NOT NULL,
                    position INTEGER NOT NULL,
                    added_at INTEGER NOT NULL,
                    PRIMARY KEY (playlist_id, video_id)
                )
                """.trimIndent(),
                """
                CREATE INDEX playlist_tracks_order_index
                    ON playlist_tracks(playlist_id, position)
                """.trimIndent(),
                """
                CREATE TABLE history (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    video_id TEXT NOT NULL,
                    title TEXT NOT NULL,
                    artist TEXT NOT NULL,
                    played_at INTEGER NOT NULL
                )
                """.trimIndent(),
                """
                CREATE INDEX history_played_at_index
                    ON history(played_at DESC)
                """.trimIndent(),
                """
                CREATE TABLE settings (
                    key TEXT PRIMARY KEY NOT NULL,
                    value TEXT NOT NULL
                )
                """.trimIndent(),
            ),
        ),
    )

    val latestVersion: Int = ALL.maxOf(Migration::version)
}
