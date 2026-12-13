package io.prismy.core.vpn.subscription

import io.prismy.core.vpn.AesGcmDecryptor
import io.prismy.core.vpn.FetchedSubscriptionResponse
import io.prismy.core.vpn.SubscriptionDecryptor
import io.prismy.core.vpn.SubscriptionError
import io.prismy.core.vpn.crypto.FlexibleBase64

class HappSubscriptionDecryptor(
    private val aesGcmDecryptor: AesGcmDecryptor,
) : SubscriptionDecryptor {

    override fun decrypt(response: FetchedSubscriptionResponse, keyId: String?): ByteArray {
        val encryptTag = response.header("encrypt-tag") ?: return response.body
        val resolvedKeyId = keyId?.takeIf { it.isNotBlank() }
            ?: throw SubscriptionError.BodyDecryptionFailed()
        val tag = decodeBase64(encryptTag)
        val cipherText = decodeBase64(String(response.body, Charsets.UTF_8).trim())
        return aesGcmDecryptor.decrypt(cipherText, tag, resolvedKeyId)
    }

    private fun decodeBase64(value: String): ByteArray =
        try {
            FlexibleBase64.decode(value)
        } catch (error: IllegalArgumentException) {
            throw SubscriptionError.BodyDecryptionFailed(error)
        }
}
