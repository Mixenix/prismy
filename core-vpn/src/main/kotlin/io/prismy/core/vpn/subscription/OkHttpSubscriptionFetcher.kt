package io.prismy.core.vpn.subscription

import io.prismy.core.vpn.FetchedSubscriptionResponse
import io.prismy.core.vpn.ProxyEndpointProvider
import io.prismy.core.vpn.SubscriptionError
import io.prismy.core.vpn.SubscriptionFetcher
import io.prismy.core.vpn.net.HttpClientFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI

data class SubscriptionFetcherConfig(
    val userAgent: String = "Happ/4.6.0",
    val accept: String = "*/*",
    val connectTimeoutMs: Long = 10_000,
    val readTimeoutMs: Long = 20_000,
    val retriesPerRoute: Int = 1,
)

/**
 * Fetches subscription bodies with the Happ user agent. Not pinned to the current route:
 * the active Xray proxy is tried first, then a direct connection (and vice versa in DIRECT
 * mode) exactly once per route before failing.
 */
class OkHttpSubscriptionFetcher(
    private val proxyProvider: ProxyEndpointProvider,
    private val config: SubscriptionFetcherConfig = SubscriptionFetcherConfig(),
) : SubscriptionFetcher {

    private val proxiedClient: OkHttpClient = HttpClientFactory.create(
        proxyProvider,
        config.connectTimeoutMs,
        config.readTimeoutMs,
    )

    private val directClient: OkHttpClient = HttpClientFactory.createDirect(
        config.connectTimeoutMs,
        config.readTimeoutMs,
    )

    override suspend fun fetch(subscriptionUrl: String): FetchedSubscriptionResponse =
        withContext(Dispatchers.IO) {
            val hasProxy = proxyProvider.currentEndpoint() != null
            val routes = if (hasProxy) listOf(proxiedClient, directClient) else listOf(directClient)
            var lastFailure: IOException? = null

            for (client in routes) {
                repeat(config.retriesPerRoute + 1) {
                    try {
                        return@withContext execute(client, subscriptionUrl)
                    } catch (failure: IOException) {
                        lastFailure = failure
                    }
                }
            }
            throw SubscriptionError.NetworkFailure(
                hostOnly(subscriptionUrl),
                lastFailure ?: IOException("subscription request failed"),
            )
        }

    private fun execute(client: OkHttpClient, subscriptionUrl: String): FetchedSubscriptionResponse {
        val request = Request.Builder()
            .url(subscriptionUrl)
            .header("User-Agent", config.userAgent)
            .header("Accept", config.accept)
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            val status = response.code
            if (!response.isSuccessful) {
                if (status in RETRYABLE_STATUS) {
                    throw IOException("retryable subscription status $status")
                }
                throw SubscriptionError.HttpStatusFailure(status)
            }
            val headers = buildMap {
                response.headers.names().forEach { name ->
                    put(name.lowercase(), response.header(name).orEmpty())
                }
            }
            return FetchedSubscriptionResponse(
                statusCode = status,
                headers = headers,
                body = response.body.bytes(),
            )
        }
    }

    private fun hostOnly(url: String): String =
        runCatching { URI(url).host }.getOrNull() ?: "unknown-host"

    private companion object {
        val RETRYABLE_STATUS = setOf(408, 429, 500, 502, 503, 504)
    }
}
