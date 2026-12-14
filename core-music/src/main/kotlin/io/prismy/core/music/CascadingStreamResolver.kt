package io.prismy.core.music

import io.prismy.core.music.newpipe.NewPipeGateway
import kotlinx.coroutines.CompletableDeferred
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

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

    private val inflight = ConcurrentHashMap<String, CompletableDeferred<ResolvedStream>>()
    private val botBackoffUntil = ConcurrentHashMap<String, Instant>()

    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream {
        cache.get(videoId)?.let { return it }
        val own = CompletableDeferred<ResolvedStream>()
        val existing = inflight.putIfAbsent(videoId, own)
        if (existing != null) return existing.await()
        try {
            val stream = resolveUncached(videoId, quality)
            own.complete(stream)
            return stream
        } catch (error: Exception) {
            own.completeExceptionally(error)
            throw error
        } finally {
            inflight.remove(videoId, own)
        }
    }

    private suspend fun resolveUncached(videoId: String, quality: AudioQuality): ResolvedStream {
        cache.get(videoId)?.let { return it }
        val attempts = mutableListOf<String>()
        val now = Instant.now(clock)
        for ((label, source) in sources()) {
            val blockedUntil = botBackoffUntil[label]
            if (blockedUntil != null && blockedUntil.isAfter(now)) {
                attempts += "$label:bot-backoff"
                continue
            }
            try {
                val stream = source(videoId, quality)
                if (stream != null) {
                    cache.put(stream)
                    return stream
                }
                attempts += "$label:empty"
            } catch (error: Exception) {
                attempts += "$label:${error::class.simpleName}"
                if (isBotCheck(error)) botBackoffUntil[label] = now.plus(BOT_BACKOFF)
            }
        }
        throw MusicError.AllStreamSourcesExhausted(videoId, attempts)
    }

    private fun isBotCheck(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is MusicError.LoginRequired) return true
            if (current.message?.contains("bot", ignoreCase = true) == true) return true
            current = current.cause
        }
        return false
    }

    private companion object {
        val BOT_BACKOFF: Duration = Duration.ofMinutes(30)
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
