package io.prismy.core.vpn

import java.time.Instant

/**
 * Local proxy listeners owned by the embedded Xray instance.
 * Only [httpPort] is configured for OkHttp; [socksPort] is a fallback and [entryPort] backs
 * provider chains that use `dialerProxy` / `via-entry` outbounds.
 */
data class ProxyEndpoint(
    val host: String = "127.0.0.1",
    val socksPort: Int,
    val httpPort: Int,
    val entryPort: Int? = null,
) {
    val httpProxyAddress: String get() = "http://$host:$httpPort"

    val socksProxyAddress: String get() = "socks5://$host:$socksPort"
}

data class ProxyPorts(
    val socks: Int,
    val http: Int,
    val entry: Int,
) {
    init {
        require(socks in 1..65535 && http in 1..65535 && entry in 1..65535) {
            "Proxy ports must be valid TCP ports"
        }
        require(setOf(socks, http, entry).size == 3) { "Proxy ports must be distinct" }
    }

    fun toEndpoint(host: String = "127.0.0.1", includeEntry: Boolean = true) =
        ProxyEndpoint(host, socks, http, if (includeEntry) entry else null)
}

sealed interface VpnMode {
    data object Direct : VpnMode
    data class Proxied(val locationId: String) : VpnMode
}

sealed interface VpnState {
    data object Stopped : VpnState
    data object Direct : VpnState
    data class Starting(val location: Location) : VpnState
    data class Running(
        val location: Location,
        val endpoint: ProxyEndpoint,
        val degradedMode: Boolean,
    ) : VpnState

    data class Stopping(val previous: VpnState) : VpnState
    data class Failed(val location: Location?, val error: VpnError) : VpnState
}

sealed interface LocationPayload {
    data class XrayJson(val json: String) : LocationPayload {
        override fun toString(): String = "XrayJson(<redacted>)"
    }

    data class ProxyUri(val uri: String) : LocationPayload {
        override fun toString(): String = "ProxyUri(<redacted>)"
    }
}

/**
 * One selectable exit location. The payload carries provider credentials, therefore it is
 * redacted from [toString] and must never be logged.
 */
data class Location(
    val id: String,
    val remarks: String,
    val payload: LocationPayload,
    val countryHint: String? = null,
    val lastPingMs: Long? = null,
) {
    override fun toString(): String =
        "Location(id=$id, remarks=$remarks, countryHint=$countryHint, lastPingMs=$lastPingMs)"
}

enum class GeoAsset {
    GEOIP,
    GEOSITE,
    ;

    val fileName: String
        get() = when (this) {
            GEOIP -> "geoip.dat"
            GEOSITE -> "geosite.dat"
        }
}

data class NormalizationOptions(
    val forceProxyAll: Boolean = true,
    val geoAssetsAvailable: Boolean = true,
)

class NormalizedXrayConfig(
    val json: String,
    val endpoint: ProxyEndpoint,
    val degradedMode: Boolean,
    val warnings: List<String> = emptyList(),
    val requiresGeoAssets: Boolean = false,
) {
    override fun toString(): String =
        "NormalizedXrayConfig(endpoint=$endpoint, degradedMode=$degradedMode, warnings=$warnings)"
}

data class XrayProcessState(
    val running: Boolean = false,
    val pid: Long? = null,
    val endpoint: ProxyEndpoint? = null,
)

data class LocationPing(
    val locationId: String,
    val latencyMs: Long?,
    val reachable: Boolean,
    val failure: String? = null,
)

data class SubscriptionUserInfo(
    val uploadBytes: Long? = null,
    val downloadBytes: Long? = null,
    val totalBytes: Long? = null,
    val expireEpochSeconds: Long? = null,
) {
    val usedBytes: Long?
        get() {
            val upload = uploadBytes ?: return null
            val download = downloadBytes ?: return null
            return upload + download
        }

    val remainingBytes: Long?
        get() {
            val total = totalBytes ?: return null
            val used = usedBytes ?: return null
            return (total - used).coerceAtLeast(0)
        }
}

data class SubscriptionMetadata(
    val title: String? = null,
    val announce: String? = null,
    val updateIntervalHours: Int? = null,
    val supportUrl: String? = null,
    val providerId: String? = null,
    val userInfo: SubscriptionUserInfo? = null,
    val fetchedAt: Instant,
)

data class Subscription(
    val metadata: SubscriptionMetadata,
    val locations: List<Location>,
) {
    override fun toString(): String =
        "Subscription(title=${metadata.title}, locations=${locations.size}, fetchedAt=${metadata.fetchedAt})"
}

class StoredSubscription(
    val rawBody: ByteArray,
    val fetchedAt: Instant,
    val headers: Map<String, String> = emptyMap(),
    val sourceUrl: String? = null,
) {
    override fun toString(): String =
        "StoredSubscription(bytes=${rawBody.size}, fetchedAt=$fetchedAt, headers=${headers.size})"
}

sealed interface ImportedLink {
    data class SubscriptionUrl(val url: String) : ImportedLink {
        override fun toString(): String = "SubscriptionUrl(<redacted>)"
    }

    data class ProxyUris(val uris: List<String>) : ImportedLink {
        override fun toString(): String = "ProxyUris(count=${uris.size})"
    }

    data class InlineConfig(val payload: String) : ImportedLink {
        override fun toString(): String = "InlineConfig(<redacted>)"
    }
}
