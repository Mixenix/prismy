package io.prismy.core.lyrics

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * YouTube Music lyrics provider: `next(videoId)` finds the watch-next "Lyrics" tab, then
 * `browse(browseId, params)` returns the lyrics page.
 *
 * Missing tabs, empty text, malformed payloads and transport failures all yield `null` so the
 * lyrics cascade can fall through to the next provider; cancellation is rethrown so the
 * cascade still aborts correctly. The provider never builds URLs, never logs response bodies
 * and never performs network I/O itself (see [YouTubeMusicLyricsTransport]).
 *
 * Lyrics pages observed in the wild carry the text either in a `musicDescriptionShelf*`
 * renderer/model `description` runs object or in a `musicLyrics*Renderer`/`Model` variant.
 * When the extracted text contains LRC timestamps it is parsed by [LrcParser] into synced
 * (and possibly karaoke) lines; otherwise the raw text is exposed as plain lyrics.
 */
class YouTubeMusicLyricsProvider(
    private val transport: YouTubeMusicLyricsTransport,
    private val parser: LrcParser = DefaultLrcParser(),
) : LyricsProvider {

    override val source: LyricsSource = LyricsSource.YOUTUBE_MUSIC

    override suspend fun fetch(query: LyricsQuery): Lyrics? {
        val videoId = sanitizeVideoId(query.videoId) ?: return null
        val tab = requestLyricsTab(videoId) ?: return null
        requestSynced(tab)?.let { synced -> if (synced.synced) return synced }
        val payload = requestBrowse(tab) ?: return null
        val text = findLyricsText(payload) ?: return null
        return toLyrics(text)
    }

    private suspend fun requestLyricsTab(videoId: String): LyricsTab? =
        try {
            findLyricsTab(transport.next(videoId))
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (unavailable: Exception) {
            null
        }

    private suspend fun requestBrowse(tab: LyricsTab): JsonObject? =
        try {
            transport.browse(tab.browseId, tab.params)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (unavailable: Exception) {
            null
        }

    private suspend fun requestSynced(tab: LyricsTab): Lyrics? =
        try {
            transport.syncedBrowse(tab.browseId)?.let(::syncedLyrics)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (unavailable: Exception) {
            null
        }

    private fun syncedLyrics(root: JsonObject): Lyrics? {
        val lines = findFirstArray(root, "timedLyricsData") ?: return null
        val lrc = StringBuilder()
        lines.forEach { element ->
            val line = element as? JsonObject ?: return@forEach
            val milliseconds = (line["cueRange"] as? JsonObject)
                ?.string("startTimeMilliseconds")
                ?.toLongOrNull()
                ?: return@forEach
            val text = line.string("lyricLine") ?: return@forEach
            lrc.append("[%02d:%02d.%02d]%s\n".format(
                java.util.Locale.ROOT,
                milliseconds / 60_000,
                (milliseconds / 1_000) % 60,
                (milliseconds % 1_000) / 10,
                text.trim(),
            ))
        }
        if (lrc.isEmpty()) return null
        val parsed = parser.parse(lrc.toString())
        return if (parsed.synced) parsed.copy(source = LyricsSource.YOUTUBE_MUSIC) else null
    }

    private fun toLyrics(text: String): Lyrics {
        val parsed = parser.parse(text)
        if (parsed.synced) return parsed.copy(source = LyricsSource.YOUTUBE_MUSIC)
        return Lyrics(
            lines = emptyList(),
            synced = false,
            source = LyricsSource.YOUTUBE_MUSIC,
            plainText = text,
        )
    }

    private fun sanitizeVideoId(videoId: String): String? =
        videoId.takeIf { PUBLIC_VIDEO_ID.matches(it) }

    private fun findLyricsTab(root: JsonObject): LyricsTab? {
        val watchNext = firstNamedObject(root, WATCH_NEXT_TABBED_RENDERER)
        if (watchNext != null) {
            findLyricsTabIn(watchNext)?.let { return it }
        }
        // Tolerate response wrappers that differ between InnerTube clients.
        return findLyricsTabIn(root)
    }

    private fun findLyricsTabIn(scope: JsonObject): LyricsTab? =
        collectNamedObjects(scope, TAB_RENDERER)
            .asSequence()
            .mapNotNull(::lyricsTabOf)
            .firstOrNull()

    private fun lyricsTabOf(tabRenderer: JsonObject): LyricsTab? {
        val title = textOf(tabRenderer[TITLE]) ?: return null
        if (!isLyricsTitle(title)) return null
        val endpoint = (tabRenderer[ENDPOINT] as? JsonObject) ?: tabRenderer
        val browseEndpoint = (endpoint[BROWSE_ENDPOINT] as? JsonObject)
            ?: (tabRenderer[BROWSE_ENDPOINT] as? JsonObject)
            ?: return null
        val browseId = browseEndpoint.string(BROWSE_ID)?.takeIf { it.isNotBlank() } ?: return null
        val params = browseEndpoint.string(PARAMS)?.takeIf { it.isNotBlank() }
        return LyricsTab(browseId = browseId, params = params)
    }

    private fun isLyricsTitle(title: String): Boolean {
        val normalized = title.trim()
        return normalized.equals(ENGLISH_LYRICS_TITLE, ignoreCase = true) ||
            normalized.equals(RUSSIAN_LYRICS_TITLE, ignoreCase = true)
    }

    private fun findLyricsText(root: JsonObject): String? {
        var descriptionShelf: String? = null
        var lyricsRenderer: String? = null
        val pending = ArrayDeque<JsonElement>()
        pending.add(root)
        while (pending.isNotEmpty()) {
            when (val element = pending.removeFirst()) {
                is JsonObject -> element.forEach { (key, value) ->
                    val renderer = value as? JsonObject
                    if (renderer != null) {
                        if (descriptionShelf == null && isDescriptionShelfKey(key)) {
                            descriptionShelf = lyricsTextFromDescriptionShelf(renderer)
                        } else if (lyricsRenderer == null && isLyricsRendererKey(key)) {
                            lyricsRenderer = lyricsTextFromLyricsRenderer(renderer)
                        }
                    }
                    pending.add(value)
                }

                is JsonArray -> pending.addAll(element)
                else -> Unit
            }
            val shelfText = descriptionShelf
            if (shelfText != null) return shelfText
        }
        return lyricsRenderer
    }

    private fun lyricsTextFromDescriptionShelf(renderer: JsonObject): String? =
        textOf(renderer[DESCRIPTION])?.let(::normalizeLyricsText)

    private fun lyricsTextFromLyricsRenderer(renderer: JsonObject): String? {
        for (key in LYRICS_RENDERER_TEXT_KEYS) {
            val text = textOf(renderer[key]) ?: continue
            normalizeLyricsText(text)?.let { return it }
        }
        return null
    }

    private fun normalizeLyricsText(text: String): String? {
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n').trim()
        return normalized.takeIf { it.isNotBlank() }
    }

    private fun textOf(element: JsonElement?): String? = when (element) {
        null -> null
        is JsonPrimitive -> element.contentOrNull
        is JsonArray -> element.mapNotNull(::textOf).joinToString("\n").takeIf { it.isNotBlank() }
        is JsonObject -> objectTextOf(element)
    }

    private fun objectTextOf(obj: JsonObject): String? {
        obj.string(SIMPLE_TEXT)?.let { return it }
        (obj[RUNS] as? JsonArray)?.let { runs ->
            val text = runs.joinToString("") { runTextOf(it) }
            if (text.isNotBlank()) return text
        }
        obj.string(TEXT)?.let { return it }
        for (key in TEXT_CONTAINER_KEYS) {
            val nested = obj[key] ?: continue
            val text = textOf(nested)
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    private fun runTextOf(run: JsonElement): String = when (run) {
        is JsonObject -> run.string(TEXT) ?: run.string(SIMPLE_TEXT).orEmpty()
        is JsonPrimitive -> run.contentOrNull.orEmpty()
        is JsonArray -> run.mapNotNull(::textOf).joinToString("")
    }

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.contentOrNull

    private fun collectNamedObjects(root: JsonElement, key: String): List<JsonObject> {
        val result = mutableListOf<JsonObject>()
        val pending = ArrayDeque<JsonElement>()
        pending.add(root)
        while (pending.isNotEmpty()) {
            when (val element = pending.removeFirst()) {
                is JsonObject -> element.forEach { (name, value) ->
                    if (name == key) (value as? JsonObject)?.let(result::add)
                    pending.add(value)
                }

                is JsonArray -> pending.addAll(element)
                else -> Unit
            }
        }
        return result
    }

    private fun findFirstArray(root: JsonObject, key: String): JsonArray? {
        val queue = ArrayDeque<JsonElement>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            when (val element = queue.removeFirst()) {
                is JsonObject -> {
                    (element[key] as? JsonArray)?.let { return it }
                    queue.addAll(element.values)
                }
                is JsonArray -> queue.addAll(element)
                else -> Unit
            }
        }
        return null
    }

    private fun firstNamedObject(root: JsonElement, key: String): JsonObject? {
        val pending = ArrayDeque<JsonElement>()
        pending.add(root)
        while (pending.isNotEmpty()) {
            when (val element = pending.removeFirst()) {
                is JsonObject -> {
                    (element[key] as? JsonObject)?.let { return it }
                    pending.addAll(element.values)
                }

                is JsonArray -> pending.addAll(element)
                else -> Unit
            }
        }
        return null
    }

    private fun isDescriptionShelfKey(key: String): Boolean =
        isRendererKey(key) && key.contains(DESCRIPTION_SHELF_MARKER, ignoreCase = true)

    private fun isLyricsRendererKey(key: String): Boolean =
        isRendererKey(key) && key.contains(LYRICS, ignoreCase = true)

    private fun isRendererKey(key: String): Boolean =
        key.endsWith(RENDERER_SUFFIX) || key.endsWith(MODEL_SUFFIX)

    private data class LyricsTab(val browseId: String, val params: String?)

    private companion object {
        const val WATCH_NEXT_TABBED_RENDERER = "watchNextTabbedResultsRenderer"
        const val TAB_RENDERER = "tabRenderer"
        const val ENDPOINT = "endpoint"
        const val BROWSE_ENDPOINT = "browseEndpoint"
        const val BROWSE_ID = "browseId"
        const val PARAMS = "params"
        const val TITLE = "title"
        const val DESCRIPTION_SHELF_MARKER = "DescriptionShelf"
        const val DESCRIPTION = "description"
        const val RUNS = "runs"
        const val SIMPLE_TEXT = "simpleText"
        const val TEXT = "text"
        const val RENDERER_SUFFIX = "Renderer"
        const val MODEL_SUFFIX = "Model"
        const val LYRICS = "Lyrics"
        const val ENGLISH_LYRICS_TITLE = "Lyrics"
        const val RUSSIAN_LYRICS_TITLE = "Текст"

        val PUBLIC_VIDEO_ID = Regex("[A-Za-z0-9_-]{1,64}")
        val TEXT_CONTAINER_KEYS = listOf(
            "lyrics",
            "lyricsText",
            "lyricsLines",
            "description",
            "lines",
            "content",
        )
        val LYRICS_RENDERER_TEXT_KEYS = listOf(
            "lyrics",
            "lyricsText",
            "lyricsLines",
            "description",
            "lines",
            "text",
            "simpleText",
        )
    }
}
