package io.prismy.core.storage

import java.nio.file.Path
import java.sql.Connection

/**
 * Thread-safe access point to the local SQLite database.
 *
 * A single connection is owned by the implementation and guarded by a lock, so one instance may
 * be shared by every repository in the process. [withConnection] never exposes the connection to
 * two threads at the same time.
 */
interface Database : AutoCloseable {
    val path: Path

    /** Runs [block] with exclusive access to the underlying connection. */
    fun <T> withConnection(block: (Connection) -> T): T

    /**
     * Applies every forward-only migration the database has not seen yet.
     *
     * An empty database is brought to the latest schema version, repeating the call is a no-op
     * and a database written by a newer application version is reported as a
     * [StorageError.DatabaseFailure] without touching existing data.
     */
    fun migrate()

    /** Installed schema version, or `0` when the database has not been initialised yet. */
    fun schemaVersion(): Int
}
