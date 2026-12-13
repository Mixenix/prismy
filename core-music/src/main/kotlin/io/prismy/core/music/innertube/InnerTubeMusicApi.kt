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
    private val authProvider: io.prismy.core.music.auth.GoogleAuthProvider? = null,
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
        val browseId = when {
            playlistId.startsWith("VL") -> playlistId
            playlistId.startsWith("FEmusic") -> playlistId
            playlistId.startsWith("MPRE") -> playlistId
            else -> "VL$playlistId"
        }
        val root = browse(browseId)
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

    override suspend fun likedTracks(): List<Track> {
        if (authProvider?.status() !is io.prismy.core.music.auth.GoogleAccountStatus.Authenticated) {
            return emptyList()
        }
        return try {
            val liked = browseAll("VLLM", 600, InnerTubeParsing::parseSearchTracks)
            if (liked.isNotEmpty()) liked else browseAll("FEmusic_liked_videos", 600, InnerTubeParsing::parseSearchTracks)
        } catch (_: MusicError) {
            emptyList()
        }
    }

    override suspend fun userPlaylists(): List<Playlist> {
        if (authProvider?.status() !is io.prismy.core.music.auth.GoogleAccountStatus.Authenticated) {
            return emptyList()
        }
        return try {
            browseAll("FEmusic_liked_playlists", 20, InnerTubeParsing::parsePlaylists)
        } catch (_: MusicError) {
            emptyList()
        }
    }

    override suspend fun setLiked(videoId: String, liked: Boolean): Boolean {
        if (authProvider?.status() !is io.prismy.core.music.auth.GoogleAccountStatus.Authenticated) {
            return false
        }
        return try {
            http.webPost(
                if (liked) "like/like" else "like/removelike",
                buildJsonObject { put("target", buildJsonObject { put("videoId", videoId) }) },
            )
            true
        } catch (_: MusicError) {
            false
        }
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

    private suspend fun <T> browseAll(
        browseId: String,
        limit: Int,
        parse: (JsonObject) -> List<T>,
    ): List<T> {
        val result = mutableListOf<T>()
        var root = browse(browseId)
        var pages = 0
        while (pages < 25) {
            result += parse(root)
            val token = InnerTubeParsing.continuationToken(root) ?: break
            if (result.size >= limit) break
            root = http.webPost("browse", buildJsonObject { put("continuation", token) })
            pages++
        }
        return result.take(limit)
    }

    private suspend fun browseHome(): List<HomeSection> = try {
        val root = http.webPost("browse", buildJsonObject { put("browseId", "FEmusic_home") })
        InnerTubeParsing.parseHomeSections(root)
    } catch (error: MusicError) {
        emptyList()
    }

    private suspend fun browse(browseId: String): JsonObject =
        http.webPost("browse", buildJsonObject { put("browseId", browseId) })

    private fun headerTitle(root: JsonObject): String? {
        val keys = listOf(
            "musicResponsiveHeaderRenderer",
            "musicImmersiveHeaderRenderer",
            "musicVisualHeaderRenderer",
            "musicDetailHeaderRenderer",
            "musicEditablePlaylistDetailHeaderRenderer",
        )
        keys.forEach { key ->
            root.collectNamedObjects(key).firstOrNull()
                ?.obj("title")?.runsText()?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }
        return root.collectNamedObjects("musicResponsiveHeaderRenderer").firstOrNull()
            ?.obj("title")?.runsText()
    }

    private fun headerThumbnail(root: JsonObject): String? {
        val keys = listOf(
            "musicResponsiveHeaderRenderer",
            "musicImmersiveHeaderRenderer",
            "musicVisualHeaderRenderer",
            "musicDetailHeaderRenderer",
            "musicEditablePlaylistDetailHeaderRenderer",
        )
        keys.forEach { key ->
            val header = root.collectNamedObjects(key).firstOrNull()
            InnerTubeParsing.lastThumbnail(header ?: return@forEach)?.let { return it }
        }
        return InnerTubeParsing.lastThumbnail(root)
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
