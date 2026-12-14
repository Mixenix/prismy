@file:Suppress("DEPRECATION")

package io.prismy.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import io.prismy.app.ui.text.ShortcutTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.prismy.app.AppTheme
import io.prismy.app.state.AppState
import io.prismy.app.ui.PrismIcon
import io.prismy.app.ui.components.AccentButton
import io.prismy.app.ui.components.GlassCard
import io.prismy.app.ui.components.Pill
import io.prismy.app.ui.components.SectionHeader
import io.prismy.app.ui.components.formatBytes
import io.prismy.app.ui.components.formatSubscriptionDate
import io.prismy.core.audio.EqualizerSettings
import io.prismy.core.music.AudioQuality
import io.prismy.core.music.auth.GoogleAccountStatus
import io.prismy.core.vpn.VpnState

@Composable
fun SettingsScreen(state: AppState, modifier: Modifier = Modifier) {
    val preferences by state.preferences.collectAsState()
    val account by state.account.collectAsState()
    val vpnState by state.vpnState.collectAsState()
    val locations by state.locations.collectAsState()
    val subscription by state.subscription.collectAsState()
    val pings by state.pings.collectAsState()
    val pinging by state.pinging.collectAsState()
    val cacheStats by state.cacheStats.collectAsState()
    val cacheRoot by state.cacheRoot.collectAsState()
    var gl by remember { mutableStateOf(preferences.gl) }
    var hl by remember { mutableStateOf(preferences.hl) }

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 34.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item {
            Spacer(Modifier.height(18.dp))
            Text("Настройки", style = MaterialTheme.typography.headlineLarge)
            Text("VPN, аккаунт, хранилище, внешний вид и аудио", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        item { SectionHeader("VPN (Happ)") }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    subscription?.let { sub ->
                        Text(sub.metadata.title ?: "Подписка без названия", style = MaterialTheme.typography.titleMedium)
                        sub.metadata.announce?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        val info = sub.metadata.userInfo
                        if (info != null) {
                            Text(
                                "Трафик: ${info.usedBytes?.let(::formatBytes) ?: "—"} / ${info.totalBytes?.let(::formatBytes) ?: "—"}" +
                                    " · до ${formatSubscriptionDate(info.expireEpochSeconds)}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        sub.metadata.supportUrl?.let { url ->
                            Text(url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                    } ?: Text("Подписка не импортирована", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val xray = state.container.xrayBinary
                    Text(
                        if (xray != null) {
                            "Xray: $xray" + (state.container.xrayAssets?.let { " · assets: $it" } ?: " · assets: рядом с бинарником")
                        } else {
                            "Xray не найден. Проверьте tools/xray или XRAY_BINARY."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (xray != null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    )
                    state.container.ytDlpBinary?.let { binary ->
                        Text("yt-dlp: $binary", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        AccentButton("Импортировать happ://") { state.openVpnDialog() }
                        io.prismy.app.ui.components.Pill("Обновить", onClick = state::refreshSubscription)
                        io.prismy.app.ui.components.Pill(
                            "Пинг всех",
                            onClick = state::pingAll,
                            selected = pinging,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Force Proxy All", Modifier.weight(1f))
                        Switch(checked = preferences.forceProxyAll, onCheckedChange = state::setForceProxyAll)
                    }
                    if (preferences.forceProxyAll) {
                        Text(
                            "Изменение вступит в силу при следующем подключении/перезапуске.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AccentButton("Direct") { state.useDirect() }
                        Text(
                            when (vpnState) {
                                is VpnState.Running -> "Подключено: ${(vpnState as VpnState.Running).location.remarks}"
                                is VpnState.Starting -> "Подключение..."
                                is VpnState.Direct -> "Direct"
                                is VpnState.Failed -> "Ошибка VPN"
                                else -> "Не подключено"
                            },
                            modifier = Modifier.align(Alignment.CenterVertically),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (locations.isNotEmpty()) {
                        Text("Локации", style = MaterialTheme.typography.labelLarge)
                        Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                            locations.forEach { location ->
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { state.connect(location.id) }
                                        .padding(horizontal = 10.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(location.remarks, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                                    val ping = pings[location.id]
                                    Text(
                                        ping?.let { "$it мс" } ?: (location.lastPingMs?.let { "$it мс" } ?: "—"),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item { SectionHeader("Аккаунт YouTube Music") }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        when (account) {
                            GoogleAccountStatus.Anonymous -> "Анонимный режим"
                            is GoogleAccountStatus.Authenticated -> "Вошёл как ${(account as GoogleAccountStatus.Authenticated).accountName ?: "YouTube Music"}"
                            is GoogleAccountStatus.SessionExpired -> "Сессия истекла"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AccentButton("Импортировать cookies") { state.openAccountDialog() }
                        io.prismy.app.ui.components.Pill("Выйти") { state.logoutAccount() }
                    }
                    Text("Регион и язык контента", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ShortcutTextField(
                            value = gl,
                            onValueChange = { gl = it.take(2).uppercase() },
                            label = "gl",
                            state = state,
                            modifier = Modifier.width(110.dp),
                        )
                        ShortcutTextField(
                            value = hl,
                            onValueChange = { hl = it.take(5) },
                            label = "hl",
                            state = state,
                            modifier = Modifier.width(110.dp),
                        )
                        AccentButton("Сохранить") { state.saveRegion(gl, hl) }
                    }
                }
            }
        }

        item { SectionHeader("Хранилище и оффлайн") }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(cacheRoot.toString(), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Автокэш: ${formatBytes(cacheStats?.autoCacheBytes ?: 0)} · " +
                            "Оффлайн: ${formatBytes(cacheStats?.pinnedBytes ?: 0)} · " +
                            "Свободно: ${cacheStats?.freeDiskBytes?.let(::formatBytes) ?: "—"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text("Лимит автокэша", style = MaterialTheme.typography.labelLarge)
                    val limits = listOf(
                        1L * 1024 * 1024 * 1024 to "1 ГБ",
                        2L * 1024 * 1024 * 1024 to "2 ГБ",
                        5L * 1024 * 1024 * 1024 to "5 ГБ",
                        10L * 1024 * 1024 * 1024 to "10 ГБ",
                        Long.MAX_VALUE to "Без лимита",
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        limits.forEach { (bytes, label) ->
                            Pill(
                                label,
                                selected = preferences.cacheLimitBytes == bytes,
                                onClick = { state.saveCacheLimit(bytes) },
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Автокэшировать прослушанные треки", Modifier.weight(1f))
                        Switch(checked = preferences.autoCacheEnabled, onCheckedChange = state::setAutoCacheEnabled)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Оффлайн-режим (только локальная музыка)", Modifier.weight(1f))
                        Switch(checked = preferences.offlineMode, onCheckedChange = state::setOfflineMode)
                    }
                    Text("Качество аудио", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AudioQuality.entries.forEach { quality ->
                            Pill(
                                quality.name,
                                selected = preferences.audioQuality == quality,
                                onClick = { state.setAudioQuality(quality) },
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AccentButton("Сменить папку") { state.openCacheDialog() }
                        io.prismy.app.ui.components.Pill("Открыть в файловом менеджере") {
                            if (!io.prismy.app.PlatformShell.openInFileManager(cacheRoot)) {
                                state.showMessage("Не удалось открыть папку")
                            }
                        }
                        io.prismy.app.ui.components.Pill("Очистить автокэш", onClick = state::clearAutoCache)
                    }
                }
            }
        }

        item { SectionHeader("Внешний вид") }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppTheme.entries.forEach { theme ->
                            Pill(
                                when (theme) {
                                    AppTheme.PLASMA_OVERDOSE -> "Plasma Overdose"
                                    AppTheme.DARK -> "Dark"
                                    AppTheme.AMOLED -> "AMOLED"
                                    AppTheme.LIGHT -> "Light"
                                },
                                selected = preferences.theme == theme,
                                onClick = { state.setTheme(theme) },
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Динамические цвета от обложки", Modifier.weight(1f))
                        Switch(checked = preferences.dynamicColors, onCheckedChange = state::setDynamicColors)
                    }
                }
            }
        }

        item { SectionHeader("Аудио") }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Громкость: ${preferences.audio.volumePercent}%")
                    Slider(
                        value = preferences.audio.volumePercent / 100f,
                        onValueChange = { state.setVolume((it * 100).toInt()) },
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Нормализация громкости", Modifier.weight(1f))
                        Switch(checked = preferences.audio.normalizationEnabled, onCheckedChange = state::setNormalization)
                    }
                    Text("Скорость: ${"%.2f".format(preferences.audio.speed)}× · Питч: ${"%.2f".format(preferences.audio.pitch)}")
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ShortcutTextField(
                            value = preferences.audio.speed.toString(),
                            onValueChange = { it.toDoubleOrNull()?.let(state::setPlaybackSpeed) },
                            label = "Скорость",
                            state = state,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.width(130.dp),
                        )
                        ShortcutTextField(
                            value = preferences.audio.pitch.toString(),
                            onValueChange = { it.toDoubleOrNull()?.let(state::setPlaybackPitch) },
                            label = "Питч",
                            state = state,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.width(130.dp),
                        )
                    }
                    EqualizerEditor(state)
                }
            }
        }
        item { Spacer(Modifier.height(18.dp)) }
    }
}

@Composable
private fun EqualizerEditor(state: AppState) {
    val preferences by state.preferences.collectAsState()
    val bands = remember { mutableStateMapOf<Int, Float>().apply {
        EqualizerSettings.DEFAULT_BANDS.forEach { put(it.frequencyHz, it.gainDb) }
        preferences.audio.equalizerBands.forEach { (frequency, gain) -> put(frequency, gain) }
    } }
    var enabled by remember { mutableStateOf(preferences.audio.equalizerEnabled) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("10-полосный эквалайзер", Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = { enabled = it })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            EqualizerSettings.DEFAULT_BANDS.forEach { band ->
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(58.dp)) {
                    Text("${bands[band.frequencyHz]?.toInt() ?: 0}", style = MaterialTheme.typography.labelSmall)
                    Slider(
                        value = bands[band.frequencyHz] ?: 0f,
                        onValueChange = { bands[band.frequencyHz] = it },
                        valueRange = -12f..12f,
                        modifier = Modifier.height(90.dp),
                    )
                    Text(
                        if (band.frequencyHz >= 1000) "${band.frequencyHz / 1000}к" else "${band.frequencyHz}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        AccentButton("Применить эквалайзер") {
            state.applyEqualizer(enabled, bands.toMap().map { it.key to it.value })
        }
    }
}
