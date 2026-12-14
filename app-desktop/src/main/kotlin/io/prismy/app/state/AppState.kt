@file:Suppress("UNUSED_EXPRESSION", "UNUSED_VALUE", "UNNECESSARY_NOT_NULL_ASSERTION")

package io.prismy.app.state

import io.prismy.app.AppContainer
import io.prismy.app.clipboard.DesktopClipboard
import io.prismy.app.AppTheme
import io.prismy.app.AudioPreferences
import io.prismy.app.UiPreferences
import io.prismy.app.VpnRestoreMode
import io.prismy.core.audio.PlaybackQueue
import io.prismy.core.audio.PlaybackStatus
import io.prismy.core.audio.RepeatMode
import io.prismy.core.lyrics.Lyrics
import io.prismy.core.lyrics.LyricsQuery
import io.prismy.core.music.AlbumPage
import io.prismy.core.music.ArtistPage
import io.prismy.core.music.AudioQuality
import io.prismy.core.music.PlaylistPage
import io.prismy.core.music.HomeChip
import io.prismy.core.music.HomeSection
import io.prismy.core.music.MediaItem
import io.prismy.core.music.Playlist
import io.prismy.core.music.SearchFilter
import io.prismy.core.music.Track
import io.prismy.core.storage.CacheEntry
import io.prismy.core.storage.CacheMigrationAction
import io.prismy.core.storage.CacheMigrationResult
import io.prismy.core.storage.CacheStats
import io.prismy.core.storage.DownloadState
import io.prismy.core.storage.HistoryEntry
import io.prismy.core.storage.OfflineDownload
import io.prismy.core.storage.PlaylistRecord
import io.prismy.core.vpn.LocationPing
import io.prismy.core.vpn.VpnState
import io.prismy.core.music.auth.GoogleAccountStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

enum class AppDestination(val label: String) {
    HOME("Главная"),
    SEARCH("Поиск"),
    LIBRARY("Библиотека"),
    OFFLINE("Оффлайн"),
    SETTINGS("Настройки"),
}

enum class NowPlayingTab { LYRICS, QUEUE }

sealed interface DetailTarget {
    data class Album(val id: String, val title: String? = null) : DetailTarget
    data class Artist(val id: String, val title: String? = null) : DetailTarget
    data class Playlist(val id: String, val title: String? = null) : DetailTarget
}

sealed interface DetailContent {
    data class Album(val page: AlbumPage) : DetailContent
    data class Artist(val page: ArtistPage) : DetailContent
    data class Playlist(val page: PlaylistPage) : DetailContent
}

sealed interface LoadState<out T> {
    data object Loading : LoadState<Nothing>
    data class Ready<T>(val value: T) : LoadState<T>
    data class Failed(val message: String) : LoadState<Nothing>
}

data class LibraryUi(
    val favorites: List<Track> = emptyList(),
    val playlists: List<PlaylistRecord> = emptyList(),
    val accountPlaylists: List<Playlist> = emptyList(),
    val history: List<HistoryEntry> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

/**
 * UI state holder: one place for screen state and user intents. It deliberately keeps raw
 * cookies/URLs out of its state; only redacted account status and user-facing messages live here.
 */
internal fun shouldReloadAfterVpn(home: LoadState<*>, library: LibraryUi): Boolean {
    val homeNeedsReload = home is LoadState.Failed || home is LoadState.Loading
    val libraryNeedsReload = library.loading || library.error != null ||
        (library.favorites.isEmpty() && library.playlists.isEmpty() && library.history.isEmpty())
    return homeNeedsReload || libraryNeedsReload
}

class AppState(
    val container: AppContainer,
    val clipboard: DesktopClipboard = DesktopClipboard(),
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val drafts = ImportDrafts()
    val filePicker = DesktopFilePicker()
    val search = SearchController(
        scope = scope,
        search = { query, filter -> container.music.repository.search(query, filter) },
        suggest = { query -> container.music.api.suggestions(query) },
    )

    private val mutableDestination = MutableStateFlow(AppDestination.HOME)
    val destination: StateFlow<AppDestination> = mutableDestination.asStateFlow()

    private val mutableHome = MutableStateFlow<LoadState<List<HomeSection>>>(LoadState.Loading)
    val home: StateFlow<LoadState<List<HomeSection>>> = mutableHome.asStateFlow()
    private val mutableExploreHome = MutableStateFlow<LoadState<List<HomeSection>>>(LoadState.Ready(emptyList()))
    val exploreHome: StateFlow<LoadState<List<HomeSection>>> = mutableExploreHome.asStateFlow()
    private val mutableHomeExplore = MutableStateFlow(false)
    val homeExplore: StateFlow<Boolean> = mutableHomeExplore.asStateFlow()
    private val mutableActiveChip = MutableStateFlow<HomeChip?>(null)
    val activeChip: StateFlow<HomeChip?> = mutableActiveChip.asStateFlow()

    private val mutableLibrary = MutableStateFlow(LibraryUi(loading = true))
    val library: StateFlow<LibraryUi> = mutableLibrary.asStateFlow()

    private val mutablePreferences = MutableStateFlow(container.currentPreferences)
    val preferences: StateFlow<UiPreferences> = mutablePreferences.asStateFlow()

    val accountSession = AccountSessionController(container.accountStore)
    val account: StateFlow<GoogleAccountStatus> = accountSession.status

    private val mutablePings = MutableStateFlow<Map<String, Long?>>(emptyMap())
    val pings: StateFlow<Map<String, Long?>> = mutablePings.asStateFlow()
    private val mutablePinging = MutableStateFlow(false)
    val pinging: StateFlow<Boolean> = mutablePinging.asStateFlow()

    private val mutableCacheStats = MutableStateFlow<CacheStats?>(null)
    val cacheStats: StateFlow<CacheStats?> = mutableCacheStats.asStateFlow()
    private val mutableCacheAvailable = MutableStateFlow(true)
    val cacheAvailable: StateFlow<Boolean> = mutableCacheAvailable.asStateFlow()
    private val mutablePinned = MutableStateFlow<List<CacheEntry>>(emptyList())
    val pinned: StateFlow<List<CacheEntry>> = mutablePinned.asStateFlow()
    private val mutableAutoCache = kotlinx.coroutines.flow.MutableStateFlow<List<CacheEntry>>(emptyList())
    val autoCache: StateFlow<List<CacheEntry>> = mutableAutoCache.asStateFlow()

    val downloads: StateFlow<List<OfflineDownload>> = container.offline.downloads
    val playback = container.playback.playbackState
    val queue: StateFlow<PlaybackQueue> = container.playback.queue
    private val mutableLyrics = MutableStateFlow<LoadState<Lyrics?>>(LoadState.Ready(null))
    val lyrics: StateFlow<LoadState<Lyrics?>> = mutableLyrics.asStateFlow()
    private val mutableFavorite = MutableStateFlow(false)
    val favorite: StateFlow<Boolean> = mutableFavorite.asStateFlow()
    private val mutableFavoriteIds = MutableStateFlow<Set<String>>(emptySet())
    val favoriteIds: StateFlow<Set<String>> = mutableFavoriteIds.asStateFlow()

    private val mutableNowPlayingOpen = MutableStateFlow(false)
    val nowPlayingOpen: StateFlow<Boolean> = mutableNowPlayingOpen.asStateFlow()
    private val mutableNowPlayingTab = MutableStateFlow(NowPlayingTab.LYRICS)
    val nowPlayingTab: StateFlow<NowPlayingTab> = mutableNowPlayingTab.asStateFlow()

    val accountDialog: StateFlow<Boolean> = accountSession.dialogOpen
    private val mutableVpnDialog = MutableStateFlow(false)
    val vpnDialog: StateFlow<Boolean> = mutableVpnDialog.asStateFlow()
    private val mutableCacheDialog = MutableStateFlow(false)
    val cacheDialog: StateFlow<Boolean> = mutableCacheDialog.asStateFlow()
    private val mutableQueueOpen = MutableStateFlow(false)
    val queueOpen: StateFlow<Boolean> = mutableQueueOpen.asStateFlow()

    private val mutableDetail = MutableStateFlow<DetailTarget?>(null)
    val detail: StateFlow<DetailTarget?> = mutableDetail.asStateFlow()
    private val mutableDetailContent = MutableStateFlow<LoadState<DetailContent>>(LoadState.Loading)
    val detailContent: StateFlow<LoadState<DetailContent>> = mutableDetailContent.asStateFlow()

    /** Set by the search/cookie fields so the window-level Space shortcut stays out of text. */
    @Volatile
    var textInputFocused: Boolean = false

    private val mutableMessage = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = mutableMessage.asStateFlow()

    val vpnState: StateFlow<VpnState> = container.vpn.state
    val locations = container.vpn.locations
    val subscription = container.vpn.subscription
    private val mutableVpnBanner = MutableStateFlow<String?>(null)
    val vpnBanner: StateFlow<String?> = mutableVpnBanner.asStateFlow()
    val cacheRoot: StateFlow<java.nio.file.Path> = container.cacheDirectory.currentRoot

    fun initialize() {
        val current = container.currentPreferences
        mutablePreferences.value = current
        accountSession.refresh()
        container.addCacheListener { refreshCache() }
        observePlayer()
        observeDownloads()
        observeVpn()
        refreshHome()
        refreshLibrary()
        refreshCache()
        startSubscriptionHeartbeat()
    }

    private fun startSubscriptionHeartbeat() {
        scope.launch {
            while (true) {
                delay(15 * 60_000L)
                val sub = subscription.value ?: continue
                val hours = sub.metadata.updateIntervalHours ?: continue
                if (Duration.between(sub.metadata.fetchedAt, Instant.now()).toHours() < hours) continue
                try {
                    container.vpn.refreshSubscription()
                    mutableVpnBanner.value = null
                } catch (expired: io.prismy.core.vpn.SubscriptionError.KeyExpired) {
                    mutableVpnBanner.value = "Ключ подписки истёк. Импортируйте новую happ://-ссылку."
                } catch (_: Throwable) {
                    // transient network failure: keep the working cached subscription
                }
            }
        }
    }

    fun navigate(destination: AppDestination) {
        mutableDestination.value = destination
    }

    fun openAlbum(id: String, title: String? = null) = openDetail(DetailTarget.Album(id, title))

    fun openArtist(id: String, title: String? = null) = openDetail(DetailTarget.Artist(id, title))

    fun openPlaylist(id: String, title: String? = null) = openDetail(DetailTarget.Playlist(id, title))

    fun openDetail(target: DetailTarget) {
        mutableDetail.value = target
        mutableDetailContent.value = LoadState.Loading
        scope.launch {
            val result = runCatching {
                when (target) {
                    is DetailTarget.Album -> DetailContent.Album(container.music.api.album(target.id))
                    is DetailTarget.Artist -> DetailContent.Artist(container.music.api.artist(target.id))
                    is DetailTarget.Playlist -> DetailContent.Playlist(container.music.api.playlist(target.id))
                }
            }
            mutableDetailContent.value = result.fold(
                onSuccess = { LoadState.Ready(it) },
                onFailure = { LoadState.Failed(it.userMessage("Не удалось открыть страницу")) },
            )
        }
    }

    fun closeDetail() {
        mutableDetail.value = null
    }

    fun openMediaItem(item: MediaItem) {
        when (item) {
            is MediaItem.Song -> play(item.track)
            is MediaItem.AlbumRef -> openAlbum(item.album.id, item.album.title)
            is MediaItem.ArtistRef -> openArtist(item.artist.id, item.artist.name)
            is MediaItem.PlaylistRef -> openPlaylist(item.playlist.id, item.playlist.title)
        }
    }

    fun refreshHome() {
        if (preferences.value.offlineMode) {
            mutableHome.value = LoadState.Ready(emptyList())
            return
        }
        val explore = mutableHomeExplore.value
        val chip = mutableActiveChip.value
        if (explore) {
            mutableExploreHome.value = LoadState.Loading
            scope.launch {
                runCatching { container.music.repository.explore() }
                    .onSuccess { mutableExploreHome.value = LoadState.Ready(it) }
                    .onFailure { mutableExploreHome.value = LoadState.Failed(it.userMessage("Не удалось загрузить обзор")) }
            }
            return
        }
        mutableHome.value = LoadState.Loading
        scope.launch {
            runCatching {
                if (chip != null) container.music.repository.homeForChip(chip)
                else container.music.repository.home()
            }
                .onSuccess { mutableHome.value = LoadState.Ready(it) }
                .onFailure {
                    mutableHome.value = LoadState.Failed(it.userMessage("Не удалось загрузить главную"))
                }
        }
    }

    fun setHomeExplore(enabled: Boolean) {
        mutableHomeExplore.value = enabled
        mutableActiveChip.value = null
        refreshHome()
    }

    fun selectHomeChip(chip: HomeChip) {
        mutableHomeExplore.value = false
        mutableActiveChip.value = if (mutableActiveChip.value?.title == chip.title) null else chip
        refreshHome()
    }

    fun refreshLibrary() {
        if (preferences.value.offlineMode) {
            scope.launch {
                val favorites = runCatching { container.library.favorites() }.getOrDefault(emptyList())
                val playlists = runCatching { container.library.playlists() }.getOrDefault(emptyList())
                val history = runCatching { container.library.history() }.getOrDefault(emptyList())
                mutableFavoriteIds.value = favorites.mapTo(HashSet()) { it.videoId }
                mutableLibrary.value = LibraryUi(
                    loading = false,
                    error = null,
                    favorites = favorites,
                    playlists = playlists,
                    history = history,
                )
            }
            return
        }
        mutableLibrary.value = mutableLibrary.value.copy(loading = true, error = null)
        scope.launch {
            val favorites = runCatching { container.library.favorites() }.getOrDefault(emptyList())
            val localPlaylists = runCatching { container.library.playlists() }.getOrDefault(emptyList())
            val history = runCatching { container.library.history() }.getOrDefault(emptyList())
            val accountPlaylists = if (account.value is GoogleAccountStatus.Authenticated) {
                runCatching { container.music.api.userPlaylists() }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            mutableFavoriteIds.value = favorites.mapTo(HashSet()) { it.videoId }
            mutableLibrary.value = LibraryUi(
                favorites = favorites,
                playlists = localPlaylists,
                accountPlaylists = accountPlaylists,
                history = history,
                loading = false,
            )
        }
    }

    fun refreshCache() {
        scope.launch {
            runCatching { container.cache.stats() }.onSuccess { mutableCacheStats.value = it }
            runCatching { container.cache.pinned() }.onSuccess { mutablePinned.value = it }
            runCatching { container.cache.autoCache() }.onSuccess { mutableAutoCache.value = it }
            mutableCacheAvailable.value = runCatching {
                container.cacheDirectory.inspect(cacheRoot.value).writable
            }.getOrDefault(false)
        }
    }

    fun playQueue(tracks: List<Track>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        val track = tracks[startIndex.coerceIn(tracks.indices)]
        scope.launch {
            runCatching {
                container.playback.setQueue(tracks, tracks.indexOf(track).coerceAtLeast(0))
                container.playback.playNow(track)
                prefetchNeighbours(track)
                runCatching { container.library.recordPlay(track) }
            }.onFailure { showMessage(it.userMessage("Не удалось воспроизвести очередь")) }
        }
    }

    fun play(track: Track, context: List<Track>? = null) {
        if (preferences.value.offlineMode) {
            scope.launch {
                runCatching { container.cache.find(track.videoId) }.getOrNull()?.let { entry ->
                    playCached(entry)
                } ?: showMessage("Оффлайн-режим: трек не найден в локальном кэше")
            }
            return
        }
        scope.launch {
            runCatching {
                if (context != null && context.isNotEmpty()) {
                    val index = context.indexOfFirst { it.videoId == track.videoId }.coerceAtLeast(0)
                    container.playback.setQueue(context, index)
                }
                container.playback.playNow(track)
                prefetchNeighbours(track)
                runCatching { container.library.recordPlay(track) }
            }.onFailure { showMessage(it.userMessage("Не удалось воспроизвести трек")) }
        }
    }

    private fun prefetchNeighbours(track: Track) {
        val items = queue.value.items
        val index = items.indexOfFirst { it.videoId == track.videoId }
        val next = items.getOrNull(index + 1)
        val afterNext = items.getOrNull(index + 2)
        val quality = container.currentPreferences.audioQuality
        scope.launch {
            next?.let { track -> try { container.prefetcher.prefetch(track, quality) } catch (_: Exception) {} }
            afterNext?.let { track -> try { container.prefetcher.prefetch(track, quality) } catch (_: Exception) {} }
        }
    }

    fun togglePlayPause() = action("Управление воспроизведением недоступно") {
        container.playback.togglePlayPause()
    }

    fun next() = action("Следующий трек недоступен") { container.playback.next() }
    fun previous() = action("Предыдущий трек недоступен") { container.playback.previous() }
    fun seekTo(positionMs: Long) = action("Перемотка недоступна") {
        container.playback.seekTo(positionMs.coerceAtLeast(0))
    }

    fun setVolume(percent: Int) {
        val value = percent.coerceIn(0, 100)
        action("Громкость недоступна") { container.playback.setVolume(value) }
        updateAudioPrefs { it.copy(volumePercent = value) }
    }

    fun toggleRepeat() {
        val next = when (queue.value.repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        action("Режим повтора недоступен") { container.playback.setRepeatMode(next) }
    }

    fun toggleShuffle() = action("Перемешивание недоступно") {
        container.playback.setShuffle(!queue.value.shuffleEnabled)
    }

    fun playRadio(track: Track) {
        scope.launch {
            runCatching { container.music.api.radio(track.videoId) }
                .onSuccess { radio ->
                    if (radio.isNotEmpty()) playQueue(listOf(track) + radio)
                    else showMessage("Радио для этого трека пустое")
                }
                .onFailure { showMessage(it.userMessage("Не удалось построить радио")) }
        }
    }

    fun removeFromQueue(videoId: String) {
        val current = queue.value
        val index = current.items.indexOfFirst { it.videoId == videoId }
        if (index < 0) return
        val remaining = current.items.filterIndexed { itemIndex, _ -> itemIndex != index }
        val wasCurrent = index == current.currentIndex
        val nextIndex = if (remaining.isEmpty()) -1 else when {
            index < current.currentIndex -> current.currentIndex - 1
            index == current.currentIndex -> current.currentIndex.coerceAtMost(remaining.lastIndex)
            else -> current.currentIndex
        }
        scope.launch {
            ignoreSuspend {
                if (remaining.isEmpty()) {
                    container.playback.stop()
                    container.playback.setQueue(emptyList(), -1)
                } else {
                    container.playback.setQueue(remaining, nextIndex)
                    if (wasCurrent) container.playback.playNow(remaining[nextIndex])
                }
            }
        }
    }

    fun moveInQueue(fromIndex: Int, toIndex: Int) {
        val current = queue.value
        if (fromIndex !in current.items.indices || toIndex !in current.items.indices || fromIndex == toIndex) return
        val mutable = current.items.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        val currentTrack = current.current
        val nextIndex = currentTrack?.let { track -> mutable.indexOfFirst { it.videoId == track.videoId } } ?: -1
        scope.launch { ignoreSuspend { container.playback.setQueue(mutable, nextIndex) } }
    }

    fun toggleFavorite(track: Track) {
        scope.launch {
            val target = !mutableFavorite.value
            ignoreSuspend { container.library.setFavorite(track, target) }
            mutableFavorite.value = target
            mutableFavoriteIds.value = mutableFavoriteIds.value.toMutableSet().apply {
                if (target) add(track.videoId) else remove(track.videoId)
            }
            if (account.value is GoogleAccountStatus.Authenticated) {
                val remote = runCatching { container.music.api.setLiked(track.videoId, target) }.getOrDefault(false)
                if (!remote) showMessage("Локально сохранено; YouTube Music не подтвердил лайк")
            }
            refreshLibrary()
        }
    }

    fun isFavorite(track: Track?) {
        if (track == null) {
            mutableFavorite.value = false
            return
        }
        scope.launch {
            mutableFavorite.value = runCatching { container.library.isFavorite(track.videoId) }.getOrDefault(false)
        }
    }

    fun download(track: Track) {
        scope.launch {
            runCatching { container.offline.enqueue(listOf(track)) }
                .onSuccess { showMessage("Добавлено в очередь загрузки") }
                .onFailure { showMessage(it.userMessage("Не удалось начать загрузку")) }
        }
    }

    fun createLocalPlaylist(name: String) {
        val normalized = name.trim().take(80)
        if (normalized.isBlank()) return
        scope.launch {
            runCatching { container.library.createPlaylist(normalized) }
                .onSuccess { refreshLibrary(); showMessage("Плейлист создан") }
                .onFailure { showMessage(it.userMessage("Не удалось создать плейлист")) }
        }
    }

    fun renameLocalPlaylist(id: String, name: String) {
        val normalized = name.trim().take(80)
        if (normalized.isBlank()) return
        scope.launch {
            runCatching { container.library.renamePlaylist(id, normalized) }
                .onSuccess { refreshLibrary() }
                .onFailure { showMessage(it.userMessage("Не удалось переименовать плейлист")) }
        }
    }

    fun deleteLocalPlaylist(id: String) {
        scope.launch {
            runCatching { container.library.deletePlaylist(id) }
                .onSuccess { refreshLibrary(); showMessage("Плейлист удалён") }
                .onFailure { showMessage(it.userMessage("Не удалось удалить плейлист")) }
        }
    }

    fun addCurrentToLocalPlaylist(id: String) {
        val track = playback.value.track
        if (track == null) {
            showMessage("Сначала включите трек")
            return
        }
        scope.launch {
            runCatching { container.library.addToPlaylist(id, track) }
                .onSuccess { refreshLibrary(); showMessage("Трек добавлен в плейлист") }
                .onFailure { showMessage(it.userMessage("Не удалось добавить трек")) }
        }
    }

    fun playLocalPlaylist(playlist: PlaylistRecord) {
        scope.launch {
            val tracks = runCatching { container.library.playlistTracks(playlist.id) }.getOrDefault(emptyList())
            if (tracks.isNotEmpty()) {
                container.playback.setQueue(tracks, 0)
                ignoreSuspend { container.playback.playNow(tracks.first()) }
            } else {
                showMessage("В плейлисте пока нет треков")
            }
        }
    }

    fun downloadAll(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        scope.launch {
            runCatching { container.offline.enqueue(tracks) }
                .onSuccess { showMessage("В очередь добавлено треков: ${tracks.size}") }
                .onFailure { showMessage(it.userMessage("Не удалось начать загрузку")) }
        }
    }

    fun playCached(entry: CacheEntry) {
        val track = Track(
            videoId = entry.videoId,
            title = entry.title,
            artists = listOf(entry.artist).filter { it.isNotBlank() },
            durationSeconds = entry.durationMs?.let { (it / 1000).toInt() },
        )
        play(track)
    }

    fun unpin(entry: CacheEntry) {
        scope.launch {
            runCatching { container.cache.unpin(entry.videoId) }
                .onSuccess { refreshCache(); showMessage("Трек снят с оффлайн") }
        }
    }

    fun cancelDownload(videoId: String) {
        scope.launch { ignoreSuspend { container.offline.cancel(videoId) } }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun pingAll() {
        if (mutablePinging.value) return
        mutablePinging.value = true
        scope.launch {
            val results = runCatching { container.vpn.pingLocations() }.getOrDefault(emptyList())
            mutablePings.value = results.associate { it.locationId to it.latencyMs }
            mutablePinging.value = false
        }
    }

    fun connect(locationId: String) {
        scope.launch {
            VpnActions.select(container.vpn, locationId)
                .onSuccess { saveVpnMode(VpnRestoreMode.PROXIED, locationId) }
                .onFailure { showMessage(it.userMessage("Не удалось подключиться к локации")) }
        }
    }

    fun useDirect() {
        scope.launch {
            VpnActions.direct(container.vpn)
                .onSuccess { saveVpnMode(VpnRestoreMode.DIRECT, null) }
                .onFailure { showMessage(it.userMessage("Не удалось перейти в Direct")) }
        }
    }

    fun importVpnLink(raw: String, onDone: (Boolean) -> Unit = {}) {
        if (raw.isBlank()) return
        scope.launch {
            runCatching { container.vpn.importLink(raw.trim()) }
                .onSuccess {
                    mutableVpnBanner.value = null
                    showMessage("Подписка импортирована: ${it.metadata.title ?: "без названия"}")
                    mutableVpnDialog.value = false
                    onDone(true)
                }
                .onFailure {
                    showMessage(it.userMessage("Не удалось импортировать ссылку"))
                    onDone(false)
                }
        }
    }

    fun refreshSubscription() {
        scope.launch {
            runCatching { container.vpn.refreshSubscription() }
                .onSuccess { mutableVpnBanner.value = null; showMessage("Подписка обновлена") }
                .onFailure {
                    if (it is io.prismy.core.vpn.SubscriptionError.KeyExpired) {
                        mutableVpnBanner.value = "Ключ подписки истёк. Импортируйте новую happ://-ссылку."
                    }
                    showMessage(it.userMessage("Не удалось обновить подписку"))
                }
        }
    }

    fun importCookies(raw: String, onDone: (Boolean) -> Unit = {}) {
        if (raw.isBlank()) return
        scope.launch {
            val result = container.importCookies(raw)
            result.onSuccess {
                accountSession.refresh()
                accountSession.closeDialog()
                showMessage("Аккаунт подключён: $it")
                refreshHome()
                refreshLibrary()
                onDone(true)
            }.onFailure {
                showMessage(it.userMessage("Cookies не приняты"))
                onDone(false)
            }
        }
    }

    fun openBrowserLogin() {
        if (!io.prismy.app.PlatformShell.openUrl("https://music.youtube.com/")) {
            showMessage("Не удалось открыть браузер")
        }
    }

    fun importBrowserCookies(browserId: String, onDone: (Boolean) -> Unit = {}) {
        val browser = io.prismy.app.BrowserCookieImporter.browsers.firstOrNull { it.id == browserId } ?: return
        scope.launch {
            val proxyUrl = (container.vpn.state.value as? io.prismy.core.vpn.VpnState.Running)
                ?.endpoint?.httpPort?.let { "http://127.0.0.1:$it" }
            val result = if (browser.chromium) {
                io.prismy.app.BrowserCookieImporter.readChromium(browser, container.ytDlpBinary, proxyUrl)
            } else {
                io.prismy.app.BrowserCookieImporter.readFirefox()
            }
            result.onSuccess { importCookies(it, onDone) }
                .onFailure {
                    showMessage("Не удалось получить cookies ${browser.label}: ${it.message ?: "браузер не найден"}")
                    onDone(false)
                }
        }
    }

    fun importFirefoxCookies(onDone: (Boolean) -> Unit = {}) {
        scope.launch {
            io.prismy.app.FirefoxCookieReader.read()
                .onSuccess { raw ->
                    if (raw.lines().size <= 1) {
                        showMessage("В Firefox нет cookies YouTube. Войдите в music.youtube.com и повторите.")
                        onDone(false)
                    } else {
                        importCookies(raw, onDone)
                    }
                }
                .onFailure {
                    showMessage("Не удалось прочитать Firefox: ${it.message ?: "профиль не найден"}")
                    onDone(false)
                }
        }
    }

    fun logoutAccount() {
        scope.launch {
            container.logoutAccount()
            accountSession.refresh()
            showMessage("Аккаунт отключён")
            refreshHome()
            refreshLibrary()
        }
    }

    fun setTheme(theme: AppTheme) {
        updatePreferences { it.copy(theme = theme) }
        scope.launch { container.preferences.saveTheme(theme) }
    }

    fun setDynamicColors(enabled: Boolean) {
        updatePreferences { it.copy(dynamicColors = enabled) }
        scope.launch { container.preferences.saveDynamicColors(enabled) }
    }

    fun saveRegion(gl: String, hl: String) {
        val normalizedGl = gl.uppercase().filter(Char::isLetter).take(2).ifBlank { "US" }
        val normalizedHl = hl.lowercase().filter(Char::isLetter).take(5).ifBlank { "en" }
        updatePreferences { it.copy(gl = normalizedGl, hl = normalizedHl) }
        container.updateRegion(normalizedGl, normalizedHl)
        scope.launch {
            container.preferences.saveRegion(normalizedGl, normalizedHl)
            refreshHome()
            showMessage("Регион и язык применены")
        }
    }

    fun saveCacheLimit(bytes: Long) {
        updatePreferences { it.copy(cacheLimitBytes = bytes) }
        scope.launch {
            container.preferences.saveCacheLimit(bytes)
            container.cache.enforceAutoCacheLimit()
        }
    }

    fun setAutoCacheEnabled(enabled: Boolean) {
        updatePreferences { it.copy(autoCacheEnabled = enabled) }
        container.autoCacheEnabled = enabled
        scope.launch { container.preferences.saveAutoCache(enabled) }
    }

    fun setOfflineMode(enabled: Boolean) {
        updatePreferences { it.copy(offlineMode = enabled) }
        scope.launch { container.preferences.saveOfflineMode(enabled) }
    }

    fun pin(entry: CacheEntry) {
        scope.launch {
            runCatching { container.cache.pinOffline(entry) }
                .onSuccess { refreshCache(); showMessage("Трек закреплён оффлайн") }
                .onFailure { showMessage("Не удалось закрепить трек") }
        }
    }

    fun setForceProxyAll(enabled: Boolean) {
        updatePreferences { it.copy(forceProxyAll = enabled) }
        container.updateForceProxyAll(enabled)
        scope.launch {
            container.preferences.saveForceProxyAll(enabled)
            val current = container.vpn.state.value
            if (current is io.prismy.core.vpn.VpnState.Running) {
                showMessage("Применяем Force Proxy All…")
                runCatching { container.vpn.connect(current.location.id) }
                    .onSuccess { showMessage("VPN переподключён") }
                    .onFailure { showMessage(it.userMessage("Не удалось переподключить VPN")) }
            }
        }
    }

    fun setPlaybackSpeed(speed: Double) {
        val value = speed.coerceIn(0.5, 2.0)
        action("Скорость воспроизведения недоступна") { container.audioEngine.setSpeed(value) }
        updateAudioPrefs { it.copy(speed = value) }
    }

    fun setPlaybackPitch(pitch: Double) {
        val value = pitch.coerceIn(0.5, 2.0)
        action("Питч недоступен") { container.audioEngine.setPitch(value) }
        updateAudioPrefs { it.copy(pitch = value) }
    }

    fun setNormalization(enabled: Boolean) {
        action("Нормализация недоступна") { container.audioEngine.setNormalization(enabled) }
        updateAudioPrefs { it.copy(normalizationEnabled = enabled) }
    }

    fun applyEqualizer(enabled: Boolean, bands: List<Pair<Int, Float>>) {
        updateAudioPrefs { it.copy(equalizerEnabled = enabled, equalizerBands = bands) }
        val settings = container.preferences.equalizerSettings(
            mutablePreferences.value.audio.copy(equalizerEnabled = enabled, equalizerBands = bands),
        )
        action("Эквалайзер недоступен") { container.audioEngine.setEqualizer(settings) }
    }

    fun setAudioQuality(quality: AudioQuality) {
        updatePreferences { it.copy(audioQuality = quality) }
        scope.launch { container.preferences.saveAudioQuality(quality) }
    }

    fun updateAudioPrefs(transform: (AudioPreferences) -> AudioPreferences) {
        val updated = transform(mutablePreferences.value.audio)
        updatePreferences { it.copy(audio = updated) }
        scope.launch { container.preferences.saveAudio(updated) }
    }

    suspend fun changeCacheDirectory(action: CacheMigrationAction, onProgress: (Int) -> Unit): CacheMigrationResult {
        val picked = container.directoryPicker.pickDirectory("Выберите папку кэша", cacheRoot.value)
        val selected = picked.selectedPath ?: return CacheMigrationResult.Failure("Выбор папки отменён")
        val result = container.migrateCache(selected, action) { progress ->
            val percent = if (progress.totalBytes > 0) {
                ((progress.copiedBytes * 100) / progress.totalBytes).toInt()
            } else {
                0
            }
            onProgress(percent.coerceIn(0, 100))
        }
        refreshCache()
        return result
    }

    fun clearAutoCache() {
        scope.launch {
            runCatching { container.cache.clearAutoCache(); container.cache.clearTemporaryFiles() }
                .onSuccess { refreshCache(); showMessage("Автокэш очищен") }
                .onFailure { showMessage(it.userMessage("Не удалось очистить кэш")) }
        }
    }

    fun openNowPlaying(tab: NowPlayingTab = NowPlayingTab.LYRICS) {
        mutableNowPlayingTab.value = tab
        mutableNowPlayingOpen.value = true
    }

    fun closeNowPlaying() {
        mutableNowPlayingOpen.value = false
    }

    fun setNowPlayingTab(tab: NowPlayingTab) {
        mutableNowPlayingTab.value = tab
    }

    fun openAccountDialog() {
        accountSession.openDialog()
    }

    fun closeAccountDialog() {
        accountSession.closeDialog()
        textInputFocused = false
        drafts.clearCookies()
    }

    fun openVpnDialog() {
        mutableVpnDialog.value = true
    }

    fun closeVpnDialog() {
        mutableVpnDialog.value = false
        textInputFocused = false
    }

    fun openCacheDialog() {
        mutableCacheDialog.value = true
    }

    fun closeCacheDialog() {
        mutableCacheDialog.value = false
        textInputFocused = false
    }

    fun toggleQueue() {
        mutableQueueOpen.value = !mutableQueueOpen.value
    }

    fun showMessage(text: String) {
        mutableMessage.value = text
    }

    fun clearMessage() {
        mutableMessage.value = null
    }

    private fun updatePreferences(transform: (UiPreferences) -> UiPreferences) {
        val updated = transform(mutablePreferences.value)
        mutablePreferences.value = updated
        container.currentPreferences = updated
    }

    fun close() {
        drafts.clearAllSensitive()
        search.close()
        scope.cancel()
    }

    private fun saveVpnMode(mode: VpnRestoreMode, locationId: String?) {
        scope.launch { container.preferences.saveVpnRestore(mode, locationId) }
        updatePreferences { it.copy(vpnRestoreMode = mode, lastLocationId = locationId) }
    }

    private fun observePlayer() {
        scope.launch {
            container.playback.playbackState
                .map { it.track }
                .distinctUntilChanged()
                .collect { track ->
                    container.releaseCompletedStreamParts()
                    isFavorite(track)
                    if (track == null) {
                        mutableLyrics.value = LoadState.Ready(null)
                        return@collect
                    }
                    mutableLyrics.value = LoadState.Loading
                    val result = runCatching {
                        container.lyrics.find(
                            LyricsQuery(
                                videoId = track.videoId,
                                title = track.title,
                                artist = track.artistLine,
                                album = track.album,
                                durationSeconds = track.durationSeconds,
                            ),
                        )
                    }
                    mutableLyrics.value = result.fold(
                        onSuccess = { LoadState.Ready(it) },
                        onFailure = { LoadState.Failed(it.userMessage("Текст недоступен")) },
                    )
                }
        }
    }

    private fun observeVpn() {
        scope.launch {
            container.vpn.state.collect { state ->
                if (state is VpnState.Running) {
                    if (shouldReloadAfterVpn(mutableHome.value, mutableLibrary.value)) {
                        refreshHome()
                        refreshLibrary()
                    }
                }
            }
        }
    }

    private fun observeDownloads() {
        scope.launch {
            container.offline.downloads.collect { list ->
                if (list.any { it.state == DownloadState.COMPLETED }) refreshCache()
                if (list.any { it.state == DownloadState.FAILED }) {
                    list.firstOrNull { it.state == DownloadState.FAILED }?.error?.let(::showMessage)
                }
            }
        }
    }

    private fun action(failureMessage: String, block: suspend () -> Unit) {
        scope.launch {
            runCatching { block() }.onFailure { showMessage(failureMessage) }
        }
    }

    private fun Throwable.userMessage(fallback: String): String =
        message?.takeIf { it.isNotBlank() }?.take(180) ?: fallback

    private suspend fun ignoreSuspend(block: suspend () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
        }
    }
}
