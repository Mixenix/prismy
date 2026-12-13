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
    ): ResolvedStream? = InnerTubeFormats.parse(root, videoId, quality, source, clock)

}
