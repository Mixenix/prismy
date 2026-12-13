package io.prismy.core.music.innertube

import io.prismy.core.music.MusicError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.time.Clock
import java.time.Instant

data class InnerTubeSession(
    val apiKey: String,
    val clientVersion: String,
    val visitorData: String,
    val fetchedAt: Instant,
    val expiresAt: Instant,
)

/**
 * Resolves the WEB_REMIX ytcfg values (API key, client version, visitorData) from the
 * music.youtube.com homepage and caches them. The request goes through the shared proxied
 * OkHttp client.
 */
class InnerTubeBootstrap(
    private val http: OkHttpClient,
    private val settings: MusicClientSettings,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val mutex = Mutex()

    @Volatile
    private var cached: InnerTubeSession? = null

    fun invalidate() {
        cached = null
    }

    suspend fun session(forceRefresh: Boolean = false): InnerTubeSession {
        val current = cached
        if (!forceRefresh && current != null && clock.instant().isBefore(current.expiresAt)) {
            return current
        }
        return mutex.withLock {
            val again = cached
            if (!forceRefresh && again != null && clock.instant().isBefore(again.expiresAt)) {
                return@withLock again
            }
            val fetched = fetch()
            cached = fetched
            fetched
        }
    }

    private suspend fun fetch(): InnerTubeSession = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(settings.musicBaseUrl + "/")
            .header("User-Agent", settings.userAgent)
            .header("Accept", "text/html,application/xhtml+xml")
            .header("Accept-Language", "${settings.hl}-${settings.gl},${settings.hl};q=0.9")
            .get()
            .build()
        val html = try {
            http.newCall(request).execute().use { response ->
                if (response.code == 403) throw MusicError.RegionBlocked()
                if (!response.isSuccessful) {
                    throw MusicError.NetworkFailure(URI(settings.musicBaseUrl).host)
                }
                response.body.string()
            }
        } catch (error: MusicError) {
            throw error
        } catch (error: Exception) {
            throw MusicError.NetworkFailure(URI(settings.musicBaseUrl).host, error)
        }
        parseYtcfg(html) ?: throw MusicError.ParsingFailed("WEB_REMIX ytcfg is missing")
    }

    private fun parseYtcfg(html: String): InnerTubeSession? {
        var merged = JsonObject(emptyMap())
        val chunks = YT_CFG.findAll(html)
        for (match in chunks) {
            val parsed = runCatching { json.parseToJsonElement(match.groupValues[1]) as? JsonObject }
                .getOrNull() ?: continue
            merged = merged.merge(parsed)
        }
        val apiKey = merged.string("INNERTUBE_API_KEY") ?: return null
        val clientVersion = merged.string("INNERTUBE_CLIENT_VERSION") ?: return null
        val visitorData = merged.string("VISITOR_DATA")
            ?: merged.obj("INNERTUBE_CONTEXT")?.obj("client")?.string("visitorData")
            ?: ""
        val now = clock.instant()
        return InnerTubeSession(
            apiKey = apiKey,
            clientVersion = clientVersion,
            visitorData = visitorData,
            fetchedAt = now,
            expiresAt = now.plusSeconds(settings.sessionTtlSeconds),
        )
    }

    private fun JsonObject.merge(other: JsonObject): JsonObject {
        val content = toMutableMap()
        content.putAll(other)
        return JsonObject(content)
    }

    private companion object {
        val YT_CFG = Regex("""ytcfg\.set\((\{.*?\})\);""", setOf(RegexOption.DOT_MATCHES_ALL))
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
    }
}
