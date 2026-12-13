package io.prismy.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.prismy.app.state.AppState
import io.prismy.app.ui.PrismIcon
import io.prismy.app.ui.components.EmptyState
import io.prismy.app.ui.components.MediaCard
import io.prismy.app.ui.components.Pill
import io.prismy.app.ui.components.SectionHeader
import io.prismy.app.ui.components.SkeletonBox
import io.prismy.app.ui.components.TrackRow
import io.prismy.app.ui.image.CoverImage
import io.prismy.app.ui.image.ProxiedImageLoader
import io.prismy.core.music.Album
import io.prismy.core.music.Artist
import io.prismy.core.music.Playlist
import io.prismy.core.music.SearchFilter

private val filters = listOf(
    SearchFilter.ALL to "Все",
    SearchFilter.SONGS to "Треки",
    SearchFilter.ALBUMS to "Альбомы",
    SearchFilter.ARTISTS to "Артисты",
    SearchFilter.PLAYLISTS to "Плейлисты",
)

@Composable
fun SearchScreen(
    state: AppState,
    loader: ProxiedImageLoader,
    modifier: Modifier = Modifier,
) {
    val search by state.search.state.collectAsState()
    val favorite by state.favorite.collectAsState()
    val favoriteIds by state.favoriteIds.collectAsState()
    val downloads by state.downloads.collectAsState()

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 34.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item {
            Spacer(Modifier.height(18.dp))
            Text("Поиск", style = MaterialTheme.typography.headlineLarge)
            Text(
                "Найдите треки, альбомы, артистов и плейлисты",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filters) { (filter, label) ->
                    Pill(
                        text = label,
                        selected = search.filter == filter,
                        onClick = { state.search.setFilter(filter) },
                    )
                }
            }
        }
        if (search.query.isNotBlank() && search.suggestions.isNotEmpty()) {
            item {
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(search.suggestions) { suggestion ->
                        Pill(suggestion.text) { state.search.setQuery(suggestion.text) }
                    }
                }
            }
        }
        if (search.query.isBlank()) {
            item {
                EmptyState(
                    title = "Что послушаем?",
                    description = "Введите запрос в строке сверху. Подсказки появятся через мгновение.",
                    icon = PrismIcon.SEARCH,
                )
            }
        } else {
            if (search.loading) {
                items(6) { SkeletonBox(height = 54.dp) }
            }
            search.error?.let { error ->
                item {
                    EmptyState(
                        title = "Поиск не удался",
                        description = error,
                        icon = PrismIcon.REFRESH,
                        action = { io.prismy.app.ui.components.AccentButton("Повторить", onClick = state.search::retry) },
                    )
                }
            }
            val result = search.results
            if (result != null) {
                if (result.tracks.isNotEmpty()) {
                    item { SectionHeader("Треки") }
                    items(result.tracks, key = { "track-${it.videoId}" }) { track ->
                        TrackRow(
                            track = track,
                            index = result.tracks.indexOf(track) + 1,
                            isFavorite = favoriteIds.contains(track.videoId),
                            downloading = downloads.any { it.track.videoId == track.videoId },
                            cover = {
                                CoverImage(
                                    loader = loader,
                                    videoId = track.videoId,
                                    remoteUrl = track.thumbnailUrl,
                                    modifier = Modifier.size(44.dp),
                                    shape = RoundedCornerShape(8.dp),
                                )
                            },
                            onPlay = { state.play(track, result.tracks) },
                            onFavorite = { state.toggleFavorite(track) },
                            onDownload = { state.download(track) },
                        )
                    }
                }
                if (result.albums.isNotEmpty()) {
                    item { SectionHeader("Альбомы") }
                    item {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(result.albums) { album ->
                                MediaCard(
                                    title = album.title,
                                    subtitle = album.artists.joinToString(),
                                    cover = {
                                        CoverImage(
                                            loader = loader,
                                            videoId = album.id,
                                            remoteUrl = album.thumbnailUrl,
                                            modifier = Modifier.fillMaxSize(),
                                            shape = RoundedCornerShape(14.dp),
                                        )
                                    },
                                    onClick = { state.openAlbum(album.id, album.title) },
                                )
                            }
                        }
                    }
                }
                if (result.artists.isNotEmpty()) {
                    item { SectionHeader("Артисты") }
                    items(result.artists, key = { "artist-${it.id}" }) { artist ->
                        ArtistRow(artist, loader) { state.openArtist(artist.id, artist.name) }
                    }
                }
                if (result.playlists.isNotEmpty()) {
                    item { SectionHeader("Плейлисты") }
                    items(result.playlists, key = { "playlist-${it.id}" }) { playlist ->
                        PlaylistRow(playlist, loader) { state.openPlaylist(playlist.id, playlist.title) }
                    }
                }
                if (result.tracks.isEmpty() && result.albums.isEmpty() && result.artists.isEmpty() && result.playlists.isEmpty()) {
                    item { EmptyState("Ничего не найдено", "Попробуйте другой запрос или фильтр.", icon = PrismIcon.SEARCH) }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun ArtistRow(artist: Artist, loader: ProxiedImageLoader, onClick: () -> Unit) {
    Row(Modifier.fillMaxSize().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CoverImage(
            loader = loader,
            videoId = artist.id,
            remoteUrl = artist.thumbnailUrl,
            modifier = Modifier.size(48.dp),
            shape = RoundedCornerShape(50),
        )
        Column {
            Text(artist.name, style = MaterialTheme.typography.bodyLarge)
            Text("Артист", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun PlaylistRow(playlist: Playlist, loader: ProxiedImageLoader, onClick: () -> Unit) {
    Row(Modifier.fillMaxSize().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CoverImage(
            loader = loader,
            videoId = playlist.id,
            remoteUrl = playlist.thumbnailUrl,
            modifier = Modifier.size(48.dp),
            shape = RoundedCornerShape(8.dp),
        )
        Column {
            Text(playlist.title, style = MaterialTheme.typography.bodyLarge)
            Text("Плейлист", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}
