package io.prismy.core.storage

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * SQLite implementation of [Database] backed by a single JDBC connection.
 *
 * The connection is configured with WAL journaling, `foreign_keys=ON` and `busy_timeout=5000`.
 * Every operation is serialised by a reentrant lock; [close] is safe to call more than once.
 */
class SqliteDatabase private constructor(
    override val path: Path,
    private val connection: Connection,
) : Database {

    private val lock = ReentrantLock()
    private var closed = false

    override fun <T> withConnection(block: (Connection) -> T): T = lock.withLock {
        if (closed) throw StorageError.DatabaseFailure("local database is closed")
        try {
            block(connection)
        } catch (error: SQLException) {
            throw StorageError.DatabaseFailure("SQLite statement failed: ${error.message}", error)
        }
    }

    override fun migrate() {
        withConnection { connection ->
            connection.createStatement().use { it.execute(CREATE_SCHEMA_VERSION) }
            val current = readVersion(connection)
            if (current > LATEST_SCHEMA_VERSION) {
                throw StorageError.DatabaseFailure(
                    "database schema version $current is newer than supported version " +
                        LATEST_SCHEMA_VERSION,
                )
            }
            val pending = SchemaMigrations.ALL
                .filter { it.version > current }
                .sortedBy(Migration::version)
            if (pending.isEmpty()) return@withConnection
            connection.inTransaction {
                for (migration in pending) {
                    for (statement in migration.statements) {
                        connection.createStatement().use { it.execute(statement) }
                    }
                    connection.prepareStatement("DELETE FROM schema_version").use { it.executeUpdate() }
                    connection.prepareStatement("INSERT INTO schema_version(version) VALUES (?)")
                        .use { statement ->
                            statement.setInt(1, migration.version)
                            statement.executeUpdate()
                        }
                }
            }
        }
    }

    override fun schemaVersion(): Int = withConnection { connection ->
        val versionTablePresent = connection.createStatement().use { statement ->
            statement.executeQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'schema_version'",
            ).use { rows -> rows.next() }
        }
        if (versionTablePresent) readVersion(connection) else 0
    }

    override fun close() {
        lock.withLock {
            if (closed) return
            closed = true
            quietly { connection.close() }
        }
    }

    private fun readVersion(connection: Connection): Int {
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT MAX(version) FROM schema_version").use { rows ->
                val hasRow = rows.next()
                val version = if (hasRow) rows.getInt(1) else 0
                return if (hasRow && !rows.wasNull()) version else 0
            }
        }
    }

    companion object {
        val LATEST_SCHEMA_VERSION: Int = SchemaMigrations.latestVersion

        private const val CREATE_SCHEMA_VERSION =
            "CREATE TABLE IF NOT EXISTS schema_version(version INTEGER NOT NULL)"

        fun open(path: Path): SqliteDatabase {
            val normalized = path.toAbsolutePath().normalize()
            try {
                normalized.parent?.let { Files.createDirectories(it) }
            } catch (error: IOException) {
                throw StorageError.DatabaseFailure(
                    "unable to create the local database directory",
                    error,
                )
            }
            val connection = try {
                DriverManager.getConnection("jdbc:sqlite:$normalized")
            } catch (error: SQLException) {
                throw StorageError.DatabaseFailure("unable to open the local database", error)
            }
            return try {
                configure(connection)
                SqliteDatabase(normalized, connection)
            } catch (error: SQLException) {
                quietly { connection.close() }
                throw StorageError.DatabaseFailure("unable to configure the local database", error)
            }
        }

        private fun configure(connection: Connection) {
            connection.createStatement().use { statement ->
                statement.execute("PRAGMA journal_mode=WAL")
                statement.execute("PRAGMA foreign_keys=ON")
                statement.execute("PRAGMA busy_timeout=5000")
            }
        }
    }
}

/**
 * Runs [block] in a transaction and restores autocommit afterwards. Nested calls join the
 * surrounding transaction instead of committing it prematurely.
 */
internal fun <T> Connection.inTransaction(block: () -> T): T {
    if (!autoCommit) return block()
    autoCommit = false
    try {
        val result = block()
        commit()
        return result
    } catch (error: Throwable) {
        quietly { rollback() }
        throw error
    } finally {
        quietly { autoCommit = true }
    }
}
