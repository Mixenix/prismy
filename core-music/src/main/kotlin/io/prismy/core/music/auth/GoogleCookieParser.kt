package io.prismy.core.music.auth

import io.prismy.core.music.MusicError
import java.time.Instant

/**
 * Parses both browser "Cookie" header strings and Netscape cookies.txt files originating from
 * music.youtube.com. Only youtube.com cookies are kept.
 */
object GoogleCookieParser {
    private const val COOKIE_PREFIX = "Cookie:"
    private const val NETSCAPE_HEADER = "# Netscape HTTP Cookie File"
    private const val HTTP_ONLY_PREFIX = "#HttpOnly_"

    fun parse(input: String): GoogleCookieSession {
        val text = input.trim()
        if (text.isEmpty()) throw invalid()
        val cookies = if (looksLikeNetscape(text)) parseNetscape(text) else parseHeader(text)
        val relevant = cookies.filter { isYoutubeDomain(it.domain) }
        if (relevant.isEmpty()) throw invalid()
        val session = GoogleCookieSession(relevant)
        if (session.sapisid == null && session.secure3papisid == null) throw invalid()
        return session
    }

    fun parseHeader(input: String): List<GoogleCookie> {
        val line = input.trim().removePrefix(COOKIE_PREFIX).trim()
        if (line.isEmpty()) throw invalid()
        return line.split(';').mapNotNull { part ->
            val pair = part.trim()
            if (pair.isEmpty()) return@mapNotNull null
            val separator = pair.indexOf('=')
            if (separator <= 0) throw invalid()
            val name = pair.substring(0, separator).trim()
            val value = pair.substring(separator + 1).trim()
            if (name.isEmpty() || value.any { it == '\r' || it == '\n' }) throw invalid()
            GoogleCookie(name = name, value = value)
        }
    }

    fun parseNetscape(text: String): List<GoogleCookie> {
        val cookies = mutableListOf<GoogleCookie>()
        text.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach
            if (line.startsWith("#") && !line.startsWith(HTTP_ONLY_PREFIX)) {
                if (line == NETSCAPE_HEADER) return@forEach
                return@forEach
            }
            val fields = (if (line.startsWith(HTTP_ONLY_PREFIX)) line.removePrefix(HTTP_ONLY_PREFIX) else line)
                .split('\t')
            if (fields.size < 7) return@forEach
            val domain = fields[0].trim()
            val path = fields[2].trim().ifBlank { "/" }
            val secure = fields[3].trim().equals("TRUE", ignoreCase = true)
            val expires = fields[4].trim().toLongOrNull()
            val name = fields[5].trim()
            val value = fields[6].trim()
            if (name.isEmpty() || domain.isEmpty()) return@forEach
            if (!isYoutubeDomain(domain)) return@forEach
            cookies += GoogleCookie(
                name = name,
                value = value,
                domain = domain,
                path = path,
                secure = secure,
                httpOnly = rawLine.startsWith(HTTP_ONLY_PREFIX),
                expiresAt = expires?.takeIf { it > 0 }?.let(Instant::ofEpochSecond),
            )
        }
        return cookies
    }

    private fun looksLikeNetscape(text: String): Boolean =
        text.contains(NETSCAPE_HEADER) || text.lineSequence().any { line ->
            val candidate = line.removePrefix(HTTP_ONLY_PREFIX)
            candidate.count { it == '\t' } >= 6
        }

    private fun isYoutubeDomain(domain: String): Boolean {
        val normalized = domain.removePrefix(".").lowercase()
        return normalized == "youtube.com" || normalized.endsWith(".youtube.com")
    }

    private fun invalid() = MusicError.InvalidCookies()
}
