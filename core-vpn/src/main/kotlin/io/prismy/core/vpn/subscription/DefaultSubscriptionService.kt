package io.prismy.core.vpn.subscription

import io.prismy.core.vpn.ImportError
import io.prismy.core.vpn.ImportedLink
import io.prismy.core.vpn.LinkImporter
import io.prismy.core.vpn.StoredSubscription
import io.prismy.core.vpn.Subscription
import io.prismy.core.vpn.SubscriptionCache
import io.prismy.core.vpn.SubscriptionDecryptor
import io.prismy.core.vpn.SubscriptionError
import io.prismy.core.vpn.SubscriptionFetcher
import io.prismy.core.vpn.SubscriptionParser
import io.prismy.core.vpn.SubscriptionService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Clock

class DefaultSubscriptionService(
    private val importer: LinkImporter,
    private val fetcher: SubscriptionFetcher,
    private val decryptor: SubscriptionDecryptor,
    private val parser: SubscriptionParser,
    private val cache: SubscriptionCache,
    private val clock: Clock = Clock.systemUTC(),
) : SubscriptionService {

    private val _current = MutableStateFlow<Subscription?>(null)
    override val current: StateFlow<Subscription?> = _current.asStateFlow()

    override suspend fun importLink(rawInput: String): Subscription {
        val imported = importer.import(rawInput)
        val subscription = when (imported) {
            is ImportedLink.SubscriptionUrl -> fetchAndParse(imported.url, sourceUrl = imported.url)
            is ImportedLink.ProxyUris -> parseAndStore(
                body = imported.uris.joinToString("\n").toByteArray(),
                headers = mapOf(KIND_HEADER to KIND_URIS),
                sourceUrl = null,
            )
            is ImportedLink.InlineConfig -> parseAndStore(
                body = imported.payload.toByteArray(),
                headers = mapOf(KIND_HEADER to KIND_INLINE),
                sourceUrl = null,
            )
        }
        _current.value = subscription
        return subscription
    }

    override suspend fun refresh(): Subscription {
        val stored = cache.load()
        val sourceUrl = stored?.sourceUrl
        if (stored == null || sourceUrl == null) {
            return _current.value ?: loadCached() ?: throw ImportError.UnsupportedInput("no subscription to refresh")
        }
        val subscription = fetchAndParse(sourceUrl, sourceUrl)
        _current.value = subscription
        return subscription
    }

    override suspend fun loadCached(): Subscription? {
        val stored = cache.load() ?: return null
        val subscription = parser.parse(stored.rawBody, stored.headers)
        _current.value = subscription
        return subscription
    }

    private suspend fun fetchAndParse(url: String, sourceUrl: String): Subscription {
        val response = try {
            fetcher.fetch(url)
        } catch (error: SubscriptionError.HttpStatusFailure) {
            if (error.statusCode == 401 || error.statusCode == 403 || error.statusCode == 410) {
                throw SubscriptionError.KeyExpired()
            }
            throw error
        }
        val plainBody = decryptor.decrypt(response, HappUrls.keyIdFrom(url))
        if (DecoyDetector.isDecoy(plainBody)) throw ImportError.DecoyDetected()
        val subscription = parser.parse(plainBody, response.headers)
        cache.save(
            StoredSubscription(
                rawBody = plainBody,
                fetchedAt = clock.instant(),
                headers = response.headers,
                sourceUrl = sourceUrl,
            ),
        )
        return subscription
    }

    private suspend fun parseAndStore(
        body: ByteArray,
        headers: Map<String, String>,
        sourceUrl: String?,
    ): Subscription {
        val subscription = parser.parse(body, headers)
        cache.save(
            StoredSubscription(
                rawBody = body,
                fetchedAt = clock.instant(),
                headers = headers,
                sourceUrl = sourceUrl,
            ),
        )
        return subscription
    }

    private companion object {
        const val KIND_HEADER = "x-prismy-kind"
        const val KIND_URIS = "uris"
        const val KIND_INLINE = "inline"
    }
}
