package io.prismy.core.music.innertube

import io.prismy.core.music.MusicError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.net.URLEncoder

data class TrackInfo(
    val videoId: String,
    val title: String,
    val artist: String?,
    val thumbnailUrl: String?,
)

class InnerTubeHttp(
    private val http: OkHttpClient,
    private val bootstrap: InnerTubeBootstrap,
    private val settings: MusicClientSettings,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun webPost(endpoint: String, body: JsonObject): JsonObject {
        val session = bootstrap.session()
        val context = buildJsonObject {
            put(
                "client",
                buildJsonObject {
                    put("clientName", "WEB_REMIX")
                    put("clientVersion", session.clientVersion)
                    put("gl", settings.gl)
                    put("hl", settings.hl)
                    put("visitorData", session.visitorData)
                    put("userAgent", settings.userAgent)
                    put("platform", "DESKTOP")
                    put("osName", "X11")
                    put("browserName", "Chrome")
                    put("browserVersion", "131.0.0.0")
                    put("originalUrl", "${settings.musicBaseUrl}/")
                },
            )
        }
        val payload = JsonObject(body.toMutableMap().apply { put("context", context) })
        val url = "${settings.musicBaseUrl}/youtubei/v1/$endpoint?prettyPrint=false&key=${session.apiKey}"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", settings.userAgent)
            .header("Content-Type", "application/json")
            .header("Origin", settings.musicBaseUrl)
            .header("Referer", "${settings.musicBaseUrl}/")
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", session.clientVersion)
            .header("X-Goog-Visitor-Id", session.visitorData)
            .post(json.encodeToString(JsonObject.serializer(), payload).toRequestBody(JSON_MEDIA))
            .build()
        return execute(request)
    }

    suspend fun player(videoId: String, profile: ClientProfile): JsonObject {
        val session = bootstrap.session()
        val context = buildJsonObject {
            put(
                "client",
                buildJsonObject {
                    put("clientName", profile.name)
                    put("clientVersion", profile.version)
                    put("gl", settings.gl)
                    put("hl", settings.hl)
                    put("userAgent", profile.userAgent)
                    if (session.visitorData.isNotEmpty()) put("visitorData", session.visitorData)
                    profile.fields.forEach { (key, value) -> put(key, value) }
                },
            )
        }
        val payload = buildJsonObject {
            put("context", context)
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }
        val request = Request.Builder()
            .url("${settings.youtubeBaseUrl}/youtubei/v1/player?prettyPrint=false")
            .header("User-Agent", profile.userAgent)
            .header("Content-Type", "application/json")
            .header("X-Goog-Visitor-Id", session.visitorData)
            .post(json.encodeToString(JsonObject.serializer(), payload).toRequestBody(JSON_MEDIA))
            .build()
        return execute(request)
    }

    suspend fun oEmbed(videoId: String): TrackInfo? {
        val encoded = java.net.URLEncoder.encode(
            "${settings.youtubeBaseUrl}/watch?v=$videoId",
            Charsets.UTF_8,
        )
        val request = Request.Builder()
            .url("${settings.youtubeBaseUrl}/oembed?url=$encoded&format=json")
            .header("User-Agent", settings.userAgent)
            .get()
            .build()
        val root = try {
            execute(request)
        } catch (error: MusicError) {
            return null
        }
        val title = root.string("title") ?: return null
        val author = root.string("author_name")
            ?.removeSuffix(" - Topic")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        return TrackInfo(
            videoId = videoId,
            title = title,
            artist = author,
            thumbnailUrl = root.string("thumbnail_url"),
        )
    }

    private suspend fun execute(request: Request): JsonObject = withContext(Dispatchers.IO) {
        val response = try {
            http.newCall(request).execute()
        } catch (error: Exception) {
            throw MusicError.NetworkFailure(URI(request.url.toString()).host, error)
        }
        response.use {
            if (response.code == 403) throw MusicError.RegionBlocked()
            if (!response.isSuccessful) {
                throw MusicError.NetworkFailure(URI(request.url.toString()).host)
            }
            val text = response.body.string()
            if (REGION_MARKERS.any { marker -> text.contains(marker, ignoreCase = true) }) {
                throw MusicError.RegionBlocked()
            }
            try {
                json.parseToJsonElement(text) as? JsonObject
                    ?: throw MusicError.ParsingFailed("InnerTube response is not an object")
            } catch (error: MusicError) {
                throw error
            } catch (error: Exception) {
                throw MusicError.ParsingFailed("InnerTube response is not valid JSON", error)
            }
        }
    }

    companion object {
        private val JSON_MEDIA = "application/json".toMediaType()
        private val REGION_MARKERS = listOf(
            "not available in your country",
            "the uploader has not made this video available in your country",
        )
    }
}
