package io.prismy.core.lyrics

import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

class CascadingLyricsRepository(
    private val providers: List<LyricsProvider>,
    store: (String, Lyrics) -> Unit = { _, _ -> },
) : LyricsRepository {

    private val persist = store
    private val cache = ConcurrentHashMap<String, Lyrics>()

    override suspend fun find(query: LyricsQuery): Lyrics? {
        cache[query.videoId]?.let { return it }
        for (provider in providers) {
            val lyrics = try {
                provider.fetch(query)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (unavailable: Exception) {
                null
            }
            if (lyrics != null) {
                store(query.videoId, lyrics)
                return lyrics
            }
        }
        return null
    }

    override fun cached(videoId: String): Lyrics? = cache[videoId]

    override fun store(videoId: String, lyrics: Lyrics) {
        cache[videoId] = lyrics
        persist(videoId, lyrics)
    }

    override fun invalidate(videoId: String) {
        cache.remove(videoId)
    }
}
