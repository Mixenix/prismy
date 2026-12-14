package io.prismy.core.music

import java.time.Instant

data class Track(
    val videoId: String,
    val title: String,
    val artists: List<String> = emptyList(),
    val album: String? = null,
    val durationSeconds: Int? = null,
    val thumbnailUrl: String? = null,
    val isExplicit: Boolean = false,
    val isAvailable: Boolean = true,
) {
    val artistLine: String get() = artists.joinToString(", ")
}

data class Album(
    val id: String,
    val title: String,
    val artists: List<String> = emptyList(),
    val year: Int? = null,
    val thumbnailUrl: String? = null,
    val trackCount: Int? = null,
)

data class Artist(
    val id: String,
    val name: String,
    val thumbnailUrl: String? = null,
    val subscribersText: String? = null,
)

data class Playlist(
    val id: String,
    val title: String,
    val description: String? = null,
    val thumbnailUrl: String? = null,
    val trackCount: Int? = null,
)

sealed interface MediaItem {
    val id: String

    data class Song(val track: Track) : MediaItem {
        override val id: String get() = track.videoId
    }

    data class AlbumRef(val album: Album) : MediaItem {
        override val id: String get() = album.id
    }

    data class ArtistRef(val artist: Artist) : MediaItem {
        override val id: String get() = artist.id
    }

    data class PlaylistRef(val playlist: Playlist) : MediaItem {
        override val id: String get() = playlist.id
    }
}

data class HomeChip(
    val title: String,
    val browseId: String? = null,
    val params: String? = null,
)

data class HomeSection(
    val title: String,
    val items: List<MediaItem>,
    val chips: List<HomeChip> = emptyList(),
)

enum class SearchFilter {
    ALL,
    SONGS,
    ALBUMS,
    ARTISTS,
    PLAYLISTS,
    VIDEOS,
}

data class SearchSuggestion(
    val text: String,
    val kind: SuggestionKind = SuggestionKind.QUERY,
)

enum class SuggestionKind {
    QUERY,
    SONG,
    ALBUM,
    ARTIST,
    PLAYLIST,
}

data class SearchResult(
    val query: String,
    val filter: SearchFilter,
    val tracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val continuation: String? = null,
)

data class AlbumPage(
    val album: Album,
    val tracks: List<Track>,
    val continuation: String? = null,
)

data class ArtistPage(
    val artist: Artist,
    val topTracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
)

data class PlaylistPage(
    val playlist: Playlist,
    val tracks: List<Track>,
    val continuation: String? = null,
)

enum class AudioQuality(val targetKbps: Int) {
    ECONOMY(96),
    STANDARD(128),
    MAX(160),
}

enum class StreamSource {
    INNERTUBE_VISIONOS,
    INNERTUBE_ACCOUNT,
    INNERTUBE_ANDROID_VR,
    INNERTUBE_ANDROID_MUSIC,
    INNERTUBE_IOS,
    NEWPIPE,
    YTDLP,
}

class ResolvedStream(
    val videoId: String,
    val url: String,
    val expiresAt: Instant,
    val mimeType: String,
    val codec: String?,
    val bitrateKbps: Int,
    val contentLengthBytes: Long?,
    val itag: Int?,
    val source: StreamSource,
) {
    val isExpired: Boolean
        get() = !Instant.now().isBefore(expiresAt)

    override fun toString(): String =
        "ResolvedStream(videoId=$videoId, mimeType=$mimeType, bitrateKbps=$bitrateKbps, source=$source)"
}
