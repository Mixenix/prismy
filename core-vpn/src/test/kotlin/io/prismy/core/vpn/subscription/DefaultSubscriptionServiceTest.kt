package io.prismy.core.vpn.subscription

import kotlinx.coroutines.test.runTest

import io.prismy.core.vpn.FetchedSubscriptionResponse
import io.prismy.core.vpn.ImportError
import io.prismy.core.vpn.ImportedLink
import io.prismy.core.vpn.LinkImporter
import io.prismy.core.vpn.StoredSubscription
import io.prismy.core.vpn.Subscription
import io.prismy.core.vpn.SubscriptionCache
import io.prismy.core.vpn.SubscriptionDecryptor
import io.prismy.core.vpn.SubscriptionFetcher
import io.prismy.core.vpn.SubscriptionMetadata
import io.prismy.core.vpn.SubscriptionParser
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class DefaultSubscriptionServiceTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-13T12:00:00Z"), ZoneOffset.UTC)
    private val subscription = Subscription(
        metadata = SubscriptionMetadata(title = "Test", fetchedAt = clock.instant()),
        locations = emptyList(),
    )

    private class MemoryCache(var stored: StoredSubscription? = null) : SubscriptionCache {
        override suspend fun load(): StoredSubscription? = stored

        override suspend fun save(stored: StoredSubscription) {
            this.stored = stored
        }

        override suspend fun clear() {
            stored = null
        }
    }

    private class FakeImporter(private val result: ImportedLink) : LinkImporter {
        override fun import(rawInput: String): ImportedLink = result
    }

    private class FakeFetcher(var response: FetchedSubscriptionResponse) : SubscriptionFetcher {
        var calls = 0

        override suspend fun fetch(subscriptionUrl: String): FetchedSubscriptionResponse {
            calls++
            return response
        }
    }

    private class FakeDecryptor(private val plainBody: ByteArray) : SubscriptionDecryptor {
        override fun decrypt(response: FetchedSubscriptionResponse, keyId: String?): ByteArray = plainBody
    }

    private class FakeParser(private val subscription: Subscription) : SubscriptionParser {
        var calls = 0
        var lastHeaders: Map<String, String> = emptyMap()

        override fun parse(body: ByteArray, headers: Map<String, String>): Subscription {
            calls++
            lastHeaders = headers
            return subscription
        }
    }

    private fun service(
        imported: ImportedLink,
        fetchResponse: FetchedSubscriptionResponse = FetchedSubscriptionResponse(200, emptyMap(), "body".toByteArray()),
        plainBody: ByteArray = "body".toByteArray(),
        cache: MemoryCache = MemoryCache(),
        parser: FakeParser = FakeParser(subscription),
        fetcher: FakeFetcher = FakeFetcher(fetchResponse),
    ): Triple<DefaultSubscriptionService, MemoryCache, FakeFetcher> {
        val service = DefaultSubscriptionService(
            importer = FakeImporter(imported),
            fetcher = fetcher,
            decryptor = FakeDecryptor(plainBody),
            parser = parser,
            cache = cache,
            clock = clock,
        )
        return Triple(service, cache, fetcher)
    }

    @Test
    fun `importing a subscription url fetches decrypts parses and caches`() = runTest {
        val headers = mapOf("profile-title" to "Title")
        val response = FetchedSubscriptionResponse(200, headers, "ciphertext".toByteArray())
        val (service, cache, fetcher) = service(
            imported = ImportedLink.SubscriptionUrl("https://subscription.invalid/x?key=key11"),
            fetchResponse = response,
            plainBody = "plain".toByteArray(),
        )

        val result = service.importLink("happ://crypt5/payload")

        assertEquals(subscription, result)
        assertEquals(1, fetcher.calls)
        val stored = requireNotNull(cache.stored)
        assertContentEquals("plain".toByteArray(), stored.rawBody)
        assertEquals(headers, stored.headers)
        assertEquals("https://subscription.invalid/x?key=key11", stored.sourceUrl)
        assertEquals(clock.instant(), stored.fetchedAt)
    }

    @Test
    fun `decoy response is rejected and the cache is kept`() = runTest {
        val previous = StoredSubscription("previous".toByteArray(), clock.instant())
        val cache = MemoryCache(previous)
        val decoy = "vless://x@node.example:443\nОБНОВИТЕ HAPP".toByteArray()
        val (service, _, _) = service(
            imported = ImportedLink.SubscriptionUrl("https://subscription.invalid/x"),
            plainBody = decoy,
            cache = cache,
        )

        assertFailsWith<ImportError.DecoyDetected> { service.importLink("link") }
        assertEquals(previous, cache.stored)
    }

    @Test
    fun `proxy uri import is stored without a source url`() = runTest {
        val (service, cache, _) = service(ImportedLink.ProxyUris(listOf("vless://a@198.51.100.1:443#A")))

        service.importLink("vless://a@198.51.100.1:443#A")

        val stored = requireNotNull(cache.stored)
        assertNull(stored.sourceUrl)
        assertEquals("uris", stored.headers["x-prismy-kind"])
    }

    @Test
    fun `load cached parses stored body`() = runTest {
        val cache = MemoryCache(StoredSubscription("cached".toByteArray(), clock.instant()))
        val parser = FakeParser(subscription)
        val service = DefaultSubscriptionService(
            importer = FakeImporter(ImportedLink.ProxyUris(emptyList())),
            fetcher = FakeFetcher(FetchedSubscriptionResponse(200, emptyMap(), ByteArray(0))),
            decryptor = FakeDecryptor(ByteArray(0)),
            parser = parser,
            cache = cache,
            clock = clock,
        )

        val loaded = service.loadCached()

        assertEquals(subscription, loaded)
        assertEquals(1, parser.calls)
    }

    @Test
    fun `refresh refetches when a source url is stored`() = runTest {
        val cache = MemoryCache(
            StoredSubscription(
                rawBody = "old".toByteArray(),
                fetchedAt = clock.instant(),
                sourceUrl = "https://subscription.invalid/refresh",
            ),
        )
        val (service, _, fetcher) = service(
            imported = ImportedLink.ProxyUris(emptyList()),
            cache = cache,
        )

        service.refresh()

        assertEquals(1, fetcher.calls)
    }
}
