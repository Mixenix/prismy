package io.prismy.core.vpn.subscription

import io.prismy.core.vpn.LocationPayload
import io.prismy.core.vpn.SubscriptionError
import io.prismy.core.vpn.TestResources
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

class HappSubscriptionParserTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-13T12:00:00Z"), ZoneOffset.UTC)
    private val parser = HappSubscriptionParser(clock)

    private val headers = mapOf(
        "profile-title" to "base64:" + base64("Provider Title"),
        "announce" to "base64:" + base64("Announce text"),
        "profile-update-interval" to "12",
        "support-url" to "https://support.invalid",
        "providerid" to "provider-1",
        "subscription-userinfo" to "upload=10; download=20; total=100; expire=1700000000",
    )

    private fun base64(value: String): String =
        Base64.getEncoder().encodeToString(value.toByteArray())

    @Test
    fun `parses happ json profiles and metadata`() {
        val body = TestResources.read("/happ/vectors/subscription_profiles.json").toByteArray()

        val subscription = parser.parse(body, headers)

        assertEquals("Provider Title", subscription.metadata.title)
        assertEquals("Announce text", subscription.metadata.announce)
        assertEquals(12, subscription.metadata.updateIntervalHours)
        assertEquals("https://support.invalid", subscription.metadata.supportUrl)
        assertEquals("provider-1", subscription.metadata.providerId)
        assertEquals(10, subscription.metadata.userInfo?.uploadBytes)
        assertEquals(20, subscription.metadata.userInfo?.downloadBytes)
        assertEquals(100, subscription.metadata.userInfo?.totalBytes)
        assertEquals(1_700_000_000, subscription.metadata.userInfo?.expireEpochSeconds)
        assertEquals(clock.instant(), subscription.metadata.fetchedAt)

        assertEquals(2, subscription.locations.size)
        assertEquals("loc-1", subscription.locations[0].id)
        assertEquals("Test Germany", subscription.locations[0].remarks)
        assertIs<LocationPayload.XrayJson>(subscription.locations[0].payload)
        assertEquals("loc-2", subscription.locations[1].id)
        assertEquals("Test USA", subscription.locations[1].remarks)
    }

    @Test
    fun `parses plain uri list and derives remarks from fragments`() {
        val body = TestResources.read("/happ/vectors/subscription_uris.txt").toByteArray()

        val subscription = parser.parse(body, emptyMap())

        assertEquals(2, subscription.locations.size)
        assertEquals("Test URI One", subscription.locations[0].remarks)
        assertEquals("Test URI Two", subscription.locations[1].remarks)
        assertIs<LocationPayload.ProxyUri>(subscription.locations[0].payload)
        assertNull(subscription.metadata.title)
    }

    @Test
    fun `parses base64 encoded uri list`() {
        val text = TestResources.read("/happ/vectors/subscription_uris.txt")
        val encoded = Base64.getEncoder().encodeToString(text.toByteArray())

        val subscription = parser.parse(encoded.toByteArray(), emptyMap())

        assertEquals(2, subscription.locations.size)
    }

    @Test
    fun `malformed json fails with parse error`() {
        assertFailsWith<SubscriptionError.ParseFailed> {
            parser.parse("{{{not json".toByteArray(), emptyMap())
        }
    }

    @Test
    fun `empty body fails with parse error`() {
        assertFailsWith<SubscriptionError.ParseFailed> {
            parser.parse(ByteArray(0), emptyMap())
        }
    }
}
