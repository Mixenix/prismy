package io.prismy.core.music.innertube

import io.prismy.core.music.HomeSection
import io.prismy.core.music.MediaItem
import io.prismy.core.music.SearchSuggestion
import io.prismy.core.music.Track
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

internal object InnerTubeParsing {
    private val durationPattern = Regex("""^\d{1,2}(:\d{2}){1,2}$""")
    private const val SEPARATOR = "•"

    fun parseSearchTracks(root: JsonObject): List<Track> =
        root.collectNamedObjects("musicResponsiveListItemRenderer").mapNotNull(::trackFromRenderer)

    fun parseSuggestions(root: JsonObject): List<SearchSuggestion> =
        root.collectNamedObjects("searchSuggestionRenderer")
            .mapNotNull { renderer -> renderer.obj("suggestion")?.runsText()?.takeIf { it.isNotBlank() } }
            .distinct()
            .map { SearchSuggestion(it) }

    fun parseHomeSections(root: JsonObject): List<HomeSection> =
        root.collectNamedObjects("musicCarouselShelfRenderer").mapNotNull { shelf ->
            val header = shelf.collectNamedObjects("musicCarouselShelfBasicHeaderRenderer").firstOrNull()
            val title = header?.obj("title")?.runsText()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val items = shelf.collectNamedObjects("musicResponsiveListItemRenderer")
                .mapNotNull(::trackFromRenderer)
                .map(MediaItem::Song)
            if (items.isEmpty()) null else HomeSection(title, items)
        }

    fun parseRadioTracks(root: JsonObject): List<Track> =
        root.collectNamedObjects("playlistPanelVideoRenderer").mapNotNull { renderer ->
            val videoId = renderer.string("videoId") ?: return@mapNotNull null
            val title = renderer.obj("title")?.runsText()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val artistLine = (renderer.obj("longBylineText") ?: renderer.obj("shortBylineText"))
                ?.runsText()
                .orEmpty()
            Track(
                videoId = videoId,
                title = title,
                artists = artistNames(artistLine),
                durationSeconds = renderer.obj("lengthText")?.runsText()?.let(::durationSeconds),
                thumbnailUrl = lastThumbnail(renderer),
            )
        }

    fun parseVideoDetails(root: JsonObject): Track? {
        val details = root.obj("videoDetails") ?: return null
        val videoId = details.string("videoId") ?: return null
        val title = details.string("title") ?: return null
        return Track(
            videoId = videoId,
            title = title,
            artists = details.string("author")?.let(::artistNames).orEmpty(),
            durationSeconds = details.longOrNull("lengthSeconds")?.toInt(),
            thumbnailUrl = details.obj("thumbnail")
                ?.array("thumbnails")
                ?.lastUrl(),
        )
    }

    fun durationSeconds(text: String): Int? {
        if (!durationPattern.matches(text.trim())) return null
        val parts = text.trim().split(':').mapNotNull(String::toIntOrNull)
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> null
        }
    }

    private fun trackFromRenderer(renderer: JsonObject): Track? {
        val videoId = renderer.obj("playlistItemData")?.string("videoId")
            ?: renderer.collectNamedObjects("watchEndpoint").firstOrNull()?.string("videoId")
            ?: return null
        val columns = renderer.array("flexColumns")
            ?.mapNotNull { column ->
                column.asObjectOrNull()
                    ?.obj("musicResponsiveListItemFlexColumnRenderer")
                    ?.obj("text")
                    ?.runsText()
            }.orEmpty()
        val title = columns.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return null
        val subtitleSegments = columns.getOrNull(1)
            ?.split(SEPARATOR)
            ?.map(String::trim)
            ?.filter(String::isNotBlank)
            .orEmpty()
        val duration = subtitleSegments.lastOrNull()?.let(::durationSeconds)
        val album = subtitleSegments
            .drop(1)
            .firstOrNull { segment -> durationSeconds(segment) == null && !segment.endsWith("plays") }
        val artistLine = subtitleSegments.firstOrNull { segment ->
            durationSeconds(segment) == null && !segment.endsWith("plays")
        }.orEmpty()
        return Track(
            videoId = videoId,
            title = title,
            artists = artistNames(artistLine),
            album = album,
            durationSeconds = duration,
            thumbnailUrl = lastThumbnail(renderer),
        )
    }

    private fun artistNames(line: String): List<String> =
        line.split(" & ", ", ")
            .map(String::trim)
            .filter(String::isNotBlank)

    internal fun lastThumbnail(element: JsonObject): String? {
        var last: String? = null
        fun visit(value: kotlinx.serialization.json.JsonElement) {
            when (value) {
                is JsonObject -> value.forEach { (key, child) ->
                    if (key == "thumbnails") (child as? JsonArray)?.lastUrl()?.let { last = it }
                    visit(child)
                }
                is JsonArray -> value.forEach(::visit)
                else -> Unit
            }
        }
        visit(element)
        return last
    }

    private fun JsonArray.lastUrl(): String? =
        lastOrNull()?.asObjectOrNull()?.let { it["url"] as? JsonPrimitive }?.contentOrNull
}
