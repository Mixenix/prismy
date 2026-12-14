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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import io.prismy.app.state.AppState
import io.prismy.app.state.LoadState
import io.prismy.app.ui.PrismIcon
import io.prismy.app.ui.components.EmptyState
import io.prismy.app.ui.components.ErrorState
import io.prismy.app.ui.components.MediaCard
import io.prismy.app.ui.components.GlassCard
import io.prismy.app.ui.components.Pill
import io.prismy.app.ui.components.SectionHeader
import io.prismy.app.ui.components.SkeletonBox
import io.prismy.app.ui.components.formatDuration
import io.prismy.app.ui.image.CoverImage
import io.prismy.app.ui.image.ProxiedImageLoader
import io.prismy.core.music.MediaItem
import io.prismy.core.music.Track

@Composable
fun HomeScreen(
    state: AppState,
    loader: ProxiedImageLoader,
    modifier: Modifier = Modifier,
) {
    val home by state.home.collectAsState()
    val exploreHome by state.exploreHome.collectAsState()
    val homeExplore by state.homeExplore.collectAsState()
    val activeChip by state.activeChip.collectAsState()
    val library by state.library.collectAsState()
    val account by state.account.collectAsState()
    val playback by state.playback.collectAsState()
    val vpnBanner by state.vpnBanner.collectAsState()
    val greeting = remember { rememberGreeting() }

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 34.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item {
            Spacer(Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text(
                        "Добрый ${greeting}",
                        style = MaterialTheme.typography.headlineLarge,
                    )
                    Text(
                        when (account) {
                            is io.prismy.core.music.auth.GoogleAccountStatus.Authenticated ->
                                "Персональные рекомендации включены"
                            io.prismy.core.music.auth.GoogleAccountStatus.Anonymous ->
                                "Анонимный режим — подключите аккаунт в настройках"
                            is io.prismy.core.music.auth.GoogleAccountStatus.SessionExpired ->
                                "Сессия истекла — импортируйте cookies заново"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Pill("Для вас", selected = !homeExplore, onClick = { state.setHomeExplore(false) })
                    Pill("Обзор и новинки", selected = homeExplore, onClick = { state.setHomeExplore(true) })
                    io.prismy.app.ui.components.GhostIconButton(PrismIcon.REFRESH, "Обновить", Modifier.size(40.dp)) {
                        state.refreshHome()
                    }
                }
            }
        }

        vpnBanner?.let { banner ->
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(banner, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
                        Pill("Открыть VPN") { state.openVpnDialog() }
                    }
                }
            }
        }

        when (val value = if (homeExplore) exploreHome else home) {
            LoadState.Loading -> {
                items(4) {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        repeat(4) {
                            SkeletonBox(Modifier.size(168.dp, 190.dp), height = 190.dp, width = 168.dp)
                        }
                    }
                }
            }
            is LoadState.Failed -> item {
                ErrorState(value.message, onRetry = state::refreshHome)
            }
            is LoadState.Ready -> {
                val chips = value.value.flatMap { it.chips }.distinctBy { it.title }
                if (chips.isNotEmpty()) {
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            chips.forEach { chip ->
                                Pill(chip.title, selected = activeChip?.title == chip.title, onClick = { state.selectHomeChip(chip) })
                            }
                        }
                    }
                }
                if (value.value.isEmpty()) {
                    item {
                        EmptyState(
                            title = "Главная пока пуста",
                            description = "Проверьте подключение VPN и обновите рекомендации.",
                            icon = PrismIcon.HOME,
                            action = { io.prismy.app.ui.components.AccentButton("Обновить", onClick = state::refreshHome) },
                        )
                    }
                } else {
                    value.value.forEach { section ->
                        item(key = "section-${section.title}") {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                SectionHeader(section.title)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(section.items, key = { "${it.id}-${it.hashCode()}" }) { item ->
                                        HomeMediaCard(item, loader, state)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (library.history.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionHeader("Недавнее", "История прослушиваний")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(library.history.take(20), key = { it.playedAt.toString() + it.track.videoId }) { entry ->
                            TrackCard(entry.track, loader, state)
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(10.dp))
            playback.track?.let { track ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Сейчас играет: ${track.title} · ${formatDuration(track.durationSeconds)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun HomeMediaCard(item: MediaItem, loader: ProxiedImageLoader, state: AppState) {
    val title: String
    val subtitle: String?
    val id: String
    val url: String?
    val onOpen: () -> Unit
    when (item) {
        is MediaItem.Song -> {
            title = item.track.title
            subtitle = item.track.artistLine.ifBlank { null }
            id = item.track.videoId
            url = item.track.thumbnailUrl
            onOpen = { state.play(item.track) }
        }
        is MediaItem.AlbumRef -> {
            title = item.album.title
            subtitle = "Альбом"
            id = item.album.id
            url = item.album.thumbnailUrl
            onOpen = { state.openAlbum(item.album.id, item.album.title) }
        }
        is MediaItem.ArtistRef -> {
            title = item.artist.name
            subtitle = "Артист"
            id = item.artist.id
            url = item.artist.thumbnailUrl
            onOpen = { state.openArtist(item.artist.id, item.artist.name) }
        }
        is MediaItem.PlaylistRef -> {
            title = item.playlist.title
            subtitle = "Плейлист"
            id = item.playlist.id
            url = item.playlist.thumbnailUrl
            onOpen = { state.openPlaylist(item.playlist.id, item.playlist.title) }
        }
    }
    MediaCard(
        title = title,
        subtitle = subtitle,
        cover = {
            CoverImage(
                loader = loader,
                videoId = id,
                remoteUrl = url,
                modifier = Modifier.fillMaxSize(),
                shape = RoundedCornerShape(16.dp),
            )
        },
        onClick = onOpen,
    )
}

@Composable
private fun TrackCard(track: Track, loader: ProxiedImageLoader, state: AppState) {
    MediaCard(
        title = track.title,
        subtitle = track.artistLine,
        cover = {
            CoverImage(
                loader = loader,
                videoId = track.videoId,
                remoteUrl = track.thumbnailUrl,
                modifier = Modifier.fillMaxSize(),
                shape = RoundedCornerShape(16.dp),
            )
        },
        onClick = { state.play(track) },
    )
}

private fun rememberGreeting(): String {
    val hour = java.time.LocalTime.now().hour
    return when (hour) {
        in 5..11 -> "утро"
        in 12..17 -> "день"
        else -> "вечер"
    }
}
