package io.prismy.core.vpn.net

import io.prismy.core.vpn.ProxyEndpointProvider
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Builds the single OkHttp client used for provider/music/lyrics traffic. The proxy selector
 * always resolves through the currently running local Xray instance; `Proxy.Type.HTTP` is
 * intentional (SOCKS would leak local DNS resolution).
 */
object HttpClientFactory {

    fun create(
        proxyProvider: ProxyEndpointProvider,
        connectTimeoutMs: Long,
        readTimeoutMs: Long,
    ): OkHttpClient = OkHttpClient.Builder()
        .proxySelector(DynamicProxySelector(proxyProvider))
        .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
        .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
        .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
        .retryOnConnectionFailure(true)
        .build()

    fun createDirect(connectTimeoutMs: Long, readTimeoutMs: Long): OkHttpClient =
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
            .build()

    private class DynamicProxySelector(
        private val proxyProvider: ProxyEndpointProvider,
    ) : ProxySelector() {
        override fun select(uri: URI): List<Proxy> {
            val endpoint = proxyProvider.currentEndpoint() ?: return PROXY_DIRECT
            val address = InetSocketAddress(endpoint.host, endpoint.httpPort)
            return listOf(Proxy(Proxy.Type.HTTP, address))
        }

        override fun connectFailed(uri: URI, sa: SocketAddress, ioe: java.io.IOException) = Unit
    }

    private val PROXY_DIRECT = listOf(Proxy.NO_PROXY)
}
