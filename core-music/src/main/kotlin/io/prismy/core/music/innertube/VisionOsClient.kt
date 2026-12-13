package io.prismy.core.music.innertube

import io.prismy.core.music.MusicError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI

/**
 * The visionOS YouTube client: one anonymous player request (~0.2 s in the reference app), no
 * signature or "n" work for its links, and served whole by googlevideo. It needs a visitor id,
 * requested once and refreshed once after a bot check.
 */
class VisionOsClient(
    private val http: OkHttpClient,
    private val settings: MusicClientSettings = MusicClientSettings(),
    private val baseUrl: String = "https://www.youtube.com/youtubei/v1/",
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Volatile
    private var visitor: String? = null

    @Volatile
    private var visitorLock: Any = Any()

    suspend fun player(videoId: String): JsonObject? = withContext(Dispatchers.IO) {
        val first = requestPlayer(videoId, visitorId())
        if (!isBotCheck(first)) return@withContext first
        synchronized(visitorLock) { visitor = null }
        requestPlayer(videoId, visitorId())
    }

    private fun visitorId(): String {
        visitor?.let { return it }
        synchronized(visitorLock) {
            visitor?.let { return it }
            val response = runCatching { post("visitor_id", JsonObject(emptyMap()), null) }.getOrNull()
                ?: throw MusicError.NetworkFailure(URI(baseUrl).host)
            val value = response.obj("responseContext")?.string("visitorData")
                ?.takeIf { it.isNotBlank() }
                ?: throw MusicError.ParsingFailed("visionOS visitor id is missing")
            visitor = value
            return value
        }
    }

    private fun requestPlayer(videoId: String, visitorId: String): JsonObject {
        val body = buildJsonObject {
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }
        return post("player", body, visitorId)
    }

    private fun post(endpoint: String, body: JsonObject, visitorId: String?): JsonObject {
        val payload = buildJsonObject {
            put(
                "context",
                buildJsonObject {
                    put(
                        "client",
                        buildJsonObject {
                            put("clientName", "VISIONOS")
                            put("clientVersion", CLIENT_VERSION)
                            put("clientScreen", "WATCH")
                            put("platform", "MOBILE")
                            put("deviceMake", "Apple")
                            put("deviceModel", "RealityDevice14,1")
                            put("osName", "visionOS")
                            put("osVersion", "25.6.0.23O471")
                            put("hl", settings.hl)
                            put("gl", settings.gl)
                            put("utcOffsetMinutes", 0)
                            if (visitorId != null) put("visitorData", visitorId)
                        },
                    )
                },
            )
            body.forEach { (key, value) -> put(key, value) }
        }
        val request = Request.Builder()
            .url("$baseUrl$endpoint?prettyPrint=false")
            .header("User-Agent", userAgent())
            .header("X-Goog-Api-Format-Version", "2")
            .header("X-YouTube-Client-Name", "101")
            .header("X-YouTube-Client-Version", CLIENT_VERSION)
            .apply { if (visitorId != null) header("X-Goog-Visitor-Id", visitorId) }
            .post(json.encodeToString(JsonObject.serializer(), payload).toRequestBody(JSON_MEDIA))
            .build()
        val response = try {
            http.newCall(request).execute()
        } catch (error: Exception) {
            throw MusicError.NetworkFailure(URI(baseUrl).host, error)
        }
        response.use {
            if (!response.isSuccessful) throw MusicError.NetworkFailure(URI(baseUrl).host)
            return try {
                json.parseToJsonElement(response.body.string()) as? JsonObject
                    ?: throw MusicError.ParsingFailed("visionOS response is not an object")
            } catch (error: MusicError) {
                throw error
            } catch (error: Exception) {
                throw MusicError.ParsingFailed("visionOS response is not valid JSON", error)
            }
        }
    }

    private fun isBotCheck(root: JsonObject): Boolean {
        val status = root.obj("playabilityStatus")?.string("status")
        val reason = root.obj("playabilityStatus")?.string("reason")
        return status == "LOGIN_REQUIRED" && reason?.contains("bot", ignoreCase = true) == true
    }

    private fun userAgent(): String =
        "com.google.visionos.youtube/$CLIENT_VERSION(RealityDevice14,1; U; CPU visionOS 25_6_0 like Mac OS X; ${settings.gl})"

    private companion object {
        const val BASE = "https://www.youtube.com/youtubei/v1/"
        const val CLIENT_VERSION = "1.02"
        val JSON_MEDIA = "application/json".toMediaType()
    }
}
