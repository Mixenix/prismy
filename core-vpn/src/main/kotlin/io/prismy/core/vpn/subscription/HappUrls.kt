package io.prismy.core.vpn.subscription

import java.net.URI

object HappUrls {
    /**
     * Extracts the `key=keyNN` selector from a decrypted subscription URL. The URL itself is
     * sensitive and must never be logged.
     */
    fun keyIdFrom(url: String): String? {
        val query = try {
            URI(url).rawQuery
        } catch (_: Exception) {
            return null
        } ?: return null
        return query.split('&')
            .firstOrNull { it.startsWith("key=") }
            ?.substringAfter('=')
            ?.takeIf { it.isNotBlank() }
    }
}
