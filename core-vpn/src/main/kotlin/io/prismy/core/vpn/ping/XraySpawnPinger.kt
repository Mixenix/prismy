package io.prismy.core.vpn.ping

import io.prismy.core.vpn.ConfigNormalizer
import io.prismy.core.vpn.Location
import io.prismy.core.vpn.LocationPing
import io.prismy.core.vpn.LocationPinger
import io.prismy.core.vpn.NormalizationOptions
import io.prismy.core.vpn.PortAllocator
import io.prismy.core.vpn.XrayInstallation
import io.prismy.core.vpn.runtime.DefaultXrayProcessManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * Measures location latency by starting a short-lived xray instance per location, waiting for
 * TCP readiness and only then timing the `generate_204` HTTP request. Port allocation and
 * process start are serialized so parallel pings cannot fight over the same ephemeral port.
 */
class XraySpawnPinger(
    private val normalizer: ConfigNormalizer,
    private val installation: XrayInstallation,
    private val portAllocator: PortAllocator,
    private val options: NormalizationOptions = NormalizationOptions(),
    private val maxConcurrency: Int = 4,
    private val probeTimeoutMs: Long = 5_000,
) : LocationPinger {

    override suspend fun ping(locations: List<Location>): List<LocationPing> = coroutineScope {
        val semaphore = Semaphore(maxConcurrency)
        locations.map { location ->
            async(Dispatchers.IO) {
                semaphore.withPermit { pingOne(location) }
            }
        }.awaitAll()
    }

    private suspend fun pingOne(location: Location): LocationPing {
        val started = startMutex.withLock {
            runCatching {
                val ports = portAllocator.allocate()
                val config = normalizer.normalize(location, ports, options)
                val manager = DefaultXrayProcessManager(
                    installation = installation,
                    installShutdownHook = false,
                )
                manager to manager.start(config)
            }.getOrNull()
        } ?: return LocationPing(location.id, null, reachable = false, failure = "xray start failed")

        val (manager, endpoint) = started
        return try {
            val client = OkHttpClient.Builder()
                .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(endpoint.host, endpoint.httpPort)))
                .connectTimeout(probeTimeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(probeTimeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(probeTimeoutMs * 2, TimeUnit.MILLISECONDS)
                .build()
            val began = System.nanoTime()
            val response = client.newCall(
                Request.Builder().url(PROBE_URL).get().build(),
            ).execute()
            response.use {
                val latency = (System.nanoTime() - began) / 1_000_000
                LocationPing(
                    locationId = location.id,
                    latencyMs = latency,
                    reachable = response.code in 200..299,
                    failure = if (response.code in 200..299) null else "http ${response.code}",
                )
            }
        } catch (error: Exception) {
            LocationPing(location.id, null, reachable = false, failure = error::class.simpleName)
        } finally {
            manager.stop()
        }
    }

    private companion object {
        const val PROBE_URL = "https://www.gstatic.com/generate_204"
        val startMutex = Mutex()
    }
}
