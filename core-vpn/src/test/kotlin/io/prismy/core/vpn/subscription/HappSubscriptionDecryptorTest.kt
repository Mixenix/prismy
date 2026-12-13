package io.prismy.core.vpn.subscription

import io.prismy.core.vpn.FetchedSubscriptionResponse
import io.prismy.core.vpn.MapKeyRing
import io.prismy.core.vpn.SubscriptionError
import io.prismy.core.vpn.TestResources
import io.prismy.core.vpn.crypto.JcaAesGcmDecryptor
import io.prismy.core.vpn.crypto.JsonKeyRing
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

class HappSubscriptionDecryptorTest {
    @Test
    fun `body without encrypt tag is returned unchanged`() {
        val decryptor = HappSubscriptionDecryptor(JcaAesGcmDecryptor(JsonKeyRing.fromResource()))
        val body = "plain-body".toByteArray()

        val result = decryptor.decrypt(FetchedSubscriptionResponse(200, emptyMap(), body), null)

        assertContentEquals(body, result)
    }

    @Test
    fun `encrypted body with key11 is decrypted`() {
        val vector = TestResources.json("/happ/vectors/aesgcm_key11.json")
        val expected = TestResources.decode(TestResources.text(vector, "plaintextB64"))
        val decryptor = HappSubscriptionDecryptor(JcaAesGcmDecryptor(JsonKeyRing.fromResource()))
        val response = FetchedSubscriptionResponse(
            statusCode = 200,
            headers = mapOf(
                "encrypt-tag" to TestResources.text(vector, "tagB64"),
                "content-type" to "text/plain",
            ),
            body = TestResources.text(vector, "ciphertextB64").toByteArray(),
        )

        val result = decryptor.decrypt(response, "key11")

        assertContentEquals(expected, result)
    }

    @Test
    fun `encrypted body without key id fails`() {
        val vector = TestResources.json("/happ/vectors/aesgcm_key11.json")
        val decryptor = HappSubscriptionDecryptor(JcaAesGcmDecryptor(JsonKeyRing.fromResource()))
        val response = FetchedSubscriptionResponse(
            200,
            mapOf("encrypt-tag" to TestResources.text(vector, "tagB64")),
            TestResources.text(vector, "ciphertextB64").toByteArray(),
        )

        assertFailsWith<SubscriptionError.BodyDecryptionFailed> {
            decryptor.decrypt(response, null)
        }
    }

    @Test
    fun `official key02 body is decrypted with a test keyring`() {
        val vector = TestResources.json("/happ/vectors/aesgcm_key02.json")
        val keyRing = MapKeyRing(
            aes = mapOf("key02" to TestResources.decode(TestResources.text(vector, "keyB64"))),
        )
        val decryptor = HappSubscriptionDecryptor(JcaAesGcmDecryptor(keyRing))
        val response = FetchedSubscriptionResponse(
            200,
            mapOf("encrypt-tag" to TestResources.text(vector, "tagB64")),
            TestResources.text(vector, "ciphertextB64").toByteArray(),
        )

        val result = decryptor.decrypt(response, "key02")

        assertContentEquals(TestResources.decode(TestResources.text(vector, "plaintextB64")), result)
    }
}
