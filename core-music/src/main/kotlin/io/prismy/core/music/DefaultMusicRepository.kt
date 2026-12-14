package io.prismy.core.music

class DefaultMusicRepository(
    private val api: MusicApi,
) : MusicRepository {

    override suspend fun home(): List<HomeSection> = api.home()

    override suspend fun homeForChip(chip: HomeChip): List<HomeSection> = api.homeForChip(chip)

    override suspend fun explore(): List<HomeSection> = api.explore()

    override suspend fun search(query: String, filter: SearchFilter): SearchResult =
        api.search(query, filter)

    override suspend fun suggestions(query: String): List<SearchSuggestion> = api.suggestions(query)

    override suspend fun album(albumId: String): AlbumPage = api.album(albumId)

    override suspend fun artist(artistId: String): ArtistPage = api.artist(artistId)

    override suspend fun playlist(playlistId: String): PlaylistPage = api.playlist(playlistId)

    override suspend fun radio(videoId: String): List<Track> = api.radio(videoId)

    override suspend fun likedTracks(): List<Track> = api.likedTracks()

    override suspend fun userPlaylists(): List<Playlist> = api.userPlaylists()

    override suspend fun setLiked(videoId: String, liked: Boolean): Boolean = api.setLiked(videoId, liked)
}
