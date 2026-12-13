package io.prismy.core.vpn.importing

import io.prismy.core.vpn.CryptVersion
import io.prismy.core.vpn.ImportError
import io.prismy.core.vpn.ImportedLink
import io.prismy.core.vpn.TestResources
import io.prismy.core.vpn.crypto.JcaCrypt5Cipher
import io.prismy.core.vpn.crypto.JsonKeyRing
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class DefaultLinkImporterTest {
    private val importer = DefaultLinkImporter(JcaCrypt5Cipher(JsonKeyRing.fromResource()))

    private val saltVector = TestResources.json("/happ/vectors/crypt5_salted.json")
    private val saltPayload = TestResources.text(saltVector, "payload")
    private val expectedUrl = TestResources.text(saltVector, "expectedUrl")

    private fun base64(value: String): String =
        Base64.getEncoder().encodeToString(value.toByteArray())

    @Test
    fun `imports crypt5 link`() {
        val result = importer.import("happ://crypt5/$saltPayload")

        assertEquals(ImportedLink.SubscriptionUrl(expectedUrl), result)
    }

    @Test
    fun `legacy crypt versions are detected but unsupported in v1`() {
        val error = assertFailsWith<ImportError.UnsupportedCryptVersion> {
            importer.import("happ://crypt4/AAAA")
        }
        assertEquals(CryptVersion.CRYPT4, error.version)

        val cryptError = assertFailsWith<ImportError.UnsupportedCryptVersion> {
            importer.import("happ://crypt/AAAA")
        }
        assertEquals(CryptVersion.CRYPT, cryptError.version)
    }

    @Test
    fun `imports add wrapper with a subscription url`() {
        val result = importer.import("happ://add/" + base64("https://subscription.invalid/value"))

        assertEquals(ImportedLink.SubscriptionUrl("https://subscription.invalid/value"), result)
    }

    @Test
    fun `imports nested add wrapper`() {
        val inner = base64("https://subscription.invalid/nested")
        val outer = base64(inner)

        val result = importer.import("happ://add/$outer")

        assertEquals(ImportedLink.SubscriptionUrl("https://subscription.invalid/nested"), result)
    }

    @Test
    fun `extracts and decodes url encoded wrapper`() {
        val encoded = URLEncoder.encode("happ://crypt5/$saltPayload", StandardCharsets.UTF_8)
        val input = "https://redirect.invalid/?target=$encoded"

        val result = importer.import(input)

        assertEquals(ImportedLink.SubscriptionUrl(expectedUrl), result)
    }

    @Test
    fun `passes through direct https subscription url`() {
        val result = importer.import("https://subscription.invalid/direct?key=key11")

        assertEquals(ImportedLink.SubscriptionUrl("https://subscription.invalid/direct?key=key11"), result)
    }

    @Test
    fun `imports single proxy uri`() {
        val uri = "vless://00000000-0000-0000-0000-000000000000@198.51.100.10:443?security=tls#Node"

        val result = importer.import(uri)

        val proxyUris = assertIs<ImportedLink.ProxyUris>(result)
        assertEquals(listOf(uri), proxyUris.uris)
    }

    @Test
    fun `imports plain list of proxy uris`() {
        val text = TestResources.read("/happ/vectors/subscription_uris.txt")

        val result = importer.import(text)

        val proxyUris = assertIs<ImportedLink.ProxyUris>(result)
        assertEquals(2, proxyUris.uris.size)
    }

    @Test
    fun `imports base64 encoded list of proxy uris`() {
        val text = TestResources.read("/happ/vectors/subscription_uris.txt")
        val encoded = Base64.getEncoder().encodeToString(text.toByteArray())

        val result = importer.import(encoded)

        val proxyUris = assertIs<ImportedLink.ProxyUris>(result)
        assertEquals(2, proxyUris.uris.size)
    }

    @Test
    fun `blank input is rejected`() {
        assertFailsWith<ImportError.BlankInput> { importer.import("  \n ") }
    }

    @Test
    fun `garbage input is rejected`() {
        assertFailsWith<ImportError.UnsupportedInput> { importer.import("definitely not a link") }
    }
}
