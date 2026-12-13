package io.prismy.core.vpn

import kotlinx.coroutines.flow.StateFlow
import java.nio.file.Path

enum class CryptVersion(val scheme: String) {
    CRYPT("crypt"),
    CRYPT2("crypt2"),
    CRYPT3("crypt3"),
    CRYPT4("crypt4"),
    CRYPT5("crypt5"),
}

interface KeyRing {
    fun crypt5PrivateKeyDer(marker: String): ByteArray?

    fun legacyRsaKeyDer(version: CryptVersion): ByteArray?

    fun aesGcmKey(keyId: String): ByteArray?
}

interface Crypt5Cipher {
    /**
     * Decrypts the payload of a `happ://crypt5/<payload>` link and returns the subscription URL.
     */
    fun decrypt(payload: String): String
}

interface LegacyRsaCipher {
    fun decrypt(version: CryptVersion, payload: String): String
}

interface AesGcmDecryptor {
    fun decrypt(cipherText: ByteArray, tag: ByteArray, keyId: String): ByteArray
}

interface LinkImporter {
    fun import(rawInput: String): ImportedLink
}

class FetchedSubscriptionResponse(
    val statusCode: Int,
    val headers: Map<String, String>,
    val body: ByteArray,
) {
    fun header(name: String): String? = headers[name.lowercase()]

    override fun toString(): String =
        "FetchedSubscriptionResponse(status=$statusCode, bytes=${body.size})"
}

interface SubscriptionFetcher {
    suspend fun fetch(subscriptionUrl: String): FetchedSubscriptionResponse
}

interface SubscriptionDecryptor {
    fun decrypt(response: FetchedSubscriptionResponse, keyId: String?): ByteArray
}

interface SubscriptionParser {
    fun parse(body: ByteArray, headers: Map<String, String>): Subscription
}

interface SubscriptionCache {
    suspend fun load(): StoredSubscription?
    suspend fun save(stored: StoredSubscription)
    suspend fun clear()
}

interface SubscriptionService {
    val current: StateFlow<Subscription?>

    suspend fun importLink(rawInput: String): Subscription

    suspend fun refresh(): Subscription

    suspend fun loadCached(): Subscription?
}

interface PortAllocator {
    fun allocate(): ProxyPorts
}

interface ConfigNormalizer {
    fun normalize(
        location: Location,
        ports: ProxyPorts,
        options: NormalizationOptions = NormalizationOptions(),
    ): NormalizedXrayConfig
}

interface XrayInstallation {
    val binary: Path
    val assetDirectory: Path?

    fun missingAssets(required: Set<GeoAsset>): Set<GeoAsset>
}

interface XrayProcessManager {
    val state: StateFlow<XrayProcessState>

    suspend fun start(config: NormalizedXrayConfig): ProxyEndpoint

    suspend fun stop()

    suspend fun restart(config: NormalizedXrayConfig): ProxyEndpoint
}

interface LocationPinger {
    suspend fun ping(locations: List<Location>): List<LocationPing>
}

fun interface ProxyEndpointProvider {
    fun currentEndpoint(): ProxyEndpoint?
}

interface VpnController {
    val state: StateFlow<VpnState>
    val locations: StateFlow<List<Location>>
    val subscription: StateFlow<Subscription?>

    suspend fun importLink(rawInput: String): Subscription

    suspend fun refreshSubscription(): Subscription

    suspend fun connect(locationId: String)

    suspend fun useDirectMode()

    suspend fun disconnect()

    suspend fun pingLocations(): List<LocationPing>
}
