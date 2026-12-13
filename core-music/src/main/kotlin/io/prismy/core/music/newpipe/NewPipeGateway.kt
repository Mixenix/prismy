package io.prismy.core.music.newpipe

import io.prismy.core.music.AudioQuality
import io.prismy.core.music.ResolvedStream
import io.prismy.core.music.SearchFilter
import io.prismy.core.music.Track

/**
 * Narrow seam around NewPipeExtractor so the region-block fallback and the stream cascade can
 * be unit-tested without touching the network.
 */
interface NewPipeGateway {
    suspend fun search(query: String, filter: SearchFilter, limit: Int = 20): List<Track>

    suspend fun suggestions(query: String): List<String>

    suspend fun track(videoId: String): Track?

    suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream?
}
