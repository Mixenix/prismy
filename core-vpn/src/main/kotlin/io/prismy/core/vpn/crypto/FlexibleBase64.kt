package io.prismy.core.vpn.crypto

import java.util.Base64

/**
 * Base64 variant used by the Happ payloads: whitespace is ignored, URL-safe characters are
 * accepted and missing padding is restored. Like Python's `base64.b64decode`, non-alphabet
 * characters are ignored instead of rejected.
 */
object FlexibleBase64 {
    private val whitespace = Regex("\\s+")

    fun decode(text: String): ByteArray {
        val cleaned = text.replace(whitespace, "").replace('-', '+').replace('_', '/')
        val padding = (BASE - cleaned.length % BASE) % BASE
        return try {
            Base64.getMimeDecoder().decode(cleaned + "=".repeat(padding))
        } catch (error: IllegalArgumentException) {
            throw IllegalArgumentException("invalid base64 payload", error)
        }
    }

    fun encodeToString(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private const val BASE = 4
}
