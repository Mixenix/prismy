package io.prismy.core.lyrics

import kotlinx.serialization.json.JsonObject

/**
 * Narrow transport seam for [YouTubeMusicLyricsProvider].
 *
 * The implementation owns every InnerTube concern that `:core-lyrics` must not know about:
 * client profiles, credentials, proxying and URL construction. It returns already decoded
 * JSON and may throw on any transport failure; [YouTubeMusicLyricsProvider] treats such a
 * failure as "no lyrics" so a `CascadingLyricsRepository` can continue with the next
 * provider. Implementations must never log request URLs, credentials or response bodies.
 */
interface YouTubeMusicLyricsTransport {
    /** Returns the decoded InnerTube `next` (watch-next) payload for [videoId]. */
    suspend fun next(videoId: String): JsonObject

    /** Returns the decoded InnerTube `browse` payload for [browseId] and optional [params]. */
    suspend fun browse(browseId: String, params: String?): JsonObject

    /**
     * The same lyrics page as asked by YouTube Music's Android app; only that answer carries
     * `timedLyricsData`. Returns null when the implementation has no Android transport.
     */
    suspend fun syncedBrowse(browseId: String): JsonObject? = null
}
