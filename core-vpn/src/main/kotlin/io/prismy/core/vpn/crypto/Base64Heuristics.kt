package io.prismy.core.vpn.crypto

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

object Base64Heuristics {
    private val alphabet = Regex("^[A-Za-z0-9+/=_-]+$")

    fun looksLikeBase64(text: String): Boolean {
        val compact = text.filterNot(Char::isWhitespace)
        return compact.length >= MIN_LENGTH && alphabet.matches(compact)
    }

    fun decodeUtf8OrNull(bytes: ByteArray): String? =
        try {
            StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: Exception) {
            null
        }

    private const val MIN_LENGTH = 8
}
