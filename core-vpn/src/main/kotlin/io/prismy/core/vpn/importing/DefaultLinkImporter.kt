package io.prismy.core.vpn.importing

import io.prismy.core.vpn.Crypt5Cipher
import io.prismy.core.vpn.CryptVersion
import io.prismy.core.vpn.ImportError
import io.prismy.core.vpn.ImportedLink
import io.prismy.core.vpn.LegacyRsaCipher
import io.prismy.core.vpn.LinkImporter
import io.prismy.core.vpn.crypto.Base64Heuristics
import io.prismy.core.vpn.crypto.FlexibleBase64
import java.net.URLDecoder

class DefaultLinkImporter(
    private val crypt5Cipher: Crypt5Cipher,
    private val legacyRsaCipher: LegacyRsaCipher? = null,
    private val maxDepth: Int = 4,
) : LinkImporter {

    override fun import(rawInput: String): ImportedLink {
        if (rawInput.isBlank()) throw ImportError.BlankInput()
        return importText(rawInput.trim(), depth = 0)
    }

    private fun importText(input: String, depth: Int): ImportedLink {
        if (depth > maxDepth) throw ImportError.UnsupportedInput("nesting is too deep")
        if (input.isBlank()) throw ImportError.BlankInput()

        if (input.contains(ENCODED_HAPP, ignoreCase = true)) {
            val decoded = runCatching { URLDecoder.decode(input, Charsets.UTF_8) }.getOrNull()
            if (decoded != null && decoded != input) {
                val start = decoded.indexOf("happ://", ignoreCase = true)
                if (start >= 0) return importText(decoded.substring(start), depth + 1)
            }
        }

        if (input.startsWith(HAPP_PREFIX, ignoreCase = true)) {
            return importHapp(input.substring(HAPP_PREFIX.length), depth)
        }
        if (input.startsWith("https://", ignoreCase = true) ||
            input.startsWith("http://", ignoreCase = true)
        ) {
            return ImportedLink.SubscriptionUrl(input)
        }

        parseUriList(input)?.let { return ImportedLink.ProxyUris(it) }

        if (Base64Heuristics.looksLikeBase64(input)) {
            val decodedBytes = runCatching { FlexibleBase64.decode(input) }.getOrNull()
            val decodedText = decodedBytes?.let(Base64Heuristics::decodeUtf8OrNull)?.trim()
            if (decodedText != null && decodedText.isNotEmpty()) {
                if (decodedText.startsWith("{") || decodedText.startsWith("[")) {
                    return ImportedLink.InlineConfig(decodedText)
                }
                parseUriList(decodedText)?.let { return ImportedLink.ProxyUris(it) }
                return importText(decodedText, depth + 1)
            }
        }

        throw ImportError.UnsupportedInput("unrecognized link format")
    }

    private fun importHapp(rest: String, depth: Int): ImportedLink {
        val slash = rest.indexOf('/')
        val scheme = (if (slash >= 0) rest.substring(0, slash) else rest).lowercase()
        val payload = if (slash >= 0) rest.substring(slash + 1) else ""
        if (payload.isEmpty()) throw ImportError.MalformedPayload("empty happ payload")

        return when (scheme) {
            "crypt5" -> ImportedLink.SubscriptionUrl(crypt5Cipher.decrypt(payload))
            "crypt", "crypt2", "crypt3", "crypt4" -> {
                val version = CryptVersion.entries.first { it.scheme == scheme }
                val legacy = legacyRsaCipher ?: throw ImportError.UnsupportedCryptVersion(version)
                ImportedLink.SubscriptionUrl(legacy.decrypt(version, payload))
            }
            "add" -> {
                val decoded = runCatching {
                    String(FlexibleBase64.decode(payload), Charsets.UTF_8).trim()
                }.getOrElse { throw ImportError.MalformedPayload("invalid add payload", it) }
                if (decoded.isEmpty()) throw ImportError.MalformedPayload("empty add payload")
                importText(decoded, depth + 1)
            }
            else -> throw ImportError.UnsupportedInput("unknown happ scheme")
        }
    }

    private fun parseUriList(text: String): List<String>? {
        val lines = text.lines().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }
        if (lines.isEmpty()) return null
        return if (lines.all(PROXY_URI::matches)) lines else null
    }

    private companion object {
        const val HAPP_PREFIX = "happ://"
        const val ENCODED_HAPP = "happ%3A%2F%2F"
        val PROXY_URI = Regex("^(vless|vmess|trojan|ss)://\\S+$", RegexOption.IGNORE_CASE)
    }
}
