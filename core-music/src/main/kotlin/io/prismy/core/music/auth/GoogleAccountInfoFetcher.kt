package io.prismy.core.music.auth

import io.prismy.core.music.innertube.MusicClientSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class GoogleAccountInfo(
    val name: String?,
    val email: String?,
    val avatarUrl: String?,
)

/** Reads the signed-in account name/email/avatar from YouTube Music's account menu. */
class GoogleAccountInfoFetcher(
    private val http: OkHttpClient,
    private val signer: SapisidHashSigner = SapisidHashSigner(),
    private val settings: MusicClientSettings = MusicClientSettings(),
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun fetch(session: GoogleCookieSession): GoogleAccountInfo? = withContext(Dispatchers.IO) {
        val headers = try {
            signer.headers(session)
        } catch (_: Exception) {
            return@withContext null
        }
        val payload = buildJsonObject {
            put(
                "context",
                buildJsonObject {
                    put(
                        "client",
                        buildJsonObject {
                            put("clientName", "WEB_REMIX")
                            put("clientVersion", "1.20260928.13.00")
                            put("gl", settings.gl)
                            put("hl", settings.hl)
                            put("userAgent", settings.userAgent)
                            session.visitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
                        },
                    )
                },
            )
        }
        val request = Request.Builder()
            .url("${settings.musicBaseUrl}/youtubei/v1/account/account_menu?prettyPrint=false")
            .header("User-Agent", settings.userAgent)
            .header("Content-Type", "application/json")
            .header("Origin", settings.musicBaseUrl)
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", "1.20260928.13.00")
            .header("Cookie", headers.cookie)
            .header("Authorization", headers.authorization)
            .header("X-Goog-AuthUser", headers.authUser.toString())
            .apply {
                headers.visitorData?.let { header("X-Goog-Visitor-Id", it) }
                headers.pageId?.let { header("X-Goog-PageId", it) }
            }
            .post(json.encodeToString(JsonObject.serializer(), payload).toRequestBody(JSON))
            .build()
        try {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val root = json.parseToJsonElement(response.body.string()) as? JsonObject
                    ?: return@withContext null
                val header = collectFirst(root, "activeAccountHeaderRenderer") ?: return@withContext null
                GoogleAccountInfo(
                    name = textOf(header["accountName"]),
                    email = textOf(header["email"]) ?: textOf(header["channelHandle"]),
                    avatarUrl = lastThumbnail(header),
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun collectFirst(root: JsonObject, key: String): JsonObject? {
        val queue = ArrayDeque<kotlinx.serialization.json.JsonElement>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            when (val element = queue.removeFirst()) {
                is JsonObject -> {
                    (element[key] as? JsonObject)?.let { return it }
                    queue.addAll(element.values)
                }
                is JsonArray -> queue.addAll(element)
                else -> Unit
            }
        }
        return null
    }

    private fun textOf(element: kotlinx.serialization.json.JsonElement?): String? =
        when (element) {
            null -> null
            is JsonPrimitive -> element.contentOrNull
            is JsonArray -> element.mapNotNull(::textOf).joinToString("").takeIf { it.isNotBlank() }
            is JsonObject -> textOf(element["simpleText"])
                ?: (element["runs"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonObject)?.get("text")?.let(::textOf) }
                    ?.joinToString("")
                    ?.takeIf { it.isNotBlank() }
        }

    private fun lastThumbnail(element: JsonObject): String? {
        var last: String? = null
        val queue = ArrayDeque<kotlinx.serialization.json.JsonElement>()
        queue.add(element)
        while (queue.isNotEmpty()) {
            when (val current = queue.removeFirst()) {
                is JsonObject -> current.forEach { (key, value) ->
                    if (key == "thumbnails") {
                        (value as? JsonArray)?.lastOrNull()?.let { lastThumbnailObject(it) }?.let { last = it }
                    }
                    queue.add(value)
                }
                is JsonArray -> queue.addAll(current)
                else -> Unit
            }
        }
        return last
    }

    private fun lastThumbnailObject(element: kotlinx.serialization.json.JsonElement): String? =
        (element as? JsonObject)?.get("url")?.let { (it as? JsonPrimitive)?.contentOrNull }

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}
