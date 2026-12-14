package io.prismy.core.music

interface MusicApi {
    suspend fun search(query: String, filter: SearchFilter): SearchResult

    suspend fun suggestions(query: String): List<SearchSuggestion>

    suspend fun home(): List<HomeSection>

    suspend fun homeForChip(chip: HomeChip): List<HomeSection> = home()

    suspend fun explore(): List<HomeSection> = emptyList()

    suspend fun quickPicks(): List<HomeSection>

    suspend fun album(albumId: String): AlbumPage

    suspend fun artist(artistId: String): ArtistPage

    suspend fun playlist(playlistId: String): PlaylistPage

    suspend fun track(videoId: String): Track?

    suspend fun radio(videoId: String): List<Track>

    suspend fun likedTracks(): List<Track> = emptyList()

    suspend fun userPlaylists(): List<Playlist> = emptyList()

    suspend fun setLiked(videoId: String, liked: Boolean): Boolean = false
}

interface MusicRepository {
    suspend fun home(): List<HomeSection>

    suspend fun homeForChip(chip: HomeChip): List<HomeSection> = home()

    suspend fun explore(): List<HomeSection> = emptyList()

    suspend fun search(query: String, filter: SearchFilter = SearchFilter.ALL): SearchResult

    suspend fun suggestions(query: String): List<SearchSuggestion>

    suspend fun album(albumId: String): AlbumPage

    suspend fun artist(artistId: String): ArtistPage

    suspend fun playlist(playlistId: String): PlaylistPage

    suspend fun radio(videoId: String): List<Track>

    suspend fun likedTracks(): List<Track> = emptyList()

    suspend fun userPlaylists(): List<Playlist> = emptyList()

    suspend fun setLiked(videoId: String, liked: Boolean): Boolean = false
}

interface StreamResolver {
    suspend fun resolve(videoId: String, quality: AudioQuality = AudioQuality.STANDARD): ResolvedStream
}

interface StreamUrlCache {
    fun get(videoId: String): ResolvedStream?

    fun put(stream: ResolvedStream)

    fun invalidate(videoId: String)

    fun clear()
}

interface TrackPrefetcher {
    suspend fun prefetch(track: Track, quality: AudioQuality = AudioQuality.STANDARD)
}

/** Optional external fallback such as the system `yt-dlp` binary. */
fun interface ExternalAudioSource {
    suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream?
}

/**
 * Low-level InnerTube transport. Kept behind a port so signature obfuscation related
 * workarounds can be replaced without touching repositories.
 */
interface InnerTubeTransport {
    suspend fun post(endpoint: String, jsonBody: String): String
}
