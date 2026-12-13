package io.prismy.core.lyrics

interface LrcParser {
    fun parse(lrcText: String): Lyrics
}

interface LyricsProvider {
    val source: LyricsSource

    suspend fun fetch(query: LyricsQuery): Lyrics?
}

interface LyricsRepository {
    suspend fun find(query: LyricsQuery): Lyrics?

    fun cached(videoId: String): Lyrics?

    fun store(videoId: String, lyrics: Lyrics)

    fun invalidate(videoId: String)
}
