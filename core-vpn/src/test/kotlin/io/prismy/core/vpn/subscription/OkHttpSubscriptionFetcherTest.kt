package io.prismy.core.vpn.subscription

import kotlinx.coroutines.test.runTest

import io.prismy.core.vpn.ProxyEndpoint
import io.prismy.core.vpn.SubscriptionError
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.net.URI
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class OkHttpSubscriptionFetcherTest {
    private lateinit var server: MockWebServer

    @BeforeTest
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @AfterTest
    fun tearDown() {
        server.shutdown()
    }

    private fun fetcher(provider: () -> ProxyEndpoint? = { null }) =
        OkHttpSubscriptionFetcher(
            proxyProvider = { provider() },
            config = SubscriptionFetcherConfig(
                connectTimeoutMs = 500,
                readTimeoutMs = 2_000,
                retriesPerRoute = 1,
            ),
        )

    @Test
    fun `sends happ user agent and accept header`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("body"))

        fetcher().fetch(server.url("/sub").toString())

        val request = server.takeRequest()
        assertEquals("Happ/4.6.0", request.getHeader("User-Agent"))
        assertEquals("*/*", request.getHeader("Accept"))
    }

    @Test
    fun `retries retryable status once`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        val response = fetcher().fetch(server.url("/sub").toString())

        assertEquals(200, response.statusCode)
        assertEquals("ok", String(response.body))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `non retryable status fails immediately`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))

        assertFailsWith<SubscriptionError.HttpStatusFailure> {
            fetcher().fetch(server.url("/sub").toString())
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `dead proxy falls back to direct route`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("direct"))
        val deadProxy = ProxyEndpoint(socksPort = 1, httpPort = 1, entryPort = null)

        val response = fetcher { deadProxy }.fetch(server.url("/sub").toString())

        assertEquals("direct", String(response.body))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `network failure is wrapped without leaking url path`() = runTest {
        val url = server.url("/secret-subscription-path").toString()
        server.shutdown()

        val error = assertFailsWith<SubscriptionError.NetworkFailure> {
            fetcher().fetch(url)
        }

        assertEquals(URI(url).host, error.host)
        assertFalse(error.host.contains("secret"))
    }
}
