package io.prismy.app.state

import io.prismy.core.storage.CacheMigrationAction
import io.prismy.core.storage.CacheMigrationResult
import io.prismy.core.storage.DefaultCacheDirectoryProvider
import io.prismy.core.storage.SqliteDatabase
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CacheMigrationUiTest {
    @TempDir
    lateinit var root: Path

    @Test
    fun `move migration copies the cache tree and switches root`() = runTest {
        val oldRoot = root.resolve("old")
        val newRoot = root.resolve("new")
        Files.createDirectories(oldRoot.resolve("audio"))
        Files.write(oldRoot.resolve("audio/song.webm"), byteArrayOf(1, 2, 3))
        val database = SqliteDatabase.open(root.resolve("db.sqlite")).also { it.migrate() }
        val provider = DefaultCacheDirectoryProvider(
            defaultRoot = oldRoot,
            rootStateFile = root.resolve("cache-root"),
            database = database,
        )

        val result = provider.migrateTo(newRoot, CacheMigrationAction.MOVE_EXISTING)

        assertTrue(result is CacheMigrationResult.Success)
        assertEquals(newRoot.toAbsolutePath().normalize(), provider.currentRoot.value)
        assertTrue(Files.isRegularFile(newRoot.resolve("audio/song.webm")))
        database.close()
    }
}
