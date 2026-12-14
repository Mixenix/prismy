@file:Suppress("DEPRECATION")

package io.prismy.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.prismy.app.AppContainer
import io.prismy.app.AppTheme
import io.prismy.app.state.AppState
import io.prismy.app.state.NowPlayingTab
import io.prismy.app.ui.components.GhostIconButton
import io.prismy.app.ui.components.Pill
import io.prismy.app.ui.components.formatTimeMs
import io.prismy.app.ui.dialogs.AccountDialog
import io.prismy.app.ui.dialogs.CacheMigrationDialog
import io.prismy.app.ui.dialogs.ModalLayer
import io.prismy.app.ui.dialogs.VpnDialog
import io.prismy.app.ui.image.CoverImage
import io.prismy.app.ui.image.ProxiedImageLoader
import io.prismy.app.ui.text.textEditingShortcuts
import io.prismy.app.ui.image.rememberProxiedImage
import io.prismy.app.ui.screens.DetailScreen
import io.prismy.app.ui.screens.HomeScreen
import io.prismy.app.ui.screens.LibraryScreen
import io.prismy.app.ui.screens.NowPlayingScreen
import io.prismy.app.ui.screens.OfflineScreen
import io.prismy.app.ui.screens.SearchScreen
import io.prismy.app.ui.screens.SettingsScreen
import io.prismy.core.audio.RepeatMode
import io.prismy.app.ui.theme.ArtPalette
import io.prismy.app.ui.theme.PaletteExtractor
import io.prismy.app.ui.theme.PrismBackground
import io.prismy.app.ui.theme.PrismyTheme
import io.prismy.app.ui.theme.ThemeMode
import io.prismy.core.audio.PlaybackStatus
import io.prismy.app.state.AppDestination
import io.prismy.core.music.auth.GoogleAccountStatus
import io.prismy.core.vpn.VpnState

@Composable
fun PrismyRoot(
    container: AppContainer,
    state: AppState,
    loader: ProxiedImageLoader,
    searchFocus: FocusRequester,
) {
    val preferences by state.preferences.collectAsState()
    val playback by state.playback.collectAsState()
    val queue by state.queue.collectAsState()
    val favorite by state.favorite.collectAsState()
    val account by state.account.collectAsState()
    val vpnState by state.vpnState.collectAsState()
    val detail by state.detail.collectAsState()
    val nowPlaying by state.nowPlayingOpen.collectAsState()
    val message by state.message.collectAsState()
    val cover = rememberProxiedImage(loader, playback.track?.videoId, playback.track?.thumbnailUrl)
    var palette by remember { mutableStateOf<ArtPalette?>(null) }
    LaunchedEffect(cover) {
        palette = cover?.let { image ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                PaletteExtractor.extract(image)
            }
        }
    }

    PrismyTheme(
        mode = when (preferences.theme) {
            AppTheme.PLASMA_OVERDOSE -> ThemeMode.PLASMA_OVERDOSE
            AppTheme.DARK -> ThemeMode.DARK
            AppTheme.AMOLED -> ThemeMode.AMOLED
            AppTheme.LIGHT -> ThemeMode.LIGHT
        },
        dynamicPalette = if (preferences.dynamicColors) palette else null,
    ) {
        PrismBackground(palette = if (preferences.dynamicColors) palette else null) {
            Row(Modifier.fillMaxSize()) {
                Sidebar(state, account, vpnState)
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    TopBar(state, loader, account, vpnState, searchFocus)
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        when {
                            detail != null -> DetailScreen(state, loader)
                            else -> when (val destination = state.destination.collectAsState().value) {
                                AppDestination.HOME -> HomeScreen(state, loader)
                                AppDestination.SEARCH -> SearchScreen(state, loader)
                                AppDestination.LIBRARY -> LibraryScreen(state, loader)
                                AppDestination.OFFLINE -> OfflineScreen(state)
                                AppDestination.SETTINGS -> SettingsScreen(state)
                            }
                        }
                    }
                    MiniPlayer(
                        state = state,
                        loader = loader,
                        palette = if (preferences.dynamicColors) palette else null,
                        favorite = favorite,
                        playbackStatus = playback.status,
                        repeatMode = queue.repeatMode,
                        shuffle = queue.shuffleEnabled,
                    )
                }
            }
            AnimatedVisibility(visible = nowPlaying, enter = fadeIn(), exit = fadeOut()) {
                NowPlayingScreen(state, loader, if (preferences.dynamicColors) palette else null)
            }
            if (state.accountDialog.collectAsState().value) {
                ModalLayer(onDismiss = state::closeAccountDialog) {
                    AccountDialog(state, loader)
                }
            }
            if (state.vpnDialog.collectAsState().value) {
                ModalLayer(onDismiss = state::closeVpnDialog) {
                    VpnDialog(state)
                }
            }
            if (state.cacheDialog.collectAsState().value) {
                ModalLayer(onDismiss = state::closeCacheDialog) {
                    CacheMigrationDialog(state)
                }
            }
            message?.let { text ->
                LaunchedEffect(text) {
                    kotlinx.coroutines.delay(4_000)
                    state.clearMessage()
                }
                Box(
                    Modifier.fillMaxSize().padding(bottom = 110.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF22222B))
                            .border(1.dp, Color(0xFF2A2A35), RoundedCornerShape(14.dp))
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                    ) {
                        Text(text, color = Color(0xFFF5F5F7))
                    }
                }
            }
        }
    }
}

@Composable
private fun Sidebar(state: AppState, account: GoogleAccountStatus, vpnState: VpnState) {
    Column(
        modifier = Modifier
            .width(216.dp)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.45f))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 10.dp, vertical = 14.dp)) {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.primary,
                                MaterialTheme.colorScheme.tertiary,
                                MaterialTheme.colorScheme.secondary,
                            ),
                        ),
                    ),
            )
            Spacer(Modifier.width(10.dp))
            Text("Prismy", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(14.dp))
        AppDestination.entries.forEach { destination ->
            val selected = state.destination.collectAsState().value == destination && state.detail.collectAsState().value == null
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else Color.Transparent)
                    .clickable {
                        state.closeDetail()
                        state.navigate(destination)
                    }
                    .padding(horizontal = 12.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PrismIcon(
                    when (destination) {
                        AppDestination.HOME -> PrismIcon.HOME
                        AppDestination.SEARCH -> PrismIcon.SEARCH
                        AppDestination.LIBRARY -> PrismIcon.LIBRARY
                        AppDestination.OFFLINE -> PrismIcon.OFFLINE
                        AppDestination.SETTINGS -> PrismIcon.SETTINGS
                    },
                    Modifier.size(20.dp),
                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    destination.label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.height(4.dp))
        }
        Spacer(Modifier.weight(1f))
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                .padding(12.dp),
        ) {
            Text(
                when (vpnState) {
                    is VpnState.Running -> vpnState.location.remarks
                    is VpnState.Starting -> "Подключение…"
                    is VpnState.Direct -> "Direct"
                    is VpnState.Failed -> "VPN: ошибка"
                    else -> "VPN не подключён"
                },
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                when (account) {
                    GoogleAccountStatus.Anonymous -> "Анонимный режим"
                    is GoogleAccountStatus.Authenticated -> account.accountName ?: "YouTube Music"
                    is GoogleAccountStatus.SessionExpired -> "Сессия истекла"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TopBar(
    state: AppState,
    loader: ProxiedImageLoader,
    account: GoogleAccountStatus,
    vpnState: VpnState,
    searchFocus: FocusRequester,
) {
    val search by state.search.state.collectAsState()
    val pings by state.pings.collectAsState()
    val scope = rememberCoroutineScope()
    var searchValue by remember { mutableStateOf(TextFieldValue(search.query, TextRange(search.query.length))) }
    LaunchedEffect(search.query) {
        if (searchValue.text != search.query) searchValue = TextFieldValue(search.query, TextRange(search.query.length))
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(72.dp)
            .padding(horizontal = 30.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier
                .width(430.dp)
                .height(44.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PrismIcon(PrismIcon.SEARCH, Modifier.size(18.dp), MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(10.dp))
            BasicTextField(
                value = searchValue,
                onValueChange = { value ->
                    searchValue = value
                    state.search.setQuery(value.text)
                    if (value.text.isNotBlank()) state.navigate(AppDestination.SEARCH)
                },
                singleLine = true,
                textStyle = TextStyle(
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = MaterialTheme.typography.bodyLarge.fontSize,
                ),
                cursorBrush = Brush.verticalGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary)),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(searchFocus)
                    .onFocusChanged { state.textInputFocused = it.isFocused }
                    .textEditingShortcuts(
                        value = searchValue,
                        onValueChange = { value ->
                            searchValue = value
                            state.search.setQuery(value.text)
                        },
                        clipboard = state.clipboard,
                        scope = scope,
                        onClipboardError = state::showMessage,
                    ),
                decorationBox = { inner ->
                    Box {
                        if (search.query.isEmpty()) {
                            Text("Поиск в YouTube Music…  Ctrl+K", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        }
                        inner()
                    }
                },
            )
            if (search.query.isNotEmpty()) {
                GhostIconButton(PrismIcon.CLOSE, "Очистить", Modifier.size(24.dp)) { state.search.clear() }
            }
        }
        Spacer(Modifier.weight(1f))
        val vpnLabel = when (vpnState) {
            is VpnState.Running -> vpnState.location.remarks
            is VpnState.Starting -> "Подключение…"
            is VpnState.Direct -> "Direct"
            is VpnState.Failed -> "VPN ошибка"
            VpnState.Stopped -> "VPN"
            is VpnState.Stopping -> "Отключение…"
        }
        val ping = (vpnState as? VpnState.Running)?.location?.let { pings[it.id] }
        Pill(
            text = ping?.let { "$vpnLabel · $it мс" } ?: vpnLabel,
            selected = vpnState is VpnState.Running,
            leading = { PrismIcon(PrismIcon.VPN, Modifier.size(16.dp)) },
            onClick = state::openVpnDialog,
        )
        val accountLabel = when (account) {
            GoogleAccountStatus.Anonymous -> "Войти"
            is GoogleAccountStatus.Authenticated -> account.accountName ?: "Аккаунт"
            is GoogleAccountStatus.SessionExpired -> "Сессия истекла"
        }
        Pill(
            text = accountLabel,
            selected = account is GoogleAccountStatus.Authenticated,
            leading = {
                CoverImage(
                    loader = loader,
                    videoId = "account",
                    remoteUrl = null,
                    modifier = Modifier.size(18.dp),
                    shape = CircleShape,
                )
            },
            onClick = state::openAccountDialog,
        )
    }
}

@Composable
private fun MiniPlayer(
    state: AppState,
    loader: ProxiedImageLoader,
    palette: ArtPalette?,
    favorite: Boolean,
    playbackStatus: PlaybackStatus,
    repeatMode: RepeatMode,
    shuffle: Boolean,
) {
    val playback by state.playback.collectAsState()
    val queue by state.queue.collectAsState()
    val track = playback.track
    val duration = playback.durationMs.takeIf { it > 0 } ?: (track?.durationSeconds?.times(1000L) ?: 0L)
    var dragPosition by remember(playback.positionMs) { mutableStateOf(playback.positionMs) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(92.dp)
            .padding(horizontal = 22.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.82f))
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        if (track == null) {
            Text("Выберите трек, чтобы начать", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            CoverImage(loader, track.videoId, track.thumbnailUrl, Modifier.size(56.dp), RoundedCornerShape(10.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.width(240.dp)) {
                Text(track.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.artistLine, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            Spacer(Modifier.width(16.dp))
            GhostIconButton(if (favorite) PrismIcon.HEART_FILLED else PrismIcon.HEART, "Лайк", Modifier.size(32.dp)) { state.toggleFavorite(track) }
            GhostIconButton(PrismIcon.DOWNLOAD, "Скачать", Modifier.size(32.dp)) { state.download(track) }
            Spacer(Modifier.width(10.dp))
            GhostIconButton(PrismIcon.PREVIOUS, "Предыдущий") { state.previous() }
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .clickable { state.togglePlayPause() },
                contentAlignment = Alignment.Center,
            ) {
                PrismIcon(
                    if (playbackStatus == PlaybackStatus.PLAYING) PrismIcon.PAUSE else PrismIcon.PLAY,
                    Modifier.size(20.dp),
                    MaterialTheme.colorScheme.onPrimary,
                )
            }
            GhostIconButton(PrismIcon.NEXT, "Следующий") { state.next() }
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Slider(
                    value = if (duration > 0) (dragPosition.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                    onValueChange = { dragPosition = (it * duration).toLong() },
                    onValueChangeFinished = { state.seekTo(dragPosition) },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatTimeMs(dragPosition), style = MaterialTheme.typography.labelSmall)
                    Text(formatTimeMs(duration), style = MaterialTheme.typography.labelSmall)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                PrismIcon(PrismIcon.VOLUME, Modifier.size(16.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                Slider(
                    value = playback.volumePercent / 100f,
                    onValueChange = { state.setVolume((it * 100).toInt()) },
                    modifier = Modifier.width(90.dp).padding(horizontal = 6.dp),
                )
            }
            GhostIconButton(PrismIcon.QUEUE, "Очередь") {
                state.openNowPlaying(NowPlayingTab.QUEUE)
            }
            GhostIconButton(PrismIcon.LYRICS, "Текст") {
                state.openNowPlaying(NowPlayingTab.LYRICS)
            }
            GhostIconButton(if (queue.isEmpty) PrismIcon.PLAY else PrismIcon.MORE, "Развернуть") {
                state.openNowPlaying(NowPlayingTab.LYRICS)
            }
        }
    }
}
