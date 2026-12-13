package io.prismy.core.vpn

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import java.time.Instant

class ProxyPortsTest {
    @Test
    fun `ports must be distinct`() {
        assertFailsWith<IllegalArgumentException> { ProxyPorts(1080, 1080, 1081) }
    }

    @Test
    fun `endpoint addresses use loopback`() {
        val endpoint = ProxyPorts(1080, 1081, 1082).toEndpoint()
        assertEquals("http://127.0.0.1:1081", endpoint.httpProxyAddress)
        assertEquals("socks5://127.0.0.1:1080", endpoint.socksProxyAddress)
    }
}

class RedactionTest {
    @Test
    fun `location toString never exposes provider payload`() {
        val secret = "vless://00000000-0000-0000-0000-000000000000@hidden.example:443"
        val location = Location(
            id = "loc-1",
            remarks = "Example",
            payload = LocationPayload.ProxyUri(secret),
        )

        val rendered = location.toString()

        assertFalse(rendered.contains("00000000"))
        assertFalse(rendered.contains("hidden.example"))
        assertTrue(rendered.contains("loc-1"))
    }

    @Test
    fun `normalized config toString hides raw json`() {
        val config = NormalizedXrayConfig(
            json = """{"outbounds":[{"settings":{"vnext":[{"address":"secret.example"}]}}]}""",
            endpoint = ProxyPorts(1080, 1081, 1082).toEndpoint(),
            degradedMode = false,
        )

        assertFalse(config.toString().contains("secret.example"))
    }
}

class SubscriptionUserInfoTest {
    @Test
    fun `used and remaining bytes are computed when known`() {
        val info = SubscriptionUserInfo(
            uploadBytes = 100,
            downloadBytes = 250,
            totalBytes = 1_000,
        )

        assertEquals(350, info.usedBytes)
        assertEquals(650, info.remainingBytes)
    }

    @Test
    fun `remaining bytes are null when total is absent`() {
        val info = SubscriptionUserInfo(uploadBytes = 1, downloadBytes = 2)

        assertEquals(3, info.usedBytes)
        assertEquals(null, info.remainingBytes)
    }

    @Test
    fun `stored subscription toString does not expose the body`() {
        val stored = StoredSubscription("sensitive-body".toByteArray(), Instant.EPOCH)

        assertFalse(stored.toString().contains("sensitive-body"))
    }
}
