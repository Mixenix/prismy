package io.prismy.core.storage

import io.prismy.core.music.auth.GoogleAccountStatus
import io.prismy.core.music.auth.GoogleAuthHeaders
import io.prismy.core.music.auth.GoogleAuthProvider
import io.prismy.core.music.auth.GoogleCookie
import io.prismy.core.music.auth.GoogleCookieSession
import io.prismy.core.music.auth.SapisidHashSigner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Clock

/**
 * Persists a YouTube Music cookie session in [EncryptedSecretStore] and exposes only the
 * redacted [GoogleAuthProvider] seam to networking code.
 *
 * The expired flag is kept in memory: once YouTube answers 401/LOGIN_REQUIRED the process
 * falls back to anonymous mode until the user imports cookies again. A restart may re-try the
 * stored session once; this is intentional (the server is the source of truth).
 */
class GoogleAccountStore(
    private val secretStore: SecretStore,
    private val signer: SapisidHashSigner = SapisidHashSigner(),
    private val clock: Clock = Clock.systemUTC(),
) : GoogleAuthProvider {

    private val lock = Any()
    private var session: GoogleCookieSession? = null
    private var accountName: String? = null
    private var expired = false

    suspend fun initialize() = withContext(Dispatchers.IO) {
        val bytes = secretStore.get(SECRET_ID) ?: run {
            synchronized(lock) { session = null; accountName = null; expired = false }
            return@withContext
        }
        val decoded = try {
            decode(bytes)
        } catch (error: Exception) {
            throw StorageError.SecretStoreFailure("stored YouTube Music session is corrupted", error)
        }
        synchronized(lock) {
            session = decoded.session
            accountName = decoded.accountName
            expired = decoded.expired
        }
    }

    suspend fun importCookies(session: GoogleCookieSession, accountName: String? = null) {
        // Validate before writing anything: the signer rejects malformed SAPISID cookies.
        signer.headers(session, clock.instant())
        val encoded = encode(session, accountName = accountName, expired = false)
        secretStore.put(SECRET_ID, encoded)
        synchronized(lock) {
            this.session = session
            this.accountName = accountName
            this.expired = false
        }
    }

    suspend fun clear() {
        secretStore.delete(SECRET_ID)
        synchronized(lock) {
            session = null
            accountName = null
            expired = false
        }
    }

    override fun status(): GoogleAccountStatus = synchronized(lock) {
        when {
            session == null -> GoogleAccountStatus.Anonymous
            expired -> GoogleAccountStatus.SessionExpired(accountName)
            else -> GoogleAccountStatus.Authenticated(accountName)
        }
    }

    override fun authHeaders(now: java.time.Instant?): GoogleAuthHeaders? = synchronized(lock) {
        if (session == null || expired) return null
        signer.headers(requireNotNull(session), now ?: clock.instant())
    }

    override fun cookieHeader(): String? = synchronized(lock) {
        if (session == null || expired) null else session?.cookieHeader
    }

    override fun visitorData(): String? = synchronized(lock) {
        session?.visitorData?.takeIf { it.isNotBlank() && !expired }
    }

    override fun brandAccountId(): String? = synchronized(lock) {
        session?.dataSyncId
            ?.split("||")
            ?.takeIf { it.size > 1 && it[1].isNotBlank() }
            ?.get(0)
            ?.takeIf { it.isNotBlank() && !expired }
    }

    override fun markSessionExpired() {
        synchronized(lock) { expired = true }
    }

    /** Testing/tooling seam: only counts, never cookie values. */
    override fun toString(): String =
        "GoogleAccountStore(status=${status()::class.simpleName}, values=<redacted>)"

    private data class Decoded(val session: GoogleCookieSession, val accountName: String?, val expired: Boolean)

    private fun encode(session: GoogleCookieSession, accountName: String?, expired: Boolean): ByteArray {
        val root = buildJsonObject {
            put("version", 1)
            put("authUser", session.authUser)
            put("expired", expired)
            accountName?.let { put("accountName", it) }
            session.visitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
            session.dataSyncId?.takeIf { it.isNotBlank() }?.let { put("dataSyncId", it) }
            put(
                "cookies",
                buildJsonArray {
                    session.cookies.forEach { cookie ->
                        add(
                            buildJsonObject {
                                put("name", cookie.name)
                                put("value", cookie.value)
                                put("domain", cookie.domain)
                                put("path", cookie.path)
                                put("secure", cookie.secure)
                                put("httpOnly", cookie.httpOnly)
                                cookie.expiresAt?.let { put("expiresAt", it.epochSecond) }
                            },
                        )
                    }
                },
            )
        }
        return JSON.encodeToString(JsonObject.serializer(), root).toByteArray(Charsets.UTF_8)
    }

    private fun decode(bytes: ByteArray): Decoded {
        val root = JSON.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
            ?: throw IllegalArgumentException("not an object")
        val array = root["cookies"] as? JsonArray ?: throw IllegalArgumentException("no cookies")
        val cookies = array.mapNotNull { element ->
            val cookie = element as? JsonObject ?: return@mapNotNull null
            val name = cookie.string("name") ?: return@mapNotNull null
            val value = cookie.string("value") ?: return@mapNotNull null
            GoogleCookie(
                name = name,
                value = value,
                domain = cookie.string("domain") ?: ".youtube.com",
                path = cookie.string("path") ?: "/",
                secure = (cookie["secure"] as? JsonPrimitive)?.booleanOrNull ?: true,
                httpOnly = (cookie["httpOnly"] as? JsonPrimitive)?.booleanOrNull ?: false,
                expiresAt = (cookie["expiresAt"] as? JsonPrimitive)?.longOrNull
                    ?.let { java.time.Instant.ofEpochSecond(it) },
            )
        }
        val authUser = (root["authUser"] as? JsonPrimitive)?.intOrNull
            ?: GoogleCookieSession.AUTH_USER_DEFAULT
        val session = GoogleCookieSession(
            cookies = cookies,
            authUser = authUser,
            visitorData = root.string("visitorData"),
            dataSyncId = root.string("dataSyncId"),
        )
        val expired = (root["expired"] as? JsonPrimitive)?.booleanOrNull ?: false
        return Decoded(session, root.string("accountName"), expired)
    }

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private companion object {
        const val SECRET_ID = "prismy.youtube.account"
        val JSON = Json { ignoreUnknownKeys = true; isLenient = true }
    }
}
