package io.prismy.core.vpn.subscription

import io.prismy.core.vpn.crypto.Base64Heuristics
import io.prismy.core.vpn.crypto.FlexibleBase64

/**
 * Providers answer non-Happ user agents with a decoy subscription (fake `*.example` nodes or
 * "ОБНОВИТЕ HAPP/КЛЮЧ" text, sometimes Base64 encoded). Such responses must never overwrite a
 * working cached subscription.
 */
object DecoyDetector {
    private val exampleDomain =
        Regex("(?i)(^|[^a-z0-9.-])([a-z0-9-]+\\.)+example([^a-z0-9.-]|$)")
    private val phrases = listOf("ОБНОВИТЕ HAPP", "ОБНОВИТЕ КЛЮЧ", "UPDATE HAPP", "UPDATE KEY")

    fun isDecoy(body: ByteArray): Boolean {
        val text = Base64Heuristics.decodeUtf8OrNull(body) ?: return false
        if (containsMarkers(text)) return true
        if (Base64Heuristics.looksLikeBase64(text)) {
            val decoded = runCatching { FlexibleBase64.decode(text) }.getOrNull()
            val decodedText = decoded?.let(Base64Heuristics::decodeUtf8OrNull)
            if (decodedText != null && containsMarkers(decodedText)) return true
        }
        return false
    }

    private fun containsMarkers(text: String): Boolean {
        if (exampleDomain.containsMatchIn(text)) return true
        val normalized = text.uppercase()
        return phrases.any(normalized::contains)
    }
}
