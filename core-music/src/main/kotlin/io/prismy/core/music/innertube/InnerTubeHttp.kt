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
    private val authProvider: io.prismy.core.music.auth.GoogleAuthProvider? = null,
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
                    put("visitorData", authProvider?.visitorData() ?: session.visitorData)
                    put("userAgent", settings.userAgent)
                    put("platform", "DESKTOP")
                    put("osName", "X11")
                    put("browserName", "Chrome")
                    put("browserVersion", "131.0.0.0")
                    put("originalUrl", "${settings.musicBaseUrl}/")
                },
            )
        }
        val contextWithUser = JsonObject(
            context.toMutableMap().apply {
                authProvider?.brandAccountId()?.let { brand ->
                    put("user", buildJsonObject { put("onBehalfOfUser", brand) })
                }
            },
        )
        val payload = JsonObject(body.toMutableMap().apply { put("context", contextWithUser) })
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
        val visitor = authProvider?.visitorData()?.takeIf { it.isNotBlank() } ?: session.visitorData
        val brand = authProvider?.brandAccountId()
        val context = buildJsonObject {
            put(
                "client",
                buildJsonObject {
                    put("clientName", profile.name)
                    put("clientVersion", profile.version)
                    put("gl", settings.gl)
                    put("hl", settings.hl)
                    put("userAgent", profile.userAgent)
                    if (visitor.isNotEmpty()) put("visitorData", visitor)
                    profile.fields.forEach { (key, value) -> put(key, value) }
                },
            )
            if (brand != null) {
                put("user", buildJsonObject { put("onBehalfOfUser", brand) })
            }
        }
        val payload = buildJsonObject {
            put("context", context)
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            put(
                "playbackContext",
                buildJsonObject {
                    put(
                        "contentPlaybackContext",
                        buildJsonObject { put("html5Preference", "HTML5_PREF_WANTS") },
                    )
                },
            )
        }
        val request = Request.Builder()
            .url("${settings.youtubeBaseUrl}/youtubei/v1/player?prettyPrint=false")
            .header("User-Agent", profile.userAgent)
            .header("Content-Type", "application/json")
            .header("Origin", settings.youtubeBaseUrl)
            .header("Referer", "${settings.youtubeBaseUrl}/")
            .header("X-Origin", settings.youtubeBaseUrl)
            .header("X-YouTube-Client-Name", profile.nameId.toString())
            .header("X-YouTube-Client-Version", profile.version)
            .apply { if (visitor.isNotEmpty()) header("X-Goog-Visitor-Id", visitor) }
            .post(json.encodeToString(JsonObject.serializer(), payload).toRequestBody(JSON_MEDIA))
            .build()
        return execute(request)
    }

    /** YouTube Music's Android app (anonymous): its lyrics page is the only one with timings. */
    suspend fun androidMusicPost(endpoint: String, body: JsonObject): JsonObject {
        val payload = buildJsonObject {
            put(
                "context",
                buildJsonObject {
                    put(
                        "client",
                        buildJsonObject {
                            put("clientName", "ANDROID_MUSIC")
                            put("clientVersion", "7.27.52")
                            put("androidSdkVersion", 30)
                            put("osName", "Android")
                            put("osVersion", "11")
                            put("hl", settings.hl)
                            put("gl", settings.gl)
                        },
                    )
                },
            )
            body.forEach { (key, value) -> put(key, value) }
        }
        val request = Request.Builder()
            .url("${settings.musicBaseUrl}/youtubei/v1/$endpoint?prettyPrint=false")
            .header("User-Agent", "com.google.android.apps.youtube.music/7.27.52 (Linux; U; Android 11) gzip")
            .header("Content-Type", "application/json")
            .header("X-YouTube-Client-Name", "21")
            .header("X-YouTube-Client-Version", "7.27.52")
            .post(json.encodeToString(JsonObject.serializer(), payload).toRequestBody(JSON_MEDIA))
            .build()
        return execute(request)
    }

    suspend fun oEmbed(videoId: String): TrackInfo? {
        val encoded = URLEncoder.encode("${settings.youtubeBaseUrl}/watch?v=$videoId", Charsets.UTF_8)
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
            if (response.code == 401) {
                authProvider?.markSessionExpired()
                throw MusicError.AuthenticationRequired()
            }
            if (response.code == 403) throw MusicError.RegionBlocked()
            if (!response.isSuccessful) {
                throw MusicError.NetworkFailure(URI(request.url.toString()).host)
            }
            val text = response.body.string()
            if (authProvider?.status() is io.prismy.core.music.auth.GoogleAccountStatus.Authenticated &&
                LOGIN_REQUIRED_MARKERS.any { marker -> text.contains(marker, ignoreCase = true) }
            ) {
                authProvider.markSessionExpired()
            }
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
        private val LOGIN_REQUIRED_MARKERS = listOf(
            "\"status\":\"LOGIN_REQUIRED\"",
            "\"status\": \"LOGIN_REQUIRED\"",
            "Sign in to confirm you",
        )
    }
}
