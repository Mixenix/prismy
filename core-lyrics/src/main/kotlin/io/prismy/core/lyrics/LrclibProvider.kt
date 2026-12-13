package io.prismy.core.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import kotlin.math.abs

class LrclibProvider(
    private val client: OkHttpClient,
    private val baseUrl: String = "https://lrclib.net",
    private val userAgent: String = "Prismy/0.1",
) : LyricsProvider {

    override val source: LyricsSource = LyricsSource.LRCLIB

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val parser: LrcParser = DefaultLrcParser()

    override suspend fun fetch(query: LyricsQuery): Lyrics? = withContext(Dispatchers.IO) {
        fetchFromGet(query) ?: fetchFromSearch(query)
    }

    private fun fetchFromGet(query: LyricsQuery): Lyrics? {
        if (query.artist.isBlank() || query.title.isBlank()) return null
        val url = endpoint(API_GET).apply {
            addQueryParameter("artist_name", query.artist)
            addQueryParameter("track_name", query.title)
            query.album?.takeIf { it.isNotBlank() }?.let { addQueryParameter("album_name", it) }
            query.durationSeconds?.let { addQueryParameter("duration", it.toString()) }
        }.build()
        val body = execute(url) ?: return null
        if (body.isBlank()) return null
        val track = parseSafely("malformed LRCLIB track response") { parseTrack(body) }
        return track?.toLyrics()
    }

    private fun fetchFromSearch(query: LyricsQuery): Lyrics? {
        val searchTerm = listOf(query.artist, query.title)
            .filter { it.isNotBlank() }
            .joinToString(" ")
        if (searchTerm.isEmpty()) return null
        val url = endpoint(API_SEARCH).apply { addQueryParameter("q", searchTerm) }.build()
        val body = execute(url) ?: return null
        if (body.isBlank()) return null
        val tracks = parseSafely("malformed LRCLIB search response") { parseSearchResults(body) }
            .filter { it.hasLyrics }
        return selectBest(tracks, query)?.toLyrics()
    }

    private fun execute(url: HttpUrl): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "application/json")
            .get()
            .build()
        val response = try {
            client.newCall(request).execute()
        } catch (error: IOException) {
            throw LyricsError.NetworkFailure(url.host, error)
        }
        response.use {
            if (it.code == HTTP_NOT_FOUND) return null
            if (!it.isSuccessful) {
                throw LyricsError.NetworkFailure(
                    url.host,
                    IOException("unexpected LRCLIB response status ${it.code}"),
                )
            }
            return try {
                it.body.string()
            } catch (error: IOException) {
                throw LyricsError.NetworkFailure(url.host, error)
            }
        }
    }

    private fun endpoint(path: String): HttpUrl.Builder =
        baseUrl.trimEnd('/').toHttpUrl().newBuilder().addPathSegments(path.trim('/'))

    private fun parseTrack(body: String): LrclibTrack? {
        val element = json.parseToJsonElement(body)
        return (element as? JsonObject)?.toTrack()
    }

    private fun parseSearchResults(body: String): List<LrclibTrack> {
        val element = json.parseToJsonElement(body)
        val candidates = element as? JsonArray ?: return emptyList()
        return candidates.mapNotNull { (it as? JsonObject)?.toTrack() }
    }

    private fun JsonObject.toTrack(): LrclibTrack = LrclibTrack(
        trackName = stringOrNull("trackName"),
        artistName = stringOrNull("artistName"),
        duration = doubleOrNull("duration"),
        plainLyrics = stringOrNull("plainLyrics"),
        syncedLyrics = stringOrNull("syncedLyrics"),
    )

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.doubleOrNull(key: String): Double? =
        (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()

    private fun selectBest(tracks: List<LrclibTrack>, query: LyricsQuery): LrclibTrack? =
        tracks.sortedWith(
            compareBy<LrclibTrack> { relevance(it, query) }
                .thenBy { durationDelta(it, query) },
        ).firstOrNull()

    private fun relevance(track: LrclibTrack, query: LyricsQuery): Int {
        val titleMatches = track.trackName.equals(query.title, ignoreCase = true)
        val artistMatches = track.artistName.equals(query.artist, ignoreCase = true)
        return when {
            titleMatches && artistMatches -> 0
            titleMatches -> 1
            artistMatches -> 2
            else -> 3
        }
    }

    private fun durationDelta(track: LrclibTrack, query: LyricsQuery): Double {
        val expected = query.durationSeconds?.toDouble() ?: return 0.0
        val actual = track.duration ?: return Double.MAX_VALUE
        return abs(actual - expected)
    }

    private fun LrclibTrack.toLyrics(): Lyrics? {
        val synced = syncedLyrics?.takeIf { it.isNotBlank() }
        if (synced != null) {
            val parsed = parser.parse(synced)
            if (parsed.lines.isNotEmpty()) {
                return parsed.copy(
                    source = LyricsSource.LRCLIB,
                    plainText = plainLyrics?.takeIf { it.isNotBlank() },
                )
            }
        }
        val plain = plainLyrics?.takeIf { it.isNotBlank() } ?: return null
        return Lyrics(
            lines = emptyList(),
            synced = false,
            source = LyricsSource.LRCLIB,
            plainText = plain,
        )
    }

    private fun <T> parseSafely(reason: String, block: () -> T): T =
        try {
            block()
        } catch (error: SerializationException) {
            throw LyricsError.InvalidLrc(reason, error)
        }

    private data class LrclibTrack(
        val trackName: String?,
        val artistName: String?,
        val duration: Double?,
        val plainLyrics: String?,
        val syncedLyrics: String?,
    ) {
        val hasLyrics: Boolean
            get() = !plainLyrics.isNullOrBlank() || !syncedLyrics.isNullOrBlank()
    }

    private companion object {
        const val API_GET = "api/get"
        const val API_SEARCH = "api/search"
        const val HTTP_NOT_FOUND = 404
    }
}
