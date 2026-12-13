package io.prismy.core.lyrics

data class KaraokeWord(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

data class LyricsLine(
    val startMs: Long,
    val endMs: Long? = null,
    val text: String,
    val words: List<KaraokeWord> = emptyList(),
) {
    val isEnhanced: Boolean get() = words.isNotEmpty()
}

enum class LyricsSource {
    LRCLIB,
    YOUTUBE_MUSIC,
    LOCAL_FILE,
}

data class Lyrics(
    val lines: List<LyricsLine>,
    val synced: Boolean,
    val source: LyricsSource,
    val plainText: String? = null,
    val language: String? = null,
    val offsetMs: Long = 0,
) {
    val hasKaraoke: Boolean get() = lines.any(LyricsLine::isEnhanced)
}

data class LyricsQuery(
    val videoId: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val durationSeconds: Int? = null,
)
