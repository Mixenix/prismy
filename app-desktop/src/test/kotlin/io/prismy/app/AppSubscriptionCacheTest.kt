package io.prismy.app

import io.prismy.core.storage.EncryptedSecretStore
import io.prismy.core.vpn.StoredSubscription
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AppSubscriptionCacheTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `real serializer round-trips a subscription through encrypted cache`() = runTest {
        val cache = AppSubscriptionCache(EncryptedSecretStore(directory))
        val raw = "vless://example?secret=value\n".toByteArray()
        val stored = StoredSubscription(
            rawBody = raw,
            fetchedAt = Instant.parse("2026-12-13T12:00:00Z"),
            headers = mapOf("profile-title" to "Test subscription"),
            sourceUrl = "https://subscription.example.test/feed",
        )

        cache.save(stored)
        val loaded = assertNotNull(cache.load())

        assertContentEquals(raw, loaded.rawBody)
        assertEquals(stored.fetchedAt, loaded.fetchedAt)
        assertEquals(stored.headers, loaded.headers)
        assertEquals(stored.sourceUrl, loaded.sourceUrl)
    }

    @Test
    fun `clear removes the cached subscription`() = runTest {
        val cache = AppSubscriptionCache(EncryptedSecretStore(directory))
        cache.save(StoredSubscription(byteArrayOf(1, 2, 3), Instant.EPOCH))
        cache.clear()
        assertNull(cache.load())
    }
}
