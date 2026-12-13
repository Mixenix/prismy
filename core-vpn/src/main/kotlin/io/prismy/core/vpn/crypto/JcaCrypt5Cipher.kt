package io.prismy.core.vpn.crypto

import io.prismy.core.vpn.Crypt5Cipher
import io.prismy.core.vpn.ImportError
import io.prismy.core.vpn.KeyRing
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class JcaCrypt5Cipher(
    private val keyRing: KeyRing,
) : Crypt5Cipher {

    override fun decrypt(payload: String): String {
        val payloadBytes = payload.toByteArray(Charsets.ISO_8859_1)
        if (payloadBytes.size < MIN_SWAPPED_SIZE) {
            throw ImportError.MalformedPayload("payload is too short")
        }

        val swapped = ByteSwaps.blockPairSwap(payloadBytes)
        val marker = swapped.copyOfRange(0, MARKER_HALF).asAscii() +
            swapped.copyOfRange(swapped.size - MARKER_HALF, swapped.size).asAscii()
        val body = swapped.copyOfRange(MARKER_HALF, swapped.size - MARKER_HALF)
        val privateKey = privateKeyFor(marker)

        val salted = body.size > NONCE_SIZE && !body[NONCE_SIZE].isAsciiDigit()
        val layouts = if (salted) listOf(true, false) else listOf(false, true)

        var lastFailure: Exception? = null
        for (saltedLayout in layouts) {
            try {
                return decryptWithLayout(body, privateKey, saltedLayout)
            } catch (error: ImportError.UnknownMarker) {
                throw error
            } catch (error: Exception) {
                lastFailure = error
            }
        }
        throw ImportError.DecryptionFailed("crypt5 layouts failed", lastFailure)
    }

    private fun privateKeyFor(marker: String): PrivateKey {
        val der = keyRing.crypt5PrivateKeyDer(marker) ?: throw ImportError.UnknownMarker(marker)
        return try {
            keyFactory.generatePrivate(PKCS8EncodedKeySpec(der))
        } catch (error: Exception) {
            throw ImportError.DecryptionFailed("invalid PKCS#8 key", error)
        }
    }

    private fun decryptWithLayout(body: ByteArray, privateKey: PrivateKey, salted: Boolean): String {
        if (body.size <= NONCE_SIZE) {
            throw ImportError.MalformedPayload("body has no key material")
        }
        val nonce = body.copyOfRange(0, NONCE_SIZE)
        val salt: ByteArray?
        val lengthStart: Int
        if (salted) {
            if (body.size <= SALTED_HEADER_SIZE - 1) {
                throw ImportError.MalformedPayload("salted body is too short")
            }
            salt = body.copyOfRange(SALT_OFFSET, SALT_OFFSET + SALT_SIZE)
            lengthStart = SALTED_HEADER_SIZE
        } else {
            salt = null
            lengthStart = NONCE_SIZE
        }

        var cursor = lengthStart
        val digitsStart = cursor
        while (cursor < body.size && body[cursor].isAsciiDigit()) {
            cursor++
        }
        if (cursor == digitsStart) {
            throw ImportError.MalformedPayload("missing segment length")
        }
        val segmentLength = body.copyOfRange(digitsStart, cursor).asAscii().toIntOrNull()
            ?: throw ImportError.MalformedPayload("invalid segment length")
        if (cursor >= body.size) {
            throw ImportError.MalformedPayload("missing segment separator")
        }
        cursor++ // one separator character
        if (segmentLength < 0 || cursor + segmentLength > body.size) {
            throw ImportError.MalformedPayload("segment length exceeds body")
        }
        val urlB64 = body.copyOfRange(cursor, cursor + segmentLength).asAscii()
        cursor += segmentLength
        val rsaB64 = body.copyOfRange(cursor, body.size).asAscii()

        val rsaCiphertext = FlexibleBase64.decode(rsaB64)
        val rsaPlain = try {
            rsaCipher(privateKey).doFinal(rsaCiphertext)
        } catch (error: Exception) {
            throw ImportError.DecryptionFailed("RSA decrypt failed", error)
        }
        val keyValue = FlexibleBase64.decode(ByteSwaps.swapPairs(rsaPlain).asAscii())
        if (keyValue.size != CHACHA_KEY_SIZE) {
            throw ImportError.DecryptionFailed("unexpected ChaCha key length")
        }
        val chachaKey = if (salt != null) {
            ByteArray(CHACHA_KEY_SIZE) { index ->
                (keyValue[index].toInt() xor salt[index % salt.size].toInt()).toByte()
            }
        } else {
            keyValue
        }

        val urlCiphertext = FlexibleBase64.decode(urlB64)
        val intermediate = try {
            chachaCipher(chachaKey, nonce).doFinal(urlCiphertext)
        } catch (error: Exception) {
            throw ImportError.DecryptionFailed("ChaCha20-Poly1305 decrypt failed", error)
        }
        val plain = FlexibleBase64.decode(ByteSwaps.swapPairs(intermediate).asAscii())
        return String(plain, Charsets.UTF_8)
    }

    private fun rsaCipher(privateKey: PrivateKey): Cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply {
        init(Cipher.DECRYPT_MODE, privateKey)
    }
    private val keyFactory: KeyFactory = KeyFactory.getInstance("RSA")

    private fun chachaCipher(key: ByteArray, nonce: ByteArray): Cipher =
        Cipher.getInstance("ChaCha20-Poly1305").apply {
            init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "ChaCha20-Poly1305"),
                IvParameterSpec(nonce),
            )
        }

    private fun ByteArray.asAscii(): String = String(this, Charsets.ISO_8859_1)

    private fun Byte.isAsciiDigit(): Boolean = this in '0'.code.toByte()..'9'.code.toByte()

    companion object {
        private const val MARKER_HALF = 4
        private const val NONCE_SIZE = 12
        private const val SALT_OFFSET = 14
        private const val SALT_SIZE = 8
        private const val SALTED_HEADER_SIZE = 22
        private const val CHACHA_KEY_SIZE = 32
        private const val MIN_SWAPPED_SIZE = MARKER_HALF * 2 + NONCE_SIZE
    }
}
