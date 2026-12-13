package io.prismy.core.vpn.crypto

import io.prismy.core.vpn.AesGcmDecryptor
import io.prismy.core.vpn.KeyRing
import io.prismy.core.vpn.SubscriptionError
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class JcaAesGcmDecryptor(
    private val keyRing: KeyRing,
) : AesGcmDecryptor {

    override fun decrypt(cipherText: ByteArray, tag: ByteArray, keyId: String): ByteArray {
        val key = keyRing.aesGcmKey(keyId)
            ?: throw SubscriptionError.BodyDecryptionFailed()
        if (key.size != KEY_SIZE || tag.size != TAG_SIZE) {
            throw SubscriptionError.BodyDecryptionFailed()
        }
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(TAG_BITS, IV),
            )
            cipher.doFinal(cipherText + tag)
        } catch (error: GeneralSecurityException) {
            throw SubscriptionError.BodyDecryptionFailed(error)
        }
    }

    companion object {
        val IV: ByteArray = "kkkkkkkkkkkk".toByteArray(Charsets.US_ASCII)
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_SIZE = 16
        private const val TAG_SIZE = 16
        private const val TAG_BITS = 128
    }
}
