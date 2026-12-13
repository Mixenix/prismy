package io.prismy.core.storage

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SqliteDatabaseTest {

    @TempDir
    lateinit var tempDir: Path

    private fun openDatabase(): SqliteDatabase = SqliteDatabase.open(tempDir.resolve("db.sqlite"))

    @Test
    fun `empty database migrates to schema version one`() {
        openDatabase().use { database ->
            assertEquals(0, database.schemaVersion())

            database.migrate()

            assertEquals(1, database.schemaVersion())
            assertEquals(1, SqliteDatabase.LATEST_SCHEMA_VERSION)
            val tables = database.tableNames()
            assertTrue(
                tables.containsAll(
                    listOf(
                        "cache_entries",
                        "library_tracks",
                        "favorites",
                        "playlists",
                        "playlist_tracks",
                        "history",
                        "settings",
                    ),
                ),
            )
        }
    }

    @Test
    fun `migrations are idempotent and keep existing data`() {
        openDatabase().use { database ->
            database.migrate()
            database.execute("INSERT INTO settings(key, value) VALUES ('theme', 'dark')")

            database.migrate()
            database.migrate()

            assertEquals(1, database.schemaVersion())
            assertEquals("dark", database.queryString("SELECT value FROM settings WHERE key = 'theme'"))
        }
    }

    @Test
    fun `newer schema version is rejected without destructive changes`() {
        openDatabase().use { database ->
            database.execute("CREATE TABLE schema_version(version INTEGER NOT NULL)")
            database.execute("INSERT INTO schema_version(version) VALUES (99)")

            val error = assertFailsWith<StorageError.DatabaseFailure> { database.migrate() }

            assertTrue(error.message.orEmpty().contains("99"))
            assertEquals(99, database.schemaVersion())
            assertFalse(database.tableNames().contains("cache_entries"))
        }
    }

    @Test
    fun `connection enables wal journaling foreign keys and busy timeout`() {
        openDatabase().use { database ->
            database.migrate()

            assertEquals("wal", database.pragma("journal_mode").lowercase())
            assertEquals("1", database.pragma("foreign_keys"))
            assertEquals("5000", database.pragma("busy_timeout"))
        }
    }

    @Test
    fun `open creates missing parent directories`() {
        val path = tempDir.resolve("nested/deeper/db.sqlite")

        SqliteDatabase.open(path).use { database ->
            database.migrate()
            assertTrue(Files.isRegularFile(path))
        }
    }

    @Test
    fun `invalid database file reports a database failure`() {
        val path = tempDir.resolve("corrupted.sqlite")
        Files.write(path, ByteArray(256) { 0x7f })

        assertFailsWith<StorageError.DatabaseFailure> {
            SqliteDatabase.open(path).use { it.migrate() }
        }
    }

    @Test
    fun `closed database rejects further access and close is idempotent`() {
        val database = openDatabase()
        database.migrate()

        database.close()
        database.close()

        assertFailsWith<StorageError.DatabaseFailure> {
            database.withConnection { connection -> connection.createStatement().close() }
        }
    }

    @Test
    fun `concurrent access is serialised by a single connection`() {
        openDatabase().use { database ->
            database.migrate()
            val threads = (1..8).map { worker ->
                Thread {
                    repeat(25) { index ->
                        database.withConnection { connection ->
                            connection.prepareStatement(
                                "INSERT INTO settings(key, value) VALUES (?, ?)",
                            ).use { statement ->
                                statement.setString(1, "key-$worker-$index")
                                statement.setString(2, "value")
                                statement.executeUpdate()
                            }
                        }
                    }
                }
            }

            threads.forEach(Thread::start)
            threads.forEach(Thread::join)

            assertEquals(200, database.queryLong("SELECT COUNT(*) FROM settings"))
        }
    }

    private fun SqliteDatabase.execute(sql: String) {
        withConnection { connection -> connection.createStatement().use { it.execute(sql) } }
    }

    private fun SqliteDatabase.queryString(sql: String): String? = withConnection { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { rows ->
                if (rows.next()) rows.getString(1) else null
            }
        }
    }

    private fun SqliteDatabase.pragma(name: String): String = withConnection { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery("PRAGMA $name").use { rows ->
                rows.next()
                rows.getString(1)
            }
        }
    }

    private fun SqliteDatabase.tableNames(): Set<String> = withConnection { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table'").use { rows ->
                buildSet {
                    while (rows.next()) add(rows.getString(1))
                }
            }
        }
    }
}
