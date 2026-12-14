package io.prismy.core.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

/**
 * Warms the stream URL cache ahead of playback. Calls never suspend on the network and never
 * duplicate an in-flight resolve for the same track; failures are intentionally swallowed.
 */
class DefaultTrackPrefetcher(
    private val resolver: StreamResolver,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val maxConcurrent: Int = 2,
    private val yieldToPlaying: suspend () -> Unit = {},
) : TrackPrefetcher {

    private val semaphore = Semaphore(maxConcurrent.coerceAtLeast(1))
    private val inFlight = ConcurrentHashMap<String, Job>()

    override suspend fun prefetch(track: Track, quality: AudioQuality) {
        if (inFlight.containsKey(track.videoId)) return
        val job = scope.launch {
            try {
                yieldToPlaying()
                semaphore.withPermit {
                    runCatching { resolver.resolve(track.videoId, quality) }
                }
            } finally {
                inFlight.remove(track.videoId)
            }
        }
        val previous = inFlight.putIfAbsent(track.videoId, job)
        if (previous != null) job.cancel()
    }
}
