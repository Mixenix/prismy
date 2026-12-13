package io.prismy.core.music.auth

import io.prismy.core.music.innertube.MusicClientSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** VISITOR_DATA and DATASYNC_ID read from music.youtube.com for a freshly imported cookie session. */
data class GoogleSessionInfo(
    val visitorData: String?,
    val dataSyncId: String?,
) {
    override fun toString(): String =
        "GoogleSessionInfo(visitorData=${if (visitorData.isNullOrBlank()) "absent" else "present"}, " +
            "dataSyncId=${if (dataSyncId.isNullOrBlank()) "absent" else "present"})"
}

class GoogleSessionInfoFetcher(
    private val http: OkHttpClient,
    private val settings: MusicClientSettings = MusicClientSettings(),
) {
    suspend fun fetch(cookieHeader: String): GoogleSessionInfo = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(settings.musicBaseUrl + "/")
            .header("User-Agent", settings.userAgent)
            .header("Accept", "text/html")
            .header("Cookie", cookieHeader)
            .get()
            .build()
        val html = try {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext GoogleSessionInfo(null, null)
                response.body.string()
            }
        } catch (_: Exception) {
            return@withContext GoogleSessionInfo(null, null)
        }
        GoogleSessionInfo(
            visitorData = VISITOR.find(html)?.groupValues?.getOrNull(1),
            dataSyncId = DATA_SYNC.find(html)?.groupValues?.getOrNull(1),
        )
    }

    private companion object {
        val VISITOR = Regex("\"VISITOR_DATA\":\"([^\"]+)\"")
        val DATA_SYNC = Regex("\"DATASYNC_ID\":\"([^\"]+)\"")
    }
}
