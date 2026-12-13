package io.prismy.core.music.newpipe

import io.prismy.core.music.AudioQuality
import io.prismy.core.music.ResolvedStream
import io.prismy.core.music.SearchFilter
import io.prismy.core.music.StreamSource
import io.prismy.core.music.Track
import io.prismy.core.music.innertube.MusicClientSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.YoutubeService
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.net.URI
import java.net.URLDecoder
import java.time.Clock
import java.time.Instant

/**
 * NewPipeExtractor fallback. All HTTP traffic (including the extractor's JS/signature
 * bootstrap) goes through the injected OkHttpClient, which is the same proxied client the
 * rest of the application uses.
 */
class NewPipeExtractorGateway(
    private val client: OkHttpClient,
    private val settings: MusicClientSettings,
    private val clock: Clock = Clock.systemUTC(),
) : NewPipeGateway {

    @Volatile
    private var service: YoutubeService? = null

    override suspend fun search(query: String, filter: SearchFilter, limit: Int): List<Track> =
        withContext(Dispatchers.IO) {
            runCatching {
                val page = youtubeService().getSearchExtractor(query).initialPage
                page.items
                    .filterIsInstance<StreamInfoItem>()
                    .take(limit)
                    .mapNotNull(::trackFromItem)
            }.getOrDefault(emptyList())
        }

    override suspend fun suggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        runCatching {
            youtubeService().suggestionExtractor.suggestionList(query)
        }.getOrDefault(emptyList())
    }

    override suspend fun track(videoId: String): Track? = withContext(Dispatchers.IO) {
        runCatching {
            val info = StreamInfo.getInfo(youtubeService(), watchUrl(videoId))
            Track(
                videoId = videoId,
                title = info.name.orEmpty(),
                artists = listOfNotNull(info.uploaderName?.takeIf { it.isNotBlank() }),
                durationSeconds = info.duration.takeIf { it > 0 }?.toInt(),
                thumbnailUrl = info.thumbnails.lastOrNull()?.url,
            )
        }.getOrNull()
    }

    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream? =
        withContext(Dispatchers.IO) {
            runCatching {
                val info = StreamInfo.getInfo(youtubeService(), watchUrl(videoId))
                val streams = info.audioStreams.filter { it.content != null }
                if (streams.isEmpty()) return@runCatching null
                val chosen = chooseStream(streams, quality)
                val url = requireNotNull(chosen.content)
                ResolvedStream(
                    videoId = videoId,
                    url = url,
                    expiresAt = expiresAt(url),
                    mimeType = if (chosen.format?.name?.contains("WEBM", ignoreCase = true) == true) {
                        "audio/webm"
                    } else {
                        "audio/mp4"
                    },
                    codec = chosen.codec,
                    bitrateKbps = chosen.averageBitrate / 1000,
                    contentLengthBytes = null,
                    itag = chosen.itag,
                    source = StreamSource.NEWPIPE,
                )
            }.getOrNull()
        }

    private fun youtubeService(): YoutubeService {
        service?.let { return it }
        synchronized(this) {
            service?.let { return it }
            NewPipe.init(
                OkHttpNewPipeDownloader(client, settings.userAgent),
                Localization(settings.hl, settings.gl),
                ContentCountry(settings.gl),
            )
            val created = YoutubeService(ServiceList.YouTube.serviceId)
            service = created
            return created
        }
    }

    private fun trackFromItem(item: StreamInfoItem): Track? {
        val videoId = videoIdFromUrl(item.url) ?: return null
        if (item.name.isNullOrBlank()) return null
        return Track(
            videoId = videoId,
            title = item.name,
            artists = listOfNotNull(item.uploaderName?.takeIf { it.isNotBlank() }),
            durationSeconds = item.duration.takeIf { it > 0 }?.toInt(),
            thumbnailUrl = item.thumbnails.lastOrNull()?.url,
        )
    }

    private fun chooseStream(streams: List<AudioStream>, quality: AudioQuality): AudioStream {
        val sorted = streams.sortedBy { stream ->
            kotlin.math.abs(stream.averageBitrate / 1000 - quality.targetKbps)
        }
        return sorted.firstOrNull { it.format?.name?.contains("WEBM", ignoreCase = true) == true }
            ?: sorted.first()
    }

    private fun videoIdFromUrl(url: String): String? =
        runCatching {
            URI(url).rawQuery?.split('&')
                ?.firstOrNull { it.startsWith("v=") }
                ?.substringAfter('=')
                ?.let { URLDecoder.decode(it, Charsets.UTF_8) }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: url.substringAfter("/watch?v=", "").takeIf { it.isNotBlank() }

    private fun expiresAt(url: String): Instant {
        val expire = runCatching {
            URI(url).rawQuery?.split('&')
                ?.firstOrNull { it.startsWith("expire=") }
                ?.substringAfter('=')
                ?.toLongOrNull()
        }.getOrNull()
        return expire?.let { Instant.ofEpochSecond(it) }
            ?: clock.instant().plusSeconds(6 * 60 * 60)
    }

    private fun watchUrl(videoId: String): String = "https://www.youtube.com/watch?v=$videoId"

    private class OkHttpNewPipeDownloader(
        private val client: OkHttpClient,
        private val userAgent: String,
    ) : Downloader() {
        override fun execute(request: Request): Response {
            val method = request.httpMethod().ifBlank { "GET" }
            val contentType = request.headers()["Content-Type"]?.firstOrNull()?.toMediaTypeOrNull()
            val builder = okhttp3.Request.Builder()
                .url(request.url())
                .method(method, request.dataToSend()?.toRequestBody(contentType))
            request.headers().forEach { (name, values) ->
                values.forEach { value -> builder.addHeader(name, value) }
            }
            if (request.headers().keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                builder.header("User-Agent", userAgent)
            }
            client.newCall(builder.build()).execute().use { response ->
                return Response(
                    response.code,
                    response.message,
                    response.headers.toMultimap(),
                    response.body.string(),
                    request.url(),
                )
            }
        }
    }
}
