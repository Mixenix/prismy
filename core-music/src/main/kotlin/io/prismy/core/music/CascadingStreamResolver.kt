package io.prismy.core.music

import io.prismy.core.music.newpipe.NewPipeGateway
import java.time.Clock

fun interface InnerTubeStreamSource {
    suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream?
}

/**
 * Stream resolution cascade: cached URL → InnerTube mobile clients (ANDROID_VR,
 * ANDROID_MUSIC, IOS) → NewPipeExtractor → optional external yt-dlp. Step failures are
 * recorded by class name only; URLs and provider payloads never reach the log.
 */
class CascadingStreamResolver(
    private val innerTube: InnerTubeStreamSource,
    private val newPipe: NewPipeGateway? = null,
    private val external: ExternalAudioSource? = null,
    private val cache: StreamUrlCache = InMemoryStreamUrlCache(),
    private val clock: Clock = Clock.systemUTC(),
    private val visionOs: InnerTubeStreamSource? = null,
    private val account: InnerTubeStreamSource? = null,
) : StreamResolver {

    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream {
        cache.get(videoId)?.let { return it }

        val attempts = mutableListOf<String>()
        for ((label, source) in sources()) {
            try {
                val stream = source(videoId, quality)
                if (stream != null) {
                    cache.put(stream)
                    return stream
                }
                attempts += "$label:empty"
            } catch (error: Exception) {
                attempts += "$label:${error::class.simpleName}"
            }
        }
        throw MusicError.AllStreamSourcesExhausted(videoId, attempts)
    }

    private fun sources(): List<Pair<String, suspend (String, AudioQuality) -> ResolvedStream?>> =
        buildList<Pair<String, suspend (String, AudioQuality) -> ResolvedStream?>> {
            visionOs?.let { source ->
                add("visionos" to { videoId, quality -> source.resolve(videoId, quality) })
            }
            account?.let { source ->
                add("account" to { videoId, quality -> source.resolve(videoId, quality) })
            }
            add("innertube" to { videoId, quality -> innerTube.resolve(videoId, quality) })
            newPipe?.let { gateway ->
                add("newpipe" to { videoId, quality -> gateway.resolve(videoId, quality) })
            }
            external?.let { source ->
                add("external" to { videoId, quality -> source.resolve(videoId, quality) })
            }
        }
}
