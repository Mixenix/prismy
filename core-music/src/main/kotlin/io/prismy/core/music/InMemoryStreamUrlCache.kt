package io.prismy.core.music

import java.time.Clock
import java.util.concurrent.ConcurrentHashMap

class InMemoryStreamUrlCache(
    private val clock: Clock = Clock.systemUTC(),
) : StreamUrlCache {

    private val entries = ConcurrentHashMap<String, ResolvedStream>()

    override fun get(videoId: String): ResolvedStream? =
        entries[videoId]?.takeIf { it.expiresAt.isAfter(clock.instant()) }

    override fun put(stream: ResolvedStream) {
        entries[stream.videoId] = stream
    }

    override fun invalidate(videoId: String) {
        entries.remove(videoId)
    }

    override fun clear() {
        entries.clear()
    }
}
