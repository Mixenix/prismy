package io.prismy.cli

import io.prismy.core.vpn.StoredSubscription
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import io.prismy.core.platform.OperatingSystem
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CliSubscriptionCacheTest {
    @TempDir
    lateinit var directory: Path

    private val stored = StoredSubscription(
        rawBody = "encrypted-subscription-body".toByteArray(),
        fetchedAt = Instant.parse("2026-12-13T12:00:00Z"),
        headers = mapOf("profile-title" to "Title"),
        sourceUrl = "https://subscription.invalid/x?key=key11",
    )

    @Test
    fun `round trips subscriptions through an encrypted file`() = runTest {
        val cache = CliSubscriptionCache(directory)
        cache.save(stored)

        val loaded = requireNotNull(cache.load())

        assertContentEquals(stored.rawBody, loaded.rawBody)
        assertEquals(stored.fetchedAt, loaded.fetchedAt)
        assertEquals(stored.headers, loaded.headers)
        assertEquals(stored.sourceUrl, loaded.sourceUrl)
    }

    @Test
    fun `payload and key files are owner only`() = runTest {
        val cache = CliSubscriptionCache(directory)
        cache.save(stored)

        val payload = directory.resolve("subscription.bin")
        val key = directory.resolve("subscription.key")
        if (OperatingSystem.current() == OperatingSystem.WINDOWS) {
            val view = Files.getFileAttributeView(payload, AclFileAttributeView::class.java)
            requireNotNull(view)
            assertEquals(System.getProperty("user.name"), view.acl.single().principal().name)
            assertTrue(view.acl.single().permissions().contains(AclEntryPermission.READ_DATA))
        } else {
            assertEquals(
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                Files.getPosixFilePermissions(payload),
            )
            assertEquals(
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                Files.getPosixFilePermissions(key),
            )
        }
    }

    @Test
    fun `corrupted payload is ignored`() = runTest {
        val cache = CliSubscriptionCache(directory)
        cache.save(stored)
        Files.write(directory.resolve("subscription.bin"), byteArrayOf(1, 2, 3))

        assertNull(cache.load())
    }

    @Test
    fun `clear removes the payload`() = runTest {
        val cache = CliSubscriptionCache(directory)
        cache.save(stored)

        cache.clear()

        assertNull(cache.load())
    }
}
