package io.prismy.core.music.auth

import io.prismy.core.music.MusicError
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant

const val SAPISID_ORIGIN = "https://music.youtube.com"

/** Builds the standard YouTube InnerTube SAPISIDHASH authorization header. */
class SapisidHashSigner(private val clock: Clock = Clock.systemUTC()) {
    fun headers(session: GoogleCookieSession, now: Instant = clock.instant()): GoogleAuthHeaders {
        val sapisid = session.sapisid ?: session.secure3papisid ?: throw MusicError.InvalidCookies()
        val timestamp = now.epochSecond
        val brand = session.dataSyncId
            ?.split("||")
            ?.takeIf { it.size > 1 && it[1].isNotBlank() }
            ?.get(0)
            ?.takeIf { it.isNotBlank() }
        return GoogleAuthHeaders(
            cookie = session.cookieHeader,
            authorization = authorize(timestamp, sapisid),
            authUser = session.authUser,
            visitorData = session.visitorData?.takeIf { it.isNotBlank() },
            pageId = brand,
        )
    }

    fun authorize(timestampSeconds: Long, sapisid: String, origin: String = SAPISID_ORIGIN): String {
        if (timestampSeconds < 0 || sapisid.isBlank()) throw MusicError.InvalidCookies()
        return "SAPISIDHASH ${timestampSeconds}_${sha1Hex("$timestampSeconds $sapisid $origin")}"
    }

    private fun sha1Hex(value: String): String =
        MessageDigest.getInstance("SHA-1")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
