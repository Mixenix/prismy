package io.prismy.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.prismy.app.state.AppState
import io.prismy.app.state.DetailContent
import io.prismy.app.state.DetailTarget
import io.prismy.app.state.LoadState
import io.prismy.app.ui.PrismIcon
import io.prismy.app.ui.components.AccentButton
import io.prismy.app.ui.components.EmptyState
import io.prismy.app.ui.components.ErrorState
import io.prismy.app.ui.components.SectionHeader
import io.prismy.app.ui.components.TrackRow
import io.prismy.app.ui.components.formatDuration
import io.prismy.app.ui.image.CoverImage
import io.prismy.app.ui.image.ProxiedImageLoader
import io.prismy.core.music.Track

@Composable
fun DetailScreen(
    state: AppState,
    loader: ProxiedImageLoader,
    modifier: Modifier = Modifier,
) {
    val target by state.detail.collectAsState()
    val content by state.detailContent.collectAsState()
    val favorite by state.favorite.collectAsState()
    val favoriteIds by state.favoriteIds.collectAsState()
    val downloads by state.downloads.collectAsState()
    val targetValue = target ?: return

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 30.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                io.prismy.app.ui.components.GhostIconButton(PrismIcon.CHEVRON_LEFT, "Назад") { state.closeDetail() }
                Spacer(Modifier.size(8.dp))
                Text(
                    when (targetValue) {
                        is DetailTarget.Album -> targetValue.title ?: "Альбом"
                        is DetailTarget.Artist -> targetValue.title ?: "Артист"
                        is DetailTarget.Playlist -> targetValue.title ?: "Плейлист"
                    },
                    style = MaterialTheme.typography.headlineMedium,
                )
            }
        }
        when (val value = content) {
            LoadState.Loading -> item { EmptyState("Загрузка...", "Получаем страницу из YouTube Music", icon = PrismIcon.REFRESH) }
            is LoadState.Failed -> item { ErrorState(value.message, onRetry = { state.openDetail(targetValue) }) }
            is LoadState.Ready -> when (val detail = value.value) {
                is DetailContent.Album -> {
                    item {
                        DetailHeader(
                            title = detail.page.album.title,
                            subtitle = detail.page.album.artists.joinToString(" · "),
                            coverId = detail.page.album.id,
                            coverUrl = detail.page.album.thumbnailUrl,
                            tracks = detail.page.tracks,
                            loader = loader,
                            state = state,
                        )
                    }
                    tracksItems(detail.page.tracks, state, loader, favoriteIds, downloads)
                }
                is DetailContent.Playlist -> {
                    item {
                        DetailHeader(
                            title = detail.page.playlist.title,
                            subtitle = detail.page.playlist.description ?: "Плейлист",
                            coverId = detail.page.playlist.id,
                            coverUrl = detail.page.playlist.thumbnailUrl,
                            tracks = detail.page.tracks,
                            loader = loader,
                            state = state,
                        )
                    }
                    tracksItems(detail.page.tracks, state, loader, favoriteIds, downloads)
                }
                is DetailContent.Artist -> {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CoverImage(
                                loader = loader,
                                videoId = detail.page.artist.id,
                                remoteUrl = detail.page.artist.thumbnailUrl,
                                modifier = Modifier.size(150.dp),
                                shape = RoundedCornerShape(50),
                            )
                            Spacer(Modifier.size(18.dp))
                            Column {
                                Text(detail.page.artist.name, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                                detail.page.artist.subscribersText?.let {
                                    Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Spacer(Modifier.height(10.dp))
                                AccentButton("Играть всё") {
                                    state.playQueue(detail.page.topTracks)
                                }
                            }
                        }
                    }
                    item { SectionHeader("Популярные треки") }
                    tracksItems(detail.page.topTracks, state, loader, favoriteIds, downloads)
                    if (detail.page.albums.isNotEmpty()) {
                        item { SectionHeader("Альбомы") }
                        items(detail.page.albums, key = { "album-${it.id}" }) { album ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CoverImage(loader, album.id, album.thumbnailUrl, Modifier.size(52.dp), RoundedCornerShape(9.dp))
                                Spacer(Modifier.size(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(album.title, style = MaterialTheme.typography.bodyLarge)
                                    Text(album.year?.toString() ?: "Альбом", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                io.prismy.app.ui.components.Pill("Открыть") { state.openAlbum(album.id, album.title) }
                            }
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(20.dp)) }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.tracksItems(
    tracks: List<Track>,
    state: AppState,
    loader: ProxiedImageLoader,
    favoriteIds: Set<String>,
    downloads: List<io.prismy.core.storage.OfflineDownload>,
) {
    items(tracks, key = { "detail-track-${it.videoId}" }) { track ->
        TrackRow(
            track = track,
            index = tracks.indexOf(track) + 1,
            isFavorite = favoriteIds.contains(track.videoId),
            downloading = downloads.any { it.track.videoId == track.videoId },
            cover = {
                CoverImage(loader, track.videoId, track.thumbnailUrl, Modifier.size(44.dp), RoundedCornerShape(8.dp))
            },
            onPlay = { state.play(track, tracks) },
            onFavorite = { state.toggleFavorite(track) },
            onDownload = { state.download(track) },
        )
    }
}

@Composable
private fun DetailHeader(
    title: String,
    subtitle: String,
    coverId: String,
    coverUrl: String?,
    tracks: List<Track>,
    loader: ProxiedImageLoader,
    state: AppState,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CoverImage(loader, coverId, coverUrl, Modifier.size(190.dp), RoundedCornerShape(18.dp))
        Spacer(Modifier.size(20.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("${tracks.size} треков · ${formatDuration(tracks.sumOf { it.durationSeconds ?: 0 })}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AccentButton("Играть всё") {
                    state.playQueue(tracks)
                }
                io.prismy.app.ui.components.Pill("Перемешать") {
                    state.playQueue(tracks.shuffled())
                }
                io.prismy.app.ui.components.Pill("Скачать всё") { state.downloadAll(tracks) }
                io.prismy.app.ui.components.Pill("Обновить") {
                    state.detail.value?.let { state.openDetail(it) }
                }
            }
        }
    }
}
