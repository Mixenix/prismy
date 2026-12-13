package io.prismy.core.music.innertube

import io.prismy.core.music.Album
import io.prismy.core.music.AlbumPage
import io.prismy.core.music.Artist
import io.prismy.core.music.ArtistPage
import io.prismy.core.music.HomeSection
import io.prismy.core.music.MusicApi
import io.prismy.core.music.MusicError
import io.prismy.core.music.Playlist
import io.prismy.core.music.PlaylistPage
import io.prismy.core.music.SearchFilter
import io.prismy.core.music.SearchResult
import io.prismy.core.music.SearchSuggestion
import io.prismy.core.music.Track
import io.prismy.core.music.newpipe.NewPipeGateway
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Direct InnerTube WEB_REMIX client. Any regional/empty failure is transparently retried
 * through the NewPipe gateway when one is configured.
 */
class InnerTubeMusicApi(
    private val http: InnerTubeHttp,
    private val fallback: NewPipeGateway? = null,
) : MusicApi {

    override suspend fun search(query: String, filter: SearchFilter): SearchResult {
        val tracks = try {
            val body = buildJsonObject {
                put("query", query)
                params(filter)?.let { put("params", it) }
            }
            InnerTubeParsing.parseSearchTracks(http.webPost("search", body))
        } catch (error: MusicError.RegionBlocked) {
            fallbackSearch(query, filter) ?: emptyList()
        } catch (error: MusicError.NetworkFailure) {
            fallbackSearch(query, filter) ?: throw error
        }
        val resolved = if (tracks.isEmpty()) fallbackSearch(query, filter).orEmpty() else tracks
        return SearchResult(query = query, filter = filter, tracks = resolved)
    }

    override suspend fun suggestions(query: String): List<SearchSuggestion> {
        val suggestions = try {
            val root = http.webPost(
                "music/get_search_suggestions",
                buildJsonObject { put("input", query) },
            )
            InnerTubeParsing.parseSuggestions(root)
        } catch (error: MusicError.RegionBlocked) {
            emptyList()
        } catch (error: MusicError.NetworkFailure) {
            emptyList()
        }
        return suggestions.ifEmpty {
            fallback?.suggestions(query)?.map { SearchSuggestion(it) }.orEmpty()
        }
    }

    override suspend fun home(): List<HomeSection> = browseHome()

    override suspend fun quickPicks(): List<HomeSection> = browseHome()

    override suspend fun album(albumId: String): AlbumPage {
        val root = browse(albumId)
        val title = headerTitle(root) ?: throw MusicError.NotFound(albumId)
        val tracks = InnerTubeParsing.parseSearchTracks(root)
        return AlbumPage(
            album = Album(id = albumId, title = title, thumbnailUrl = headerThumbnail(root)),
            tracks = tracks,
        )
    }

    override suspend fun artist(artistId: String): ArtistPage {
        val root = browse(artistId)
        val title = headerTitle(root) ?: throw MusicError.NotFound(artistId)
        val tracks = InnerTubeParsing.parseSearchTracks(root)
        return ArtistPage(
            artist = Artist(id = artistId, name = title, thumbnailUrl = headerThumbnail(root)),
            topTracks = tracks,
        )
    }

    override suspend fun playlist(playlistId: String): PlaylistPage {
        val root = browse(playlistId)
        val title = headerTitle(root) ?: throw MusicError.NotFound(playlistId)
        val tracks = InnerTubeParsing.parseSearchTracks(root)
        return PlaylistPage(
            playlist = Playlist(id = playlistId, title = title, thumbnailUrl = headerThumbnail(root)),
            tracks = tracks,
        )
    }

    override suspend fun track(videoId: String): Track? {
        val fromPlayer = try {
            val root = http.player(videoId, ClientProfiles.androidVr(ClientProfiles.ANDROID_VR_VERSIONS.first()))
            InnerTubeParsing.parseVideoDetails(root)
        } catch (error: MusicError) {
            null
        }
        if (fromPlayer != null) return fromPlayer
        val fromOEmbed = http.oEmbed(videoId)?.let { info ->
            Track(
                videoId = videoId,
                title = info.title,
                artists = listOfNotNull(info.artist),
                thumbnailUrl = info.thumbnailUrl,
            )
        }
        return fromOEmbed ?: fallback?.track(videoId)
    }

    override suspend fun radio(videoId: String): List<Track> = try {
        val root = http.webPost(
            "next",
            buildJsonObject {
                put("videoId", videoId)
                put("isAudioOnly", true)
            },
        )
        InnerTubeParsing.parseRadioTracks(root)
    } catch (error: MusicError) {
        emptyList()
    }

    private suspend fun browseHome(): List<HomeSection> = try {
        val root = http.webPost("browse", buildJsonObject { put("browseId", "FEmusic_home") })
        InnerTubeParsing.parseHomeSections(root)
    } catch (error: MusicError) {
        emptyList()
    }

    private suspend fun browse(browseId: String): JsonObject =
        http.webPost("browse", buildJsonObject { put("browseId", browseId) })

    private fun headerTitle(root: JsonObject): String? =
        root.collectNamedObjects("musicResponsiveHeaderRenderer").firstOrNull()
            ?.obj("title")?.runsText()
            ?: root.collectNamedObjects("musicDetailHeaderRenderer").firstOrNull()
                ?.obj("title")?.runsText()

    private fun headerThumbnail(root: JsonObject): String? {
        val header = root.collectNamedObjects("musicResponsiveHeaderRenderer").firstOrNull()
            ?: root.collectNamedObjects("musicDetailHeaderRenderer").firstOrNull()
            ?: root
        return InnerTubeParsing.lastThumbnail(header)
    }

    private suspend fun fallbackSearch(query: String, filter: SearchFilter): List<Track>? =
        fallback?.search(query, filter)

    private fun params(filter: SearchFilter): String? = when (filter) {
        SearchFilter.ALL -> null
        SearchFilter.SONGS -> "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"
        SearchFilter.ALBUMS -> "EgWKAQIYAWoKEAkQChAFEAMQBA%3D%3D"
        SearchFilter.ARTISTS -> "EgWKAQIgAWoKEAkQChAFEAMQBA%3D%3D"
        SearchFilter.PLAYLISTS -> "EgWKAQIoAWoKEAkQChAFEAMQBA%3D%3D"
        SearchFilter.VIDEOS -> "EgWKAQIQAWoKEAkQChAFEAMQBA%3D%3D"
    }
}
