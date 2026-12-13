package io.prismy.core.storage

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** [SettingsStore] backed by the `settings(key, value)` table. */
class SqliteSettingsStore(private val database: Database) : SettingsStore {

    override suspend fun get(key: String): String? = withContext(Dispatchers.IO) {
        database.withConnection { connection ->
            connection.prepareStatement("SELECT value FROM settings WHERE key = ?").use { statement ->
                statement.setString(1, key)
                statement.executeQuery().use { rows ->
                    if (rows.next()) rows.getString(1) else null
                }
            }
        }
    }

    override suspend fun put(key: String, value: String) {
        withContext(Dispatchers.IO) {
            database.withConnection { connection ->
                connection.prepareStatement(
                    """
                    INSERT INTO settings(key, value) VALUES (?, ?)
                    ON CONFLICT(key) DO UPDATE SET value = excluded.value
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, key)
                    statement.setString(2, value)
                    statement.executeUpdate()
                }
            }
        }
    }

    override suspend fun remove(key: String) {
        withContext(Dispatchers.IO) {
            database.withConnection { connection ->
                connection.prepareStatement("DELETE FROM settings WHERE key = ?").use { statement ->
                    statement.setString(1, key)
                    statement.executeUpdate()
                }
            }
        }
    }
}
