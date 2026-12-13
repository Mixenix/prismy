package io.prismy.core.music.innertube

import io.prismy.core.music.AudioQuality
import io.prismy.core.music.InnerTubeStreamSource
import io.prismy.core.music.ResolvedStream
import io.prismy.core.music.StreamSource
import kotlinx.serialization.json.JsonObject
import java.net.URI
import java.time.Clock
import java.time.Instant
import kotlin.math.abs

class InnerTubePlayerSource(
    private val http: InnerTubeHttp,
    private val clock: Clock = Clock.systemUTC(),
) : InnerTubeStreamSource {

    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream? {
        val profiles = buildList {
            ClientProfiles.ANDROID_VR_VERSIONS.forEach { version ->
                add(StreamSource.INNERTUBE_ANDROID_VR to ClientProfiles.androidVr(version))
            }
            add(StreamSource.INNERTUBE_ANDROID_MUSIC to ClientProfiles.androidMusic())
            add(StreamSource.INNERTUBE_IOS to ClientProfiles.ios())
        }
        for ((source, profile) in profiles) {
            val root = runCatching { http.player(videoId, profile) }.getOrNull() ?: continue
            val status = root.obj("playabilityStatus")?.string("status")
            if (status != null && status != "OK") continue
            val stream = parseFormats(root, videoId, quality, source) ?: continue
            return stream
        }
        return null
    }

    private fun parseFormats(
        root: JsonObject,
        videoId: String,
        quality: AudioQuality,
        source: StreamSource,
    ): ResolvedStream? {
        val formats = root.obj("streamingData")?.array("adaptiveFormats") ?: return null
        val candidates = formats.mapNotNull { element ->
            val format = element as? JsonObject ?: return@mapNotNull null
            val mime = format.string("mimeType") ?: return@mapNotNull null
            if (!mime.startsWith("audio/")) return@mapNotNull null
            val url = format.string("url") ?: return@mapNotNull null
            val bitrate = format.intOrNull("bitrate") ?: return@mapNotNull null
            Candidate(
                url = url,
                mimeType = mime,
                codec = CODEC.findAll(mime).lastOrNull()?.groupValues?.getOrNull(1),
                bitrateKbps = bitrate / 1000,
                contentLength = format.longOrNull("contentLength"),
                itag = format.intOrNull("itag"),
            )
        }
        val preferred = candidates.filter { candidate ->
            candidate.mimeType.contains("webm", ignoreCase = true) &&
                candidate.bitrateKbps in (quality.targetKbps - 16)..(quality.targetKbps + 32)
        }
        val pool = preferred.ifEmpty { candidates }
        val chosen = pool.minByOrNull { abs(it.bitrateKbps - quality.targetKbps) } ?: return null
        return ResolvedStream(
            videoId = videoId,
            url = chosen.url,
            expiresAt = expiresAt(chosen.url),
            mimeType = chosen.mimeType,
            codec = chosen.codec,
            bitrateKbps = chosen.bitrateKbps,
            contentLengthBytes = chosen.contentLength,
            itag = chosen.itag,
            source = source,
        )
    }

    private fun expiresAt(url: String): Instant {
        val expire = runCatching {
            URI(url).rawQuery?.split('&')
                ?.firstOrNull { it.startsWith("expire=") }
                ?.substringAfter('=')
                ?.toLongOrNull()
        }.getOrNull()
        val fromUrl = expire?.let(Instant::ofEpochSecond)
        val now = clock.instant()
        if (fromUrl == null) return now.plusSeconds(6 * 60 * 60)
        val safety = fromUrl.minusSeconds(5 * 60)
        return if (safety.isAfter(now)) safety else now.plusSeconds(60)
    }

    private data class Candidate(
        val url: String,
        val mimeType: String,
        val codec: String?,
        val bitrateKbps: Int,
        val contentLength: Long?,
        val itag: Int?,
    )

    private companion object {
        val CODEC = Regex("""codecs="([^"]+)"""")
    }
}
