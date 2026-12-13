package io.prismy.core.vpn.crypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JsonKeyRingTest {
    @Test
    fun `loads bundled v1 keyring lazily`() {
        val keyRing = JsonKeyRing.fromResource("/happ/keyring.json")

        val crypt5 = keyRing.crypt5PrivateKeyDer("vdfzfoff")
        val aes = keyRing.aesGcmKey("key11")

        assertNotNull(crypt5)
        assertTrue(crypt5.isNotEmpty())
        assertNotNull(aes)
        assertEquals(16, aes.size)
        assertNull(keyRing.crypt5PrivateKeyDer("unknown1"))
        assertNull(keyRing.aesGcmKey("key99"))
        assertNull(keyRing.legacyRsaKeyDer(io.prismy.core.vpn.CryptVersion.CRYPT))
    }

    @Test
    fun `parses a custom keyring json`() {
        val json = """
            {
              "version": 1,
              "crypt5": { "marker01": "AAEC" },
              "legacyRsa": [],
              "aesGcm": { "key42": "MDEyMzQ1Njc4OWFiY2RlZg==" }
            }
        """.trimIndent()

        val keyRing = JsonKeyRing.fromJson(json)

        assertEquals(3, keyRing.crypt5PrivateKeyDer("marker01")?.size)
        assertEquals(16, keyRing.aesGcmKey("key42")?.size)
    }
}
