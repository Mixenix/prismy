package io.prismy.core.music.auth

import java.time.Instant

/** One browser cookie. Values are secret and must never be printed. */
data class GoogleCookie(
    val name: String,
    val value: String,
    val domain: String = ".youtube.com",
    val path: String = "/",
    val secure: Boolean = true,
    val httpOnly: Boolean = false,
    val expiresAt: Instant? = null,
) {
    override fun toString(): String =
        "GoogleCookie(name=$name, domain=$domain, value=<redacted>)"
}

data class GoogleCookieSession(
    val cookies: List<GoogleCookie>,
    val authUser: Int = 0,
    val visitorData: String? = null,
    val dataSyncId: String? = null,
) {
    val cookieHeader: String
        get() = cookies.joinToString("; ") { "${it.name}=${it.value}" }

    val sapisid: String?
        get() = cookies.firstOrNull { it.name == SAPISID }?.value

    val secure3papisid: String?
        get() = cookies.firstOrNull { it.name == SECURE_3PAPISID }?.value

    fun redacted(): String =
        "GoogleCookieSession(cookies=${cookies.size}, authUser=$authUser, values=<redacted>)"

    override fun toString(): String = redacted()

    companion object {
        const val SAPISID = "SAPISID"
        const val SECURE_3PAPISID = "__Secure-3PAPISID"
        const val AUTH_USER_DEFAULT = 0
    }
}

data class GoogleAuthHeaders(
    val cookie: String,
    val authorization: String,
    val authUser: Int,
    val visitorData: String? = null,
    val pageId: String? = null,
) {
    override fun toString(): String =
        "GoogleAuthHeaders(cookie=<redacted>, authorization=<redacted>, authUser=$authUser)"
}

sealed interface GoogleAccountStatus {
    data object Anonymous : GoogleAccountStatus

    data class Authenticated(val accountName: String? = null) : GoogleAccountStatus

    data class SessionExpired(val accountName: String? = null) : GoogleAccountStatus
}

/** Read-only seam used by networking code; secrets stay behind it. */
interface GoogleAuthProvider {
    fun status(): GoogleAccountStatus

    fun authHeaders(now: Instant? = null): GoogleAuthHeaders?

    fun cookieHeader(): String?

    fun visitorData(): String? = null

    /** The brand channel id ("brand||user" dataSyncId) when the session is a brand account. */
    fun brandAccountId(): String? = null

    fun markSessionExpired()
}
