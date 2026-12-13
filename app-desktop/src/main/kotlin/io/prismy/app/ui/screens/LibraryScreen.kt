package io.prismy.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.prismy.app.state.AppState
import io.prismy.app.ui.PrismIcon
import io.prismy.app.ui.components.EmptyState
import io.prismy.app.ui.components.Pill
import io.prismy.app.ui.components.SectionHeader
import io.prismy.app.ui.components.TrackRow
import io.prismy.app.ui.components.formatDuration
import io.prismy.app.ui.image.CoverImage
import io.prismy.app.ui.image.ProxiedImageLoader
import io.prismy.core.music.Playlist
import io.prismy.core.storage.HistoryEntry
import io.prismy.core.storage.PlaylistRecord

@Composable
fun LibraryScreen(
    state: AppState,
    loader: ProxiedImageLoader,
    modifier: Modifier = Modifier,
) {
    val library by state.library.collectAsState()
    val favorite by state.favorite.collectAsState()
    val favoriteIds by state.favoriteIds.collectAsState()
    val downloads by state.downloads.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Лайки", "Плейлисты", "История")

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 34.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                Column {
                    Text("Библиотека", style = MaterialTheme.typography.headlineLarge)
                    Text("Локальные лайки, плейлисты и история", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                io.prismy.app.ui.components.AccentButton("Обновить") {
                    state.refreshLibrary()
                    state.refreshCache()
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                tabs.forEachIndexed { index, label ->
                    Pill(label, selected = tab == index, onClick = { tab = index })
                }
            }
        }
        when (tab) {
            0 -> {
                if (library.favorites.isEmpty()) {
                    item {
                        EmptyState(
                            "Лайков пока нет",
                            "Нажмите ♥ у трека или подключите YouTube Music, чтобы увидеть аккаунт.",
                            icon = PrismIcon.HEART,
                        )
                    }
                } else {
                    items(library.favorites, key = { it.videoId }) { track ->
                        TrackRow(
                            track = track,
                            isFavorite = favoriteIds.contains(track.videoId),
                            downloading = downloads.any { it.track.videoId == track.videoId },
                            cover = {
                                CoverImage(loader, track.videoId, track.thumbnailUrl, Modifier.size(44.dp), RoundedCornerShape(8.dp))
                            },
                            onPlay = { state.play(track, library.favorites) },
                            onFavorite = { state.toggleFavorite(track) },
                            onDownload = { state.download(track) },
                        )
                    }
                }
            }
            1 -> {
                if (library.playlists.isEmpty() && library.accountPlaylists.isEmpty()) {
                    item { EmptyState("Плейлистов пока нет", "Создайте плейлист или откройте плейлист YouTube Music.", icon = PrismIcon.LIBRARY) }
                }
                if (library.playlists.isNotEmpty()) {
                    item { SectionHeader("Локальные") }
                    items(library.playlists, key = { it.id }) { playlist ->
                        LocalPlaylistRow(playlist) { state.playLocalPlaylist(playlist) }
                    }
                }
                if (library.accountPlaylists.isNotEmpty()) {
                    item { SectionHeader("YouTube Music") }
                    items(library.accountPlaylists, key = { it.id }) { playlist ->
                        AccountPlaylistRow(playlist, loader) { state.openPlaylist(playlist.id, playlist.title) }
                    }
                }
            }
            else -> {
                if (library.history.isEmpty()) {
                    item { EmptyState("История пуста", "Сыгранные треки появятся здесь.", icon = PrismIcon.LIBRARY) }
                } else {
                    items(library.history, key = { it.playedAt.toString() + it.track.videoId }) { entry ->
                        HistoryRow(entry, loader) { state.play(entry.track) }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun LocalPlaylistRow(playlist: PlaylistRecord, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PrismIcon(PrismIcon.LIBRARY, Modifier.size(28.dp), MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(playlist.name, style = MaterialTheme.typography.bodyLarge)
            Text("${playlist.trackCount} треков", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun AccountPlaylistRow(playlist: Playlist, loader: ProxiedImageLoader, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(loader, playlist.id, playlist.thumbnailUrl, Modifier.size(44.dp), RoundedCornerShape(8.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(playlist.title, style = MaterialTheme.typography.bodyLarge)
            Text(playlist.description ?: "Плейлист", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun HistoryRow(entry: HistoryEntry, loader: ProxiedImageLoader, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(loader, entry.track.videoId, entry.track.thumbnailUrl, Modifier.size(44.dp), RoundedCornerShape(8.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.track.title, style = MaterialTheme.typography.bodyMedium)
            Text(entry.track.artistLine, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(formatDuration(entry.track.durationSeconds), style = MaterialTheme.typography.labelSmall)
    }
}
