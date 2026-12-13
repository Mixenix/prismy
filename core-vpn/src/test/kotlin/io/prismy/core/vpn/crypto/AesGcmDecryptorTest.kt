package io.prismy.core.vpn.crypto

import io.prismy.core.vpn.SubscriptionError
import io.prismy.core.vpn.MapKeyRing
import io.prismy.core.vpn.TestResources
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

class AesGcmDecryptorTest {
    private val productionKeyRing = JsonKeyRing.fromResource("/happ/keyring.json")

    private fun keyTestRing(keyId: String, key: ByteArray) = MapKeyRing(
        aes = mapOf(keyId to key, "key11" to requireNotNull(productionKeyRing.aesGcmKey("key11"))),
    )

    @Test
    fun `decrypts official public key02 vector`() {
        val vector = TestResources.json("/happ/vectors/aesgcm_key02.json")
        val keyRing = keyTestRing("key02", TestResources.decode(TestResources.text(vector, "keyB64")))
        val decryptor = JcaAesGcmDecryptor(keyRing)

        val plaintext = decryptor.decrypt(
            cipherText = TestResources.decode(TestResources.text(vector, "ciphertextB64")),
            tag = TestResources.decode(TestResources.text(vector, "tagB64")),
            keyId = "key02",
        )

        assertContentEquals(TestResources.decode(TestResources.text(vector, "plaintextB64")), plaintext)
    }

    @Test
    fun `decrypts key11 vector from the reference keyring`() {
        val vector = TestResources.json("/happ/vectors/aesgcm_key11.json")
        val decryptor = JcaAesGcmDecryptor(productionKeyRing)

        val plaintext = decryptor.decrypt(
            cipherText = TestResources.decode(TestResources.text(vector, "ciphertextB64")),
            tag = TestResources.decode(TestResources.text(vector, "tagB64")),
            keyId = "key11",
        )

        assertContentEquals(TestResources.decode(TestResources.text(vector, "plaintextB64")), plaintext)
    }

    @Test
    fun `tampered tag is rejected as body decryption failure`() {
        val vector = TestResources.json("/happ/vectors/aesgcm_key11.json")
        val decryptor = JcaAesGcmDecryptor(productionKeyRing)

        assertFailsWith<SubscriptionError.BodyDecryptionFailed> {
            decryptor.decrypt(
                cipherText = TestResources.decode(TestResources.text(vector, "ciphertextB64")),
                tag = TestResources.decode(TestResources.text(vector, "tamperedTagB64")),
                keyId = "key11",
            )
        }
    }

    @Test
    fun `unknown key id is rejected`() {
        val vector = TestResources.json("/happ/vectors/aesgcm_key11.json")
        val decryptor = JcaAesGcmDecryptor(productionKeyRing)

        assertFailsWith<SubscriptionError.BodyDecryptionFailed> {
            decryptor.decrypt(
                cipherText = TestResources.decode(TestResources.text(vector, "ciphertextB64")),
                tag = TestResources.decode(TestResources.text(vector, "tagB64")),
                keyId = "key99",
            )
        }
    }
}
