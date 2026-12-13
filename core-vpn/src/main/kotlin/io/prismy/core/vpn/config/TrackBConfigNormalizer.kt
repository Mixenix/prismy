package io.prismy.core.vpn.config

import io.prismy.core.vpn.ConfigNormalizer
import io.prismy.core.vpn.Location
import io.prismy.core.vpn.LocationPayload
import io.prismy.core.vpn.NormalizationOptions
import io.prismy.core.vpn.NormalizedXrayConfig
import io.prismy.core.vpn.ProxyEndpoint
import io.prismy.core.vpn.ProxyPorts
import io.prismy.core.vpn.VpnError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Converts a provider profile into a Linux Track B config: local socks/http inbounds on
 * loopback, no TUN, rebinding of provider entry chains and safe force-proxy-all handling.
 */
class TrackBConfigNormalizer(
    private val json: Json = Json { ignoreUnknownKeys = true },
) : ConfigNormalizer {

    override fun normalize(
        location: Location,
        ports: ProxyPorts,
        options: NormalizationOptions,
    ): NormalizedXrayConfig = when (val payload = location.payload) {
        is LocationPayload.XrayJson -> normalizeJson(payload.json, ports, options)
        is LocationPayload.ProxyUri -> normalizeUri(payload.uri, ports)
    }

    private fun normalizeJson(
        raw: String,
        ports: ProxyPorts,
        options: NormalizationOptions,
    ): NormalizedXrayConfig {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrElse {
            throw VpnError.NormalizationFailed("profile is not a JSON object", it)
        }

        val full = runCatching { buildFull(root, raw, ports, options) }
        full.getOrNull()?.let { return it }

        return buildDegraded(root, ports, full.exceptionOrNull())
            ?: throw VpnError.NormalizationFailed("cannot normalize provider profile", full.exceptionOrNull())
    }

    private fun normalizeUri(uri: String, ports: ProxyPorts): NormalizedXrayConfig {
        val outbound = try {
            ProxyUriToXrayConfig.toOutbound(uri)
        } catch (error: Exception) {
            throw VpnError.NormalizationFailed("cannot convert proxy uri", error)
        }
        val root = buildJsonObject {
            put("log", buildJsonObject { put("loglevel", "warning") })
            put("inbounds", buildJsonArray { })
            put(
                "outbounds",
                buildJsonArray {
                    add(outbound)
                    add(freedom("direct"))
                    add(blackhole("block"))
                },
            )
            put(
                "routing",
                buildJsonObject {
                    put("domainStrategy", "AsIs")
                    put("rules", buildJsonArray { })
                },
            )
        }
        return buildFull(root, root.toString(), ports, NormalizationOptions())
    }

    private fun buildFull(
        root: JsonObject,
        raw: String,
        ports: ProxyPorts,
        options: NormalizationOptions,
    ): NormalizedXrayConfig {
        val state = NormalizationState()
        val sourceInbounds = root["inbounds"]?.jsonArray ?: JsonArray(emptyList())
        val entryPresent = sourceInbounds.any { element ->
            (element as? JsonObject)?.tag() == ENTRY_SOCKS
        }
        val inbounds = buildInbounds(sourceInbounds, ports)
        val outbounds = rebuildOutbounds(root["outbounds"], ports, state)
        val routing = buildRouting(root["routing"], options, state)

        val result = buildJsonObject {
            PRESERVED_ROOT_KEYS.forEach { key -> root[key]?.let { put(key, it) } }
            put("inbounds", inbounds)
            put("outbounds", outbounds)
            routing?.let { put("routing", it) }
        }
        return NormalizedXrayConfig(
            json = result.toString(),
            endpoint = ProxyEndpoint(
                socksPort = ports.socks,
                httpPort = ports.http,
                entryPort = if (entryPresent) ports.entry else null,
            ),
            degradedMode = state.degraded,
            warnings = state.warnings,
            requiresGeoAssets = raw.contains("geoip:") || raw.contains("geosite:"),
        )
    }

    private fun buildInbounds(source: JsonArray, ports: ProxyPorts): JsonArray {
        val kept = buildJsonArray {
            source.forEach { element ->
                val inbound = element as? JsonObject
                    ?: throw VpnError.NormalizationFailed("inbound is not an object")
                val protocol = inbound["protocol"]?.jsonPrimitive?.contentOrNull?.lowercase()
                val tag = inbound.tag()
                if (protocol in DROPPED_INBOUND_PROTOCOLS) return@forEach
                if (tag == APP_SOCKS || tag == APP_HTTP) return@forEach
                if (tag == ENTRY_SOCKS) {
                    add(
                        JsonObject(
                            inbound + mapOf(
                                "listen" to JsonPrimitive(LOOPBACK),
                                "port" to JsonPrimitive(ports.entry),
                            ),
                        ),
                    )
                } else {
                    add(inbound)
                }
            }
            add(appSocks(ports.socks))
            add(appHttp(ports.http))
        }
        return kept
    }

    private fun rebuildOutbounds(
        source: JsonElement?,
        ports: ProxyPorts,
        state: NormalizationState,
    ): JsonArray {
        val outbounds = source?.jsonArray
            ?: throw VpnError.NormalizationFailed("profile has no outbounds")
        if (outbounds.isEmpty()) throw VpnError.NormalizationFailed("profile has no outbounds")
        return buildJsonArray {
            outbounds.forEach { element ->
                val outbound = element as? JsonObject
                    ?: throw VpnError.NormalizationFailed("outbound is not an object")
                if (outbound.tag() == ENTRY_IN) {
                    add(rebindEntryIn(outbound, ports, state))
                } else {
                    add(outbound)
                }
            }
        }
    }

    private fun rebindEntryIn(
        outbound: JsonObject,
        ports: ProxyPorts,
        state: NormalizationState,
    ): JsonObject {
        val settings = outbound["settings"]?.jsonObject ?: return outbound
        val servers = settings["servers"]?.jsonArray ?: return outbound
        val first = servers.firstOrNull() as? JsonObject ?: return outbound
        val rebound = JsonObject(
            first + mapOf(
                "address" to JsonPrimitive(LOOPBACK),
                "port" to JsonPrimitive(ports.entry),
            ),
        )
        val updatedServers = JsonArray(listOf(rebound) + servers.drop(1))
        val updatedSettings = JsonObject(settings + ("servers" to updatedServers))
        state.warnings += "rebound ENTRY-IN to local entry port"
        return JsonObject(outbound + ("settings" to updatedSettings))
    }

    private fun buildRouting(
        source: JsonElement?,
        options: NormalizationOptions,
        state: NormalizationState,
    ): JsonObject? {
        val routing = source?.jsonObject ?: return null
        val balancerTags = routing["balancers"]?.jsonArray
            ?.mapNotNull { (it as? JsonObject)?.tag() }
            ?.toSet()
            .orEmpty()

        val keptRules = mutableListOf<JsonElement>()
        var removedDirect = 0
        routing["rules"]?.jsonArray?.forEach { element ->
            val rule = element as? JsonObject
                ?: throw VpnError.NormalizationFailed("routing rule is not an object")
            val balancerTag = rule["balancerTag"]?.jsonPrimitive?.contentOrNull
            if (balancerTag != null && balancerTag !in balancerTags) {
                state.degraded = true
                state.warnings += "dropped rule referencing missing balancer"
                return@forEach
            }
            val outboundTag = rule["outboundTag"]?.jsonPrimitive?.contentOrNull
            if (options.forceProxyAll && outboundTag == DIRECT && !isPrivateDirectRule(rule)) {
                removedDirect++
                return@forEach
            }
            keptRules += rule
        }
        if (removedDirect > 0) {
            state.warnings += "forceProxyAll removed $removedDirect direct rule(s)"
        }

        return JsonObject(routing + ("rules" to JsonArray(keptRules)))
    }

    private fun isPrivateDirectRule(rule: JsonObject): Boolean {
        val domains = rule["domain"]?.jsonArray?.mapNotNull {
            (it as? JsonPrimitive)?.contentOrNull
        }.orEmpty()
        val ips = rule["ip"]?.jsonArray?.mapNotNull {
            (it as? JsonPrimitive)?.contentOrNull
        }.orEmpty()
        if (domains.isEmpty() && ips.isEmpty()) return false
        return domains.all(::isPrivateDomain) && ips.all(::isPrivateIp)
    }

    private fun isPrivateDomain(value: String): Boolean {
        val domain = value.lowercase()
        if (domain == "geosite:private") return true
        val literal = domain.removePrefix("domain:")
        return literal == "localhost" ||
            literal == "local" ||
            literal.endsWith(".local") ||
            literal.endsWith(".localhost")
    }

    private fun isPrivateIp(value: String): Boolean {
        val ip = value.lowercase()
        if (ip == "geoip:private") return true
        if (ip == "::1" || ip == "::1/128") return true
        if (ip.startsWith("fc") || ip.startsWith("fd") || ip.startsWith("fe80")) return true
        val address = ip.substringBefore('/')
        return address.startsWith("10.") ||
            address.startsWith("127.") ||
            address.startsWith("192.168.") ||
            address.startsWith("169.254.") ||
            (
                address.startsWith("172.") &&
                    address.removePrefix("172.").substringBefore('.').toIntOrNull() in 16..31
                )
    }

    private fun buildDegraded(
        root: JsonObject,
        ports: ProxyPorts,
        cause: Throwable?,
    ): NormalizedXrayConfig? {
        val outbounds = root["outbounds"]?.jsonArray ?: return null
        val proxy = outbounds.asSequence()
            .mapNotNull { it as? JsonObject }
            .firstOrNull { outbound ->
                val protocol = outbound["protocol"]?.jsonPrimitive?.contentOrNull
                protocol != null && protocol !in NON_PROXY_PROTOCOLS
            } ?: return null

        val config = buildJsonObject {
            put("log", root["log"] ?: buildJsonObject { put("loglevel", "warning") })
            put(
                "inbounds",
                buildJsonArray {
                    add(appSocks(ports.socks))
                    add(appHttp(ports.http))
                },
            )
            put(
                "outbounds",
                buildJsonArray {
                    add(JsonObject(proxy + ("tag" to JsonPrimitive("proxy"))))
                    add(freedom("direct"))
                    add(blackhole("block"))
                },
            )
            put(
                "routing",
                buildJsonObject {
                    put("domainStrategy", "AsIs")
                    put("rules", buildJsonArray { })
                },
            )
        }
        return NormalizedXrayConfig(
            json = config.toString(),
            endpoint = ProxyEndpoint(socksPort = ports.socks, httpPort = ports.http, entryPort = null),
            degradedMode = true,
            warnings = listOfNotNull(cause?.message?.let { "degraded: $it" }),
        )
    }

    private fun appSocks(port: Int): JsonObject = buildJsonObject {
        put("tag", APP_SOCKS)
        put("protocol", "socks")
        put("listen", LOOPBACK)
        put("port", port)
        put("settings", buildJsonObject { put("udp", true) })
        put("sniffing", sniffing())
    }

    private fun appHttp(port: Int): JsonObject = buildJsonObject {
        put("tag", APP_HTTP)
        put("protocol", "http")
        put("listen", LOOPBACK)
        put("port", port)
        put("sniffing", sniffing())
    }

    private fun sniffing(): JsonObject = buildJsonObject {
        put("enabled", true)
        put("destOverride", buildJsonArray {
            add(JsonPrimitive("http"))
            add(JsonPrimitive("tls"))
            add(JsonPrimitive("quic"))
        })
    }

    private fun freedom(tag: String): JsonObject = buildJsonObject {
        put("tag", tag)
        put("protocol", "freedom")
        put("settings", buildJsonObject { })
    }

    private fun blackhole(tag: String): JsonObject = buildJsonObject {
        put("tag", tag)
        put("protocol", "blackhole")
        put("settings", buildJsonObject { })
    }

    private fun JsonObject.tag(): String? =
        this["tag"]?.jsonPrimitive?.contentOrNull

    private class NormalizationState {
        var degraded: Boolean = false
        val warnings = mutableListOf<String>()
    }

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val ENTRY_SOCKS = "ENTRY-SOCKS"
        const val ENTRY_IN = "ENTRY-IN"
        const val APP_SOCKS = "app-socks"
        const val APP_HTTP = "app-http"
        const val DIRECT = "direct"
        val DROPPED_INBOUND_PROTOCOLS = setOf("mixed", "http", "tun")
        val NON_PROXY_PROTOCOLS = setOf("freedom", "blackhole", "loopback", "dns")
        val PRESERVED_ROOT_KEYS = listOf(
            "log",
            "dns",
            "policy",
            "stats",
            "api",
            "fakedns",
            "observatory",
            "burstObservatory",
        )
    }
}
