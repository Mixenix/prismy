package io.prismy.core.storage

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SqliteSettingsStoreTest {

    @TempDir
    lateinit var tempDir: Path

    private lateinit var database: Database
    private lateinit var settings: SqliteSettingsStore

    @BeforeEach
    fun setUp() {
        database = openTestDatabase(tempDir)
        settings = SqliteSettingsStore(database)
    }

    @AfterEach
    fun tearDown() {
        database.close()
    }

    @Test
    fun `missing key returns null`() = runTest {
        assertNull(settings.get("missing"))
    }

    @Test
    fun `put and get round trip a value`() = runTest {
        settings.put("theme", "dark")

        assertEquals("dark", settings.get("theme"))
    }

    @Test
    fun `put overwrites an existing value`() = runTest {
        settings.put("volume", "50")
        settings.put("volume", "80")

        assertEquals("80", settings.get("volume"))
        assertEquals(1, database.queryLong("SELECT COUNT(*) FROM settings"))
    }

    @Test
    fun `remove deletes the key and missing removal is tolerated`() = runTest {
        settings.put("cache.root", "/tmp/cache")

        settings.remove("cache.root")
        settings.remove("cache.root")

        assertNull(settings.get("cache.root"))
    }

    @Test
    fun `values survive a new store instance`() = runTest {
        settings.put("autoCacheLimitBytes", "1073741824")

        val reopened = SqliteSettingsStore(database)

        assertEquals("1073741824", reopened.get("autoCacheLimitBytes"))
    }

    @Test
    fun `values may contain unicode and empty strings`() = runTest {
        settings.put("greeting", "Привет, мир")
        settings.put("empty", "")

        assertEquals("Привет, мир", settings.get("greeting"))
        assertEquals("", settings.get("empty"))
    }
}
