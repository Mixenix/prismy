package io.prismy.app

import io.prismy.core.audio.PlaybackController
import io.prismy.core.linux.DirectoryPicker
import io.prismy.core.linux.MprisService
import io.prismy.core.linux.SystemTrayService
import io.prismy.core.lyrics.LyricsRepository
import io.prismy.core.music.MusicRepository
import io.prismy.core.storage.CacheDirectoryProvider
import io.prismy.core.storage.CacheManager
import io.prismy.core.storage.MusicLibraryRepository
import io.prismy.core.storage.OfflineDownloadManager
import io.prismy.core.storage.SecretStore
import io.prismy.core.storage.SettingsStore
import io.prismy.core.vpn.VpnController

/**
 * Composition root of the desktop application. Concrete adapters are wired in a later
 * milestone; this type documents the complete set of ports the UI layer depends on.
 */
data class AppContainer(
    val vpn: VpnController,
    val music: MusicRepository,
    val lyrics: LyricsRepository,
    val playback: PlaybackController,
    val cache: CacheManager,
    val cacheDirectory: CacheDirectoryProvider,
    val library: MusicLibraryRepository,
    val downloads: OfflineDownloadManager,
    val settings: SettingsStore,
    val secrets: SecretStore,
    val mpris: MprisService,
    val directoryPicker: DirectoryPicker,
    val tray: SystemTrayService,
)
