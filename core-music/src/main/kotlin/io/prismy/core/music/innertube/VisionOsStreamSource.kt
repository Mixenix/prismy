package io.prismy.core.music.innertube

import io.prismy.core.music.AudioQuality
import io.prismy.core.music.InnerTubeStreamSource
import io.prismy.core.music.ResolvedStream
import io.prismy.core.music.StreamSource
import java.time.Clock

class VisionOsStreamSource(
    private val client: VisionOsClient,
    private val clock: Clock = Clock.systemUTC(),
) : InnerTubeStreamSource {
    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream? {
        val root = client.player(videoId) ?: return null
        if (InnerTubeFormats.status(root) != "OK") return null
        if (InnerTubeFormats.needsSignatureWork(root)) return null
        return InnerTubeFormats.parse(root, videoId, quality, StreamSource.INNERTUBE_VISIONOS, clock)
    }
}
