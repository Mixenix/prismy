package io.prismy.core.music.innertube

data class MusicClientSettings(
    @Volatile var gl: String = "US",
    @Volatile var hl: String = "ru",
    val userAgent: String = DEFAULT_BROWSER_USER_AGENT,
    val musicBaseUrl: String = "https://music.youtube.com",
    val youtubeBaseUrl: String = "https://www.youtube.com",
    val sessionTtlSeconds: Long = 30 * 60,
) {
    companion object {
        const val DEFAULT_BROWSER_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0.0.0 Safari/537.36"
    }
}
