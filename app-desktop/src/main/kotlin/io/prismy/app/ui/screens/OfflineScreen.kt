package io.prismy.app.ui.screens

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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.prismy.app.state.AppState
import io.prismy.app.ui.PrismIcon
import io.prismy.app.ui.components.EmptyState
import io.prismy.app.ui.components.GlassCard
import io.prismy.app.ui.components.SectionHeader
import io.prismy.app.ui.components.formatBytes
import io.prismy.app.ui.components.formatDuration
import io.prismy.core.storage.CacheEntry
import io.prismy.core.storage.DownloadState
import io.prismy.core.storage.OfflineDownload

@Composable
fun OfflineScreen(state: AppState, modifier: Modifier = Modifier) {
    val downloads by state.downloads.collectAsState()
    val pinned by state.pinned.collectAsState()
    val stats by state.cacheStats.collectAsState()
    val root by state.cacheRoot.collectAsState()
    val available by state.cacheAvailable.collectAsState()
    val preferences by state.preferences.collectAsState()
    LaunchedEffect(Unit) { state.refreshCache() }
    val autoCache by state.autoCache.collectAsState()
    var filter by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0) }

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 34.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Оффлайн", style = MaterialTheme.typography.headlineLarge)
                    Text("Скачанные треки, автокэш и активные загрузки", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                io.prismy.app.ui.components.Pill(
                    if (preferences.offlineMode) "Оффлайн-режим: вкл" else "Оффлайн-режим: выкл",
                    selected = preferences.offlineMode,
                    onClick = { state.setOfflineMode(!preferences.offlineMode) },
                )
            }
        }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(18.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    PrismIcon(PrismIcon.OFFLINE, Modifier.size(30.dp), MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(root.toString(), style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                        Text(
                            "Автокэш: ${formatBytes(stats?.autoCacheBytes ?: 0)} · Оффлайн: ${formatBytes(stats?.pinnedBytes ?: 0)}" +
                                " · Свободно: ${stats?.freeDiskBytes?.let(::formatBytes) ?: "—"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    io.prismy.app.ui.components.GhostIconButton(PrismIcon.REFRESH, "Обновить", Modifier.size(36.dp)) {
                        state.refreshCache()
                    }
                }
            }
        }
        if (!available) {
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    Text(
                        "Папка кэша временно недоступна. Оффлайн-треки не удалены; проверьте диск и обновите.",
                        Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        if (!preferences.autoCacheEnabled) {
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    Text(
                        "Автокэш выключен в настройках; оффлайн-загрузки продолжают работать.",
                        Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Все локальные", "Скачанные", "Автокэш").forEachIndexed { index, label ->
                    io.prismy.app.ui.components.Pill(label, selected = filter == index, onClick = { filter = index })
                }
                io.prismy.app.ui.components.Pill("Очистить автокэш") { state.clearAutoCache() }
            }
        }
        item { SectionHeader("Активные загрузки") }
        val active = downloads.filter { it.state == DownloadState.QUEUED || it.state == DownloadState.DOWNLOADING }
        if (active.isEmpty()) {
            item {
                Text("Нет активных загрузок", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        } else {
            items(active, key = { it.track.videoId }) { item ->
                DownloadRow(item) { state.cancelDownload(item.track.videoId) }
            }
        }
        item { SectionHeader(if (filter == 2) "Автокэш" else "Скачано (pinned)") }
        if (filter == 2) {
            if (autoCache.isEmpty()) {
                item { EmptyState("Автокэш пуст", "Включите автокэширование и послушайте треки.", icon = PrismIcon.DOWNLOAD) }
            } else {
                items(autoCache, key = { it.videoId }) { entry ->
                    PinnedRow(entry, onPlay = { state.playCached(entry) }, onRemove = { state.pin(entry) }, auto = true)
                }
            }
        } else if (pinned.isEmpty()) {
            item {
                EmptyState(
                    "Оффлайн-треков нет",
                    "Скачайте трек кнопкой загрузки или альбом целиком.",
                    icon = PrismIcon.DOWNLOAD,
                )
            }
        } else {
            items(pinned, key = { it.videoId }) { entry ->
                PinnedRow(entry, onPlay = { state.playCached(entry) }, onRemove = { state.unpin(entry) })
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun DownloadRow(item: OfflineDownload, onCancel: () -> Unit) {
    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(item.track.title, style = MaterialTheme.typography.bodyMedium)
                    Text(item.track.artistLine, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    when (item.state) {
                        DownloadState.QUEUED -> "В очереди"
                        DownloadState.DOWNLOADING -> "${item.progressPercent}%"
                        DownloadState.FAILED -> "Ошибка"
                        DownloadState.CANCELLED -> "Отменено"
                        DownloadState.COMPLETED -> "Готово"
                    },
                    style = MaterialTheme.typography.labelMedium,
                )
                Spacer(Modifier.width(8.dp))
                io.prismy.app.ui.components.GhostIconButton(PrismIcon.CLOSE, "Отменить", Modifier.size(28.dp), onClick = onCancel)
            }
            if (item.state == DownloadState.DOWNLOADING) {
                LinearProgressIndicator(progress = { item.progressPercent / 100f }, modifier = Modifier.fillMaxWidth())
            }
            item.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun PinnedRow(entry: CacheEntry, onPlay: () -> Unit, onRemove: () -> Unit, auto: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(entry.title, style = MaterialTheme.typography.bodyMedium)
            Text(
                "${entry.artist} · ${formatDuration(entry.durationMs?.let { (it / 1000).toInt() })} · ${formatBytes(entry.sizeBytes)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        io.prismy.app.ui.components.GhostIconButton(PrismIcon.PLAY, "Играть", Modifier.size(32.dp), onClick = onPlay)
        io.prismy.app.ui.components.GhostIconButton(
            icon = PrismIcon.DOWNLOAD,
            if (auto) "Закрепить (Pin)" else "Снять с оффлайн",
            Modifier.size(32.dp),
            onClick = onRemove,
        )
    }
}
