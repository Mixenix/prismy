package io.prismy.core.vpn.config

import io.prismy.core.vpn.Location
import io.prismy.core.vpn.LocationPayload
import io.prismy.core.vpn.NormalizationOptions
import io.prismy.core.vpn.ProxyPorts
import io.prismy.core.vpn.TestResources
import io.prismy.core.vpn.VpnError
import io.prismy.core.vpn.subscription.HappSubscriptionParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfigNormalizerTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val parser = HappSubscriptionParser()
    private val normalizer = TrackBConfigNormalizer()
    private val ports = ProxyPorts(18080, 18081, 18082)

    private fun locations(): List<Location> = parser
        .parse(TestResources.read("/happ/vectors/subscription_profiles.json").toByteArray(), emptyMap())
        .locations

    private fun normalized(options: NormalizationOptions = NormalizationOptions()): JsonObject {
        val result = normalizer.normalize(locations().first(), ports, options)
        return json.parseToJsonElement(result.json).jsonObject
    }

    private fun JsonObject.array(name: String): JsonArray =
        requireNotNull(this[name]) { "Missing $name" }.jsonArray

    private fun JsonObject.objectArray(name: String): List<JsonObject> =
        array(name).map { it.jsonObject }

    private fun List<JsonObject>.byTag(tag: String): JsonObject =
        first { it["tag"]?.jsonPrimitive?.content == tag }

    @Test
    fun `removes happ remarks and provider local inbounds`() {
        val config = normalized()
        val inbounds = config.objectArray("inbounds")
        val tags = inbounds.map { it["tag"]!!.jsonPrimitive.content }

        assertNull(config["remarks"])
        assertEquals(listOf("ENTRY-SOCKS", "app-socks", "app-http"), tags)

        val entrySocks = inbounds.byTag("ENTRY-SOCKS")
        assertEquals("127.0.0.1", entrySocks["listen"]!!.jsonPrimitive.content)
        assertEquals(ports.entry, entrySocks["port"]!!.jsonPrimitive.int)
        assertEquals(
            "entry-pass",
            entrySocks["settings"]!!.jsonObject["users"]!!.jsonArray[0]
                .jsonObject["pass"]!!.jsonPrimitive.content,
        )

        val appSocks = inbounds.byTag("app-socks")
        assertEquals("socks", appSocks["protocol"]!!.jsonPrimitive.content)
        assertEquals(ports.socks, appSocks["port"]!!.jsonPrimitive.int)
        assertTrue(appSocks["settings"]!!.jsonObject["udp"]!!.jsonPrimitive.content.toBoolean())

        val appHttp = inbounds.byTag("app-http")
        assertEquals("http", appHttp["protocol"]!!.jsonPrimitive.content)
        assertEquals(ports.http, appHttp["port"]!!.jsonPrimitive.int)
    }

    @Test
    fun `rebinds entry-in outbound to local entry port and keeps users`() {
        val config = normalized()
        val entryIn = config.objectArray("outbounds").byTag("ENTRY-IN")
        val server = entryIn["settings"]!!.jsonObject["servers"]!!.jsonArray[0].jsonObject

        assertEquals("127.0.0.1", server["address"]!!.jsonPrimitive.content)
        assertEquals(ports.entry, server["port"]!!.jsonPrimitive.int)
        assertEquals(
            "entry",
            server["users"]!!.jsonArray[0].jsonObject["user"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `keeps balancers block and private rules but removes non-private direct rules`() {
        val config = normalized(NormalizationOptions(forceProxyAll = true))
        val routing = config["routing"]!!.jsonObject
        val rules = routing.array("rules").map { it.jsonObject }
        val domains = rules.flatMap { rule ->
            rule["domain"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
        }
        val ips = rules.flatMap { rule ->
            rule["ip"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
        }

        assertTrue(rules.any { it["outboundTag"]?.jsonPrimitive?.content == "block" })
        assertTrue(ips.contains("::/0"))
        assertTrue(domains.contains("geosite:private"))
        assertTrue(ips.contains("geoip:private"))
        assertTrue(domains.none { it == "geosite:category-ru" })
        assertTrue(ips.none { it == "geoip:ru" })
        assertTrue(domains.any { it == "domain:provider.test" })

        val balancers = routing.array("balancers").map { it.jsonObject["tag"]!!.jsonPrimitive.content }
        assertEquals(listOf("PROXY-BAL", "01-FALLBACK", "02-FALLBACK"), balancers)
        assertTrue(rules.any { it["balancerTag"]?.jsonPrimitive?.content == "PROXY-BAL" })
    }

    @Test
    fun `force proxy all disabled preserves provider direct rules`() {
        val config = normalized(NormalizationOptions(forceProxyAll = false))
        val rules = config["routing"]!!.jsonObject.array("rules").map { it.jsonObject }
        val domains = rules.flatMap { rule ->
            rule["domain"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
        }

        assertTrue(domains.contains("geosite:category-ru"))
        assertTrue(domains.contains("domain:yandex.test"))
    }

    @Test
    fun `endpoint entry port is null for uri locations`() {
        val vless = "vless://00000000-0000-0000-0000-000000000000@198.51.100.10:443" +
            "?encryption=none&security=tls&sni=server.test&type=tcp#Node"
        val location = Location("loc-1", "Node", LocationPayload.ProxyUri(vless))

        val config = normalizer.normalize(location, ports)
        val root = json.parseToJsonElement(config.json).jsonObject
        val outbounds = root.objectArray("outbounds")

        assertNull(config.endpoint.entryPort)
        assertEquals("vless", outbounds[0]["protocol"]!!.jsonPrimitive.content)
        assertEquals(2, root.array("inbounds").size)
        assertTrue(!config.requiresGeoAssets)
    }

    @Test
    fun `missing balancers degrade routing without failing`() {
        val profile = json.parseToJsonElement(
            TestResources.read("/happ/vectors/subscription_profiles.json"),
        ).jsonArray[0].jsonObject
        val routing = buildJsonObject {
            profile["routing"]!!.jsonObject.forEach { (key, value) ->
                if (key == "balancers") put("balancers", JsonArray(emptyList())) else put(key, value)
            }
        }
        val broken = buildJsonObject {
            profile.forEach { (key, value) ->
                if (key == "routing") put("routing", routing) else put(key, value)
            }
        }
        val location = Location("loc-1", "Broken", LocationPayload.XrayJson(broken.toString()))

        val config = normalizer.normalize(location, ports)
        val root = json.parseToJsonElement(config.json).jsonObject
        val rules = root["routing"]!!.jsonObject.array("rules").map { it.jsonObject }

        assertTrue(config.degradedMode)
        assertTrue(rules.none { it.containsKey("balancerTag") })
    }

    @Test
    fun `invalid profile fails with normalization error`() {
        val location = Location("loc-1", "Invalid", LocationPayload.XrayJson("{}"))

        assertFailsWith<VpnError.NormalizationFailed> {
            normalizer.normalize(location, ports)
        }
    }

    @Test
    fun `geo assets requirement is detected from provider rules`() {
        val result = normalizer.normalize(locations().first(), ports)

        assertTrue(result.requiresGeoAssets)
        assertNotNull(result.endpoint.entryPort)
    }
}
