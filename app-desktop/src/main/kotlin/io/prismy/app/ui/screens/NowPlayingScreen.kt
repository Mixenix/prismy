@file:Suppress("DEPRECATION")

package io.prismy.app.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.prismy.app.state.ActiveLyric
import io.prismy.app.state.AppState
import io.prismy.app.state.LoadState
import io.prismy.app.state.LyricsTimeline
import io.prismy.app.state.NowPlayingTab
import io.prismy.app.ui.PrismIcon
import io.prismy.app.ui.components.GhostIconButton
import io.prismy.app.ui.components.formatTimeMs
import io.prismy.app.ui.image.CoverImage
import io.prismy.app.ui.image.ProxiedImageLoader
import io.prismy.app.ui.theme.ArtPalette
import io.prismy.app.ui.theme.NowPlayingBackdrop
import io.prismy.core.audio.PlaybackStatus
import io.prismy.core.audio.RepeatMode
import io.prismy.core.lyrics.Lyrics

@Composable
fun NowPlayingScreen(
    state: AppState,
    loader: ProxiedImageLoader,
    palette: ArtPalette?,
    modifier: Modifier = Modifier,
) {
    val playback by state.playback.collectAsState()
    val queue by state.queue.collectAsState()
    val lyricsState by state.lyrics.collectAsState()
    val favorite by state.favorite.collectAsState()
    val tab by state.nowPlayingTab.collectAsState()
    val track = playback.track

    Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        NowPlayingBackdrop(
            palette = palette,
            cover = rememberProxiedImageSafe(loader, track?.videoId, track?.thumbnailUrl),
            modifier = Modifier.fillMaxSize(),
        )
        Row(Modifier.fillMaxSize().padding(horizontal = 46.dp, vertical = 26.dp), horizontalArrangement = Arrangement.spacedBy(44.dp)) {
            Column(Modifier.weight(0.9f).fillMaxHeight(), verticalArrangement = Arrangement.Center) {
                Box(Modifier.fillMaxWidth().height(330.dp), contentAlignment = Alignment.Center) {
                    if (track != null) {
                        CoverImage(
                            loader = loader,
                            videoId = track.videoId,
                            remoteUrl = track.thumbnailUrl,
                            modifier = Modifier.size(330.dp),
                            shape = RoundedCornerShape(26.dp),
                        )
                    }
                }
                Spacer(Modifier.height(24.dp))
                Text(track?.title ?: "Ничего не играет", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold, maxLines = 2)
                Text(track?.artistLine.orEmpty(), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    var position by remember(playback.positionMs) { mutableStateOf(playback.positionMs) }
                    val duration = playback.durationMs.takeIf { it > 0 } ?: (track?.durationSeconds?.times(1000L) ?: 0L)
                    Text(formatTimeMs(position), style = MaterialTheme.typography.labelSmall)
                    Slider(
                        value = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                        onValueChange = { value ->
                            position = (value * duration).toLong()
                        },
                        onValueChangeFinished = { state.seekTo(position) },
                        modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                    )
                    Text(formatTimeMs(duration), style = MaterialTheme.typography.labelSmall)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GhostIconButton(
                        PrismIcon.SHUFFLE,
                        "Перемешать",
                        tint = if (queue.shuffleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    ) { state.toggleShuffle() }
                    GhostIconButton(PrismIcon.PREVIOUS, "Предыдущий") { state.previous() }
                    Box(
                        modifier = Modifier
                            .size(66.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                            .clickable { state.togglePlayPause() },
                        contentAlignment = Alignment.Center,
                    ) {
                        PrismIcon(
                            if (playback.status == PlaybackStatus.PLAYING) PrismIcon.PAUSE else PrismIcon.PLAY,
                            Modifier.size(30.dp),
                            MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                    GhostIconButton(PrismIcon.NEXT, "Следующий") { state.next() }
                    GhostIconButton(
                        PrismIcon.REPEAT,
                        "Повтор",
                        tint = if (queue.repeatMode != RepeatMode.OFF) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    ) { state.toggleRepeat() }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PrismIcon(PrismIcon.VOLUME, Modifier.size(18.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                    Slider(
                        value = playback.volumePercent / 100f,
                        onValueChange = { state.setVolume((it * 100).toInt()) },
                        modifier = Modifier.width(160.dp).padding(horizontal = 8.dp),
                    )
                    Spacer(Modifier.weight(1f))
                    if (track != null) {
                        GhostIconButton(if (favorite) PrismIcon.HEART_FILLED else PrismIcon.HEART, "Лайк") { state.toggleFavorite(track) }
                        GhostIconButton(PrismIcon.DOWNLOAD, "Скачать") { state.download(track) }
                        GhostIconButton(PrismIcon.QUEUE, "Очередь") { state.setNowPlayingTab(NowPlayingTab.QUEUE) }
                    }
                }
            }
            Column(Modifier.weight(1.1f).fillMaxHeight()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    TabPill("Текст песни", tab == NowPlayingTab.LYRICS) { state.setNowPlayingTab(NowPlayingTab.LYRICS) }
                    TabPill("Очередь", tab == NowPlayingTab.QUEUE) { state.setNowPlayingTab(NowPlayingTab.QUEUE) }
                    Spacer(Modifier.weight(1f))
                    GhostIconButton(PrismIcon.CLOSE, "Закрыть") { state.closeNowPlaying() }
                }
                Spacer(Modifier.height(18.dp))
                when (tab) {
                    NowPlayingTab.LYRICS -> LyricsPanel(lyricsState, playback.positionMs, state::seekTo)
                    NowPlayingTab.QUEUE -> QueuePanel(state)
                }
            }
        }
    }
}

@Composable
private fun TabPill(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(CircleShape)
            .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 8.dp),
    ) {
        Text(text, color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
internal fun LyricsPanel(lyricsState: LoadState<Lyrics?>, positionMs: Long, onSeek: (Long) -> Unit) {
    when (lyricsState) {
        LoadState.Loading -> Text("Загружаем текст...", color = MaterialTheme.colorScheme.onSurfaceVariant)
        is LoadState.Failed -> Text(lyricsState.message, color = MaterialTheme.colorScheme.onSurfaceVariant)
        is LoadState.Ready -> {
            val lyrics = lyricsState.value
            if (lyrics == null) {
                Text("Текст для этого трека не найден", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
            } else if (!lyrics.synced) {
                androidx.compose.foundation.rememberScrollState().let { scroll ->
                    Text(
                        plainLyricsText(lyrics),
                        modifier = Modifier.fillMaxHeight().verticalScrollSafe(scroll),
                        style = MaterialTheme.typography.titleLarge,
                        lineHeight = plainLyricsLineHeight(MaterialTheme.typography.titleLarge),
                    )
                }
            } else {
                val active = LyricsTimeline.active(lyrics, positionMs)
                val listState = rememberLazyListState()
                LaunchedEffect(active.lineIndex) {
                    if (active.lineIndex >= 0) listState.animateScrollToItem(active.lineIndex.coerceAtMost((lyrics.lines.size - 1).coerceAtLeast(0)))
                }
                LazyColumn(state = listState, modifier = Modifier.fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    itemsIndexed(lyrics.lines) { index, line ->
                        val isActive = index == active.lineIndex
                        val color by animateColorAsState(
                            if (isActive) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                        )
                        Text(
                            line.text.ifBlank { "♪" },
                            color = color,
                            style = if (isActive) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge,
                            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSeek(line.startMs) }
                                .padding(vertical = 4.dp),
                        )
                        if (isActive && line.isEnhanced) {
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                line.words.forEachIndexed { wordIndex, word ->
                                    Text(
                                        word.text,
                                        color = if (wordIndex <= (active.wordIndex ?: -1)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.verticalScrollSafe(scroll: androidx.compose.foundation.ScrollState): Modifier =
    this.then(Modifier.verticalScroll(scroll))

@Composable
private fun QueuePanel(state: AppState) {
    val queue by state.queue.collectAsState()
    LazyColumn(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        itemsIndexed(queue.items) { index, track ->
            val current = index == queue.currentIndex
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (current) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else Color.Transparent)
                    .clickable { state.play(track, queue.items) }
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("${index + 1}", Modifier.width(28.dp), style = MaterialTheme.typography.labelSmall)
                Column(Modifier.weight(1f)) {
                    Text(track.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                    Text(track.artistLine, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
                if (index > 0) io.prismy.app.ui.components.Pill("↑") { state.moveInQueue(index, index - 1) }
                if (index < queue.items.lastIndex) io.prismy.app.ui.components.Pill("↓") { state.moveInQueue(index, index + 1) }
                GhostIconButton(PrismIcon.CLOSE, "Убрать") { state.removeFromQueue(track.videoId) }
            }
        }
        item {
            val current = queue.current
            if (current != null) {
                io.prismy.app.ui.components.AccentButton("Радио / Похожие") { state.playRadio(current) }
            }
        }
    }
}

@Composable
private fun rememberProxiedImageSafe(loader: ProxiedImageLoader, videoId: String?, url: String?) =
    io.prismy.app.ui.image.rememberProxiedImage(loader, videoId, url)
