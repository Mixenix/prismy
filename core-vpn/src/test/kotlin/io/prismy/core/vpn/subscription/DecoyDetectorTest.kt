package io.prismy.core.vpn.subscription

import io.prismy.core.vpn.TestResources
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DecoyDetectorTest {
    @Test
    fun `plain decoy body is detected`() {
        val body = TestResources.read("/happ/vectors/subscription_decoy_plain.txt").toByteArray()

        assertTrue(DecoyDetector.isDecoy(body))
    }

    @Test
    fun `base64 decoy body is detected`() {
        val body = TestResources.read("/happ/vectors/subscription_decoy_base64.txt").toByteArray()

        assertTrue(DecoyDetector.isDecoy(body))
    }

    @Test
    fun `real profile json is not marked as decoy`() {
        val body = TestResources.read("/happ/vectors/subscription_profiles.json").toByteArray()

        assertFalse(DecoyDetector.isDecoy(body))
    }

    @Test
    fun `uri list is not marked as decoy`() {
        val body = TestResources.read("/happ/vectors/subscription_uris.txt").toByteArray()

        assertFalse(DecoyDetector.isDecoy(body))
    }
}
