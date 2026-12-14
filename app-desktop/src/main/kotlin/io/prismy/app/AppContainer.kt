@file:Suppress("UNUSED_EXPRESSION", "UNUSED_VALUE", "UNNECESSARY_NOT_NULL_ASSERTION")

package io.prismy.app

import io.prismy.core.audio.AudioPlayer
import io.prismy.core.audio.DefaultLocalStreamServer
import io.prismy.core.audio.DefaultPlaybackController
import io.prismy.core.audio.MpvAudioPlayer
import io.prismy.core.audio.MpvPlayerConfig
import io.prismy.core.audio.PlaybackController
import io.prismy.core.audio.PlaybackStatus
import io.prismy.core.audio.RepeatMode
import io.prismy.core.audio.StreamCachePort
import io.prismy.core.linux.DefaultDirectoryPicker
import io.prismy.core.linux.DefaultMprisService
import io.prismy.core.linux.MprisService
import io.prismy.core.linux.NoOpMprisService
import io.prismy.core.platform.FilePermissions
import io.prismy.core.platform.OperatingSystem
import io.prismy.core.linux.DirectoryPicker
import io.prismy.core.linux.MprisCommandListener
import io.prismy.core.linux.MprisLoopStatus
import io.prismy.core.linux.MprisMetadata
import io.prismy.core.linux.MprisPlaybackStatus
import io.prismy.core.linux.SystemTrayService
import io.prismy.core.lyrics.CascadingLyricsRepository
import io.prismy.core.lyrics.LocalLrcProvider
import io.prismy.core.lyrics.LrclibProvider
import io.prismy.core.lyrics.LyricsRepository
import io.prismy.core.lyrics.YouTubeMusicLyricsProvider
import io.prismy.core.lyrics.YouTubeMusicLyricsTransport
import io.prismy.core.music.AudioQuality
import io.prismy.core.music.CascadingStreamResolver
import io.prismy.core.music.DefaultMusicRepository
import io.prismy.core.music.DefaultTrackPrefetcher
import io.prismy.core.music.InMemoryStreamUrlCache
import io.prismy.core.music.MusicApi
import io.prismy.core.music.MusicRepository
import io.prismy.core.music.StreamResolver
import io.prismy.core.music.Track
import io.prismy.core.music.auth.GoogleAccountInfoFetcher
import io.prismy.core.music.auth.GoogleAuthProvider
import io.prismy.core.music.auth.GoogleCookieParser
import io.prismy.core.music.auth.GoogleSessionInfoFetcher
import io.prismy.core.music.auth.InnerTubeAuthInterceptor
import io.prismy.core.music.innertube.InnerTubeBootstrap
import io.prismy.core.music.innertube.InnerTubeHttp
import io.prismy.core.music.innertube.InnerTubeMusicApi
import io.prismy.core.music.innertube.InnerTubePlayerSource
import io.prismy.core.music.innertube.MusicClientSettings
import io.prismy.core.music.innertube.SignedInPlayerSource
import io.prismy.core.music.innertube.VisionOsClient
import io.prismy.core.music.innertube.VisionOsStreamSource
import io.prismy.core.music.newpipe.NewPipeExtractorGateway
import io.prismy.core.music.ytdlp.YtDlpSource
import io.prismy.core.storage.CacheDirectoryProvider
import io.prismy.core.storage.CacheEntry
import io.prismy.core.storage.CacheManager
import io.prismy.core.storage.CacheMigrationAction
import io.prismy.core.storage.CacheMigrationProgress
import io.prismy.core.storage.CacheStats
import io.prismy.core.storage.DefaultCacheDirectoryProvider
import io.prismy.core.storage.DefaultCacheManager
import io.prismy.core.storage.DefaultOfflineDownloadManager
import io.prismy.core.storage.EncryptedSecretStore
import io.prismy.core.storage.GoogleAccountStore
import io.prismy.core.storage.MusicLibraryRepository
import io.prismy.core.storage.OfflineContent
import io.prismy.core.storage.OfflineContentSource
import io.prismy.core.storage.SqliteDatabase
import io.prismy.core.storage.SqliteMusicLibraryRepository
import io.prismy.core.storage.SqliteSettingsStore
import io.prismy.core.vpn.ConfigNormalizer
import io.prismy.core.vpn.DefaultVpnController
import io.prismy.core.vpn.Location
import io.prismy.core.vpn.LocationPing
import io.prismy.core.vpn.NormalizationOptions
import io.prismy.core.vpn.ProxyEndpointProvider
import io.prismy.core.vpn.Subscription
import io.prismy.core.vpn.SubscriptionService
import io.prismy.core.vpn.VpnController
import io.prismy.core.vpn.VpnState
import io.prismy.core.vpn.config.ServerSocketPortAllocator
import io.prismy.core.vpn.config.TrackBConfigNormalizer
import io.prismy.core.vpn.crypto.JcaAesGcmDecryptor
import io.prismy.core.vpn.crypto.JcaCrypt5Cipher
import io.prismy.core.vpn.crypto.JsonKeyRing
import io.prismy.core.vpn.importing.DefaultLinkImporter
import io.prismy.core.vpn.net.HttpClientFactory
import io.prismy.core.vpn.ping.XraySpawnPinger
import io.prismy.core.vpn.runtime.DefaultXrayProcessManager
import io.prismy.core.vpn.runtime.XrayInstallationResolver
import io.prismy.core.vpn.subscription.DefaultSubscriptionService
import io.prismy.core.vpn.subscription.HappSubscriptionDecryptor
import io.prismy.core.vpn.subscription.HappSubscriptionParser
import io.prismy.core.vpn.subscription.OkHttpSubscriptionFetcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

class MusicStack(
    val repository: MusicRepository,
    val api: MusicApi,
    val resolver: StreamResolver,
    val httpClient: OkHttpClient,
    val innertubeHttp: InnerTubeHttp,
    val settings: MusicClientSettings,
)

/**
 * Composition root of the desktop app. Construction only opens local state; [start] performs
 * best-effort network/VPN restoration and starts the long-lived MPRIS service.
 */
class AppContainer private constructor(
    val paths: AppPaths,
    val scope: CoroutineScope,
    private val database: SqliteDatabase,
    val secrets: EncryptedSecretStore,
    val settingsStore: SqliteSettingsStore,
    val preferences: AppPreferences,
    val accountStore: GoogleAccountStore,
    val library: MusicLibraryRepository,
    val cacheDirectory: DefaultCacheDirectoryProvider,
    val cache: CacheManager,
    val subscriptionService: SubscriptionService,
    val vpn: VpnController,
    val music: MusicStack,
    val lyrics: LyricsRepository,
    val playback: PlaybackController,
    private val streamServer: DefaultLocalStreamServer,
    private val audioPlayer: MpvAudioPlayer,
    val audioEngine: io.prismy.core.audio.AudioPlayer,
    val imageClient: OkHttpClient,
    val musicSettings: MusicClientSettings,
    val offline: DefaultOfflineDownloadManager,
    val prefetcher: io.prismy.core.music.TrackPrefetcher,
    val directoryPicker: DirectoryPicker,
    val mpris: MprisService,
    val xrayBinary: Path? = null,
    val xrayAssets: Path? = null,
    val ytDlpBinary: Path? = null,
    val tray: SystemTrayService? = null,
) : AutoCloseable {

    @Volatile
    var currentPreferences: UiPreferences = UiPreferences()
    @Volatile var autoCacheEnabled: Boolean = true

    private val closed = AtomicBoolean(false)
    private var mprisStarted = false

    val cacheRoot: Path get() = cacheDirectory.currentRoot.value

    suspend fun start(initialPreferences: UiPreferences) {
        currentPreferences = initialPreferences
        playback.setVolume(initialPreferences.audio.volumePercent)
        ignore { playback.setRepeatMode(RepeatMode.OFF) }
        ignore { playback.setShuffle(false) }
        ignore { audioEngine.setSpeed(initialPreferences.audio.speed) }
        ignore { audioEngine.setPitch(initialPreferences.audio.pitch) }
        ignore { audioEngine.setNormalization(initialPreferences.audio.normalizationEnabled) }
        ignore { audioEngine.setEqualizer(preferences.equalizerSettings(initialPreferences.audio)) }
        ignore {
            subscriptionService.loadCached()
        }
        scope.launch {
            try {
                mpris.start()
                mprisStarted = true
            } catch (_: Exception) {
                mprisStarted = false
            }
        }
        startMprisSync()
        restoreVpn(initialPreferences)
    }

    private suspend fun restoreVpn(preferences: UiPreferences) {
        if (preferences.vpnRestoreMode == VpnRestoreMode.DIRECT || preferences.lastLocationId.isNullOrBlank()) {
            ignore { vpn.useDirectMode() }
            return
        }
        ignore { vpn.connect(preferences.lastLocationId!!) }
    }

    private fun startMprisSync() {
        scope.launch {
            combine(playback.playbackState, playback.queue) { state, queue -> state to queue }
                .collectLatest { (state, queue) ->
                    if (!mprisStarted) return@collectLatest
                    val track = state.track
                    val status = when (state.status) {
                        PlaybackStatus.PLAYING, PlaybackStatus.BUFFERING -> MprisPlaybackStatus.PLAYING
                        PlaybackStatus.PAUSED -> MprisPlaybackStatus.PAUSED
                        else -> MprisPlaybackStatus.STOPPED
                    }
                    ignore {
                        mpris.updateMetadata(
                            MprisMetadata(
                                trackId = track?.let { "/org/prismy/track/${it.videoId}" },
                                title = track?.title,
                                artists = track?.artists.orEmpty(),
                                album = track?.album,
                                artUrl = track?.let { localCoverUrl(it.videoId) },
                                lengthMicros = state.durationMs.takeIf { it > 0 }?.times(1000),
                            ),
                            state.durationMs.takeIf { it > 0 }?.times(1000),
                        )
                        mpris.updatePlaybackStatus(status, state.positionMs.coerceAtLeast(0) * 1000)
                        mpris.updateVolume((state.volumePercent / 100.0).coerceIn(0.0, 1.0))
                        mpris.updateLoopStatus(
                            when (queue.repeatMode) {
                                RepeatMode.OFF -> MprisLoopStatus.NONE
                                RepeatMode.ONE -> MprisLoopStatus.TRACK
                                RepeatMode.ALL -> MprisLoopStatus.PLAYLIST
                            },
                        )
                        mpris.updateShuffle(queue.shuffleEnabled)
                    }
                }
        }
    }

    fun localCoverUrl(videoId: String): String? = localCoverUri(cacheRoot, videoId)

    /** Live region/language update: every consumer shares the mutable MusicClientSettings. */
    fun updateRegion(gl: String, hl: String) {
        musicSettings.gl = gl.uppercase().filter(Char::isLetter).take(2).ifBlank { "US" }
        musicSettings.hl = hl.lowercase().filter(Char::isLetter).take(5).ifBlank { "en" }
    }

    fun updateForceProxyAll(enabled: Boolean) {
        (vpn as? DefaultVpnController)?.options = NormalizationOptions(forceProxyAll = enabled)
    }

    suspend fun migrateCache(
        target: Path,
        action: CacheMigrationAction,
        onProgress: (CacheMigrationProgress) -> Unit = {},
    ) = cacheDirectory.migrateTo(target, action, onProgress)

    suspend fun cacheStats(): CacheStats = cache.stats()

    suspend fun importCookies(raw: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val parsed = GoogleCookieParser.parse(raw)
            val info = GoogleSessionInfoFetcher(imageClient).fetch(parsed.cookieHeader)
            val withSession = parsed.copy(
                visitorData = info.visitorData,
                dataSyncId = info.dataSyncId,
            )
            val accountInfo = GoogleAccountInfoFetcher(imageClient).fetch(withSession)
            library.clearHistory()
            accountStore.importCookies(withSession, accountInfo?.name)
            accountInfo?.name?.takeIf { it.isNotBlank() } ?: "YouTube Music"
        }
    }

    suspend fun logoutAccount() {
        library.clearHistory()
        accountStore.clear()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        ignoreBlock { kotlinx.coroutines.runBlocking { shutdownInternal() } }
        scope.cancel()
    }

    suspend fun shutdown() {
        if (!closed.compareAndSet(false, true)) return
        try {
            shutdownInternal()
        } finally {
            scope.cancel()
        }
    }

    private suspend fun shutdownInternal() {
        ignore { playback.stop() }
        ignore { (playback as? DefaultPlaybackController)?.close() }
        ignore { audioPlayer.release() }
        ignore { streamServer.stop() }
        ignore { mpris.stop() }
        ignore { vpn.disconnect() }
        ignore { (offline as AutoCloseable).close() }
        ignore { database.close() }
    }

    private fun ignoreBlock(block: () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
        }
    }

    private suspend fun ignore(block: suspend () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
        }
    }

    companion object {
        suspend fun create(paths: AppPaths = AppPaths.default()): AppContainer = withContext(Dispatchers.IO) {
            Files.createDirectories(paths.dataDir)
            Files.createDirectories(paths.cacheDir)
            Files.createDirectories(paths.configDir)
            Files.createDirectories(paths.runtimeDir)
            FilePermissions.restrictToOwner(paths.dataDir, isDirectory = true)
            FilePermissions.restrictToOwner(paths.configDir, isDirectory = true)
            FilePermissions.restrictToOwner(paths.runtimeDir, isDirectory = true)

            val database = SqliteDatabase.open(paths.databaseFile).also { it.migrate() }
            val secrets = EncryptedSecretStore(paths.dataDir)
            val settingsStore = SqliteSettingsStore(database)
            val preferences = AppPreferences(settingsStore)
            val loadedPreferences = preferences.load()
            val accountStore = GoogleAccountStore(secrets).also { it.initialize() }
            val library = SqliteMusicLibraryRepository(database)
            val cacheDirectory = DefaultCacheDirectoryProvider(
                defaultRoot = paths.cacheDir,
                rootStateFile = paths.cacheRootStateFile,
                database = database,
            )
            val cache = DefaultCacheManager(
                database = database,
                cacheRoot = { cacheDirectory.currentRoot.value },
                autoCacheLimitBytes = { loadedPreferences.cacheLimitBytes },
            )
            val subscriptionCache = AppSubscriptionCache(secrets)
            val keyRing = JsonKeyRing.bundled()
            lateinit var vpnController: VpnController
            val endpointProvider = ProxyEndpointProvider {
                (vpnController as? ProxyEndpointProvider)?.currentEndpoint()
            }
            val subscriptionService = DefaultSubscriptionService(
                importer = DefaultLinkImporter(JcaCrypt5Cipher(keyRing)),
                fetcher = OkHttpSubscriptionFetcher(endpointProvider),
                decryptor = HappSubscriptionDecryptor(JcaAesGcmDecryptor(keyRing)),
                parser = HappSubscriptionParser(),
                cache = subscriptionCache,
            )
            val projectDirectory = System.getProperty("prismy.projectDir")
                ?.takeIf { it.isNotBlank() }
                ?.let(Path::of)
                ?: Path.of(System.getProperty("user.dir"))
            val installation = runCatching {
                XrayInstallationResolver.resolve(projectDirectory = projectDirectory)
            }.getOrNull()
            val ytDlpBinary = YtDlpSource.locate(projectRoot = projectDirectory)
            System.err.println(
                "Prismy runtime: xray=${installation?.binary ?: "not found"}; " +
                    "assets=${installation?.assetDirectory ?: "not found"}; " +
                    "yt-dlp=${ytDlpBinary ?: "not found"}",
            )
            vpnController = if (installation != null) {
                val normalizer = TrackBConfigNormalizer()
                val allocator = ServerSocketPortAllocator()
                DefaultVpnController(
                    subscriptionService = subscriptionService,
                    normalizer = normalizer,
                    portAllocator = allocator,
                    xrayManager = DefaultXrayProcessManager(installation, installShutdownHook = false),
                    pinger = XraySpawnPinger(normalizer, installation, allocator),
                    options = NormalizationOptions(forceProxyAll = loadedPreferences.forceProxyAll),
                )
            } else {
                UnavailableVpnController()
            }
            val vpn: VpnController = vpnController

            val baseClient = HttpClientFactory.create(endpointProvider, 10_000, 20_000)
            val musicClient = baseClient.newBuilder()
                .addInterceptor(io.prismy.core.audio.GooglevideoStreamInterceptor())
                .addInterceptor(InnerTubeAuthInterceptor(accountStore))
                .build()
            val musicSettings = MusicClientSettings(gl = loadedPreferences.gl, hl = loadedPreferences.hl)
            val bootstrap = InnerTubeBootstrap(musicClient, musicSettings)
            val innertubeHttp = InnerTubeHttp(musicClient, bootstrap, musicSettings, accountStore)
            val newPipe = NewPipeExtractorGateway(musicClient, musicSettings)
            val api = InnerTubeMusicApi(innertubeHttp, newPipe, accountStore)
            val resolver = CascadingStreamResolver(
                innerTube = InnerTubePlayerSource(innertubeHttp),
                newPipe = newPipe,
                external = ytDlpBinary?.let { binary ->
                    YtDlpSource(binary, endpointProvider, cookieProvider = { accountStore.cookieHeader() })
                },
                cache = InMemoryStreamUrlCache(),
                visionOs = VisionOsStreamSource(VisionOsClient(musicClient, musicSettings)),
                account = SignedInPlayerSource(innertubeHttp, accountStore),
            )
            val music = MusicStack(
                repository = DefaultMusicRepository(api),
                api = api,
                resolver = resolver,
                httpClient = musicClient,
                innertubeHttp = innertubeHttp,
                settings = musicSettings,
            )
            val lyrics = CascadingLyricsRepository(
                providers = listOf(
                    LrclibProvider(musicClient),
                    YouTubeMusicLyricsProvider(AppYouTubeLyricsTransport(innertubeHttp)),
                    LocalLrcProvider(paths.cacheDir.resolve("lyrics")),
                ),
            )
            val server = DefaultLocalStreamServer(
                client = musicClient,
                resolver = resolver,
                workingDirectory = paths.cacheDir.resolve("tmp"),
            )
            val player = MpvAudioPlayer(
                config = MpvPlayerConfig(
                    executable = io.prismy.core.audio.defaultMpvExecutable(),
                    socketPath = if (OperatingSystem.current() == OperatingSystem.WINDOWS) {
                        io.prismy.core.audio.NamedPipeMpvIpcClient.pipePathFor(java.util.UUID.randomUUID().toString())
                    } else {
                        paths.runtimeDir.resolve("mpv.sock")
                    },
                    volumePercent = loadedPreferences.audio.volumePercent,
                    speed = loadedPreferences.audio.speed,
                ),
            )
            val cachePortHolder = java.util.concurrent.atomic.AtomicReference<AppContainer?>(null)
            val cachePort = AppStreamCacheAdapter(
                cache,
                { cacheDirectory.currentRoot.value },
                { cachePortHolder.get()?.autoCacheEnabled ?: loadedPreferences.autoCacheEnabled },
            )
            val playback = DefaultPlaybackController(
                resolver = resolver,
                server = server,
                player = player,
                cache = cachePort,
                playerEvents = player.events,
            )
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val offlineSource = AppOfflineContentSource(music, lyrics, musicClient, cacheDirectory)
            val offline = DefaultOfflineDownloadManager(
                source = offlineSource,
                cache = cache,
                cacheRoot = { cacheDirectory.currentRoot.value },
                scope = scope,
            )
            val mpris: MprisService = if (OperatingSystem.current() == OperatingSystem.LINUX) {
                DefaultMprisService(
                    scope = scope,
                    commandListener = AppMprisListener(playback),
                )
            } else {
                NoOpMprisService()
            }
            val prefetcher = DefaultTrackPrefetcher(resolver, scope)
            val container = AppContainer(
                paths = paths,
                scope = scope,
                database = database,
                secrets = secrets,
                settingsStore = settingsStore,
                preferences = preferences,
                accountStore = accountStore,
                library = library,
                cacheDirectory = cacheDirectory,
                cache = cache,
                subscriptionService = subscriptionService,
                vpn = vpn,
                music = music,
                lyrics = lyrics,
                playback = playback,
                streamServer = server,
                audioPlayer = player,
                audioEngine = player,
                imageClient = musicClient,
                musicSettings = musicSettings,
                offline = offline,
                prefetcher = prefetcher,
                directoryPicker = PlatformDirectoryPicker(),
                mpris = mpris,
                xrayBinary = installation?.binary,
                xrayAssets = installation?.assetDirectory,
                ytDlpBinary = ytDlpBinary,
                tray = null,
            )
            container.currentPreferences = loadedPreferences
            container.autoCacheEnabled = loadedPreferences.autoCacheEnabled
            cachePortHolder.set(container)
            (container.playback as? io.prismy.core.audio.DefaultPlaybackController)?.apply {
                trackPrefetcher = prefetcher
                audioQualityProvider = { container.currentPreferences.audioQuality }
            }
            container.streamServer.audioQualityProvider = { container.currentPreferences.audioQuality }
            container
        }
    }
}

private class UnavailableVpnController : VpnController {
    private val mutableState = MutableStateFlow<VpnState>(VpnState.Stopped)
    override val state: StateFlow<VpnState> = mutableState.asStateFlow()
    private val mutableLocations = MutableStateFlow<List<Location>>(emptyList())
    override val locations: StateFlow<List<Location>> = mutableLocations.asStateFlow()
    private val mutableSubscription = MutableStateFlow<Subscription?>(null)
    override val subscription: StateFlow<Subscription?> = mutableSubscription.asStateFlow()

    override suspend fun importLink(rawInput: String): Subscription =
        throw IllegalStateException("xray is not available in this installation")

    override suspend fun refreshSubscription(): Subscription =
        throw IllegalStateException("xray is not available in this installation")

    override suspend fun connect(locationId: String) = Unit

    override suspend fun useDirectMode() {
        mutableState.value = VpnState.Direct
    }

    override suspend fun disconnect() {
        mutableState.value = VpnState.Stopped
    }

    override suspend fun pingLocations(): List<LocationPing> = emptyList()
}

internal class AppYouTubeLyricsTransport(private val http: InnerTubeHttp) : YouTubeMusicLyricsTransport {
    override suspend fun next(videoId: String) = http.webPost(
        "next",
        kotlinx.serialization.json.buildJsonObject {
            put("videoId", videoId)
            put("isAudioOnly", true)
        },
    )

    override suspend fun browse(browseId: String, params: String?) = http.webPost(
        "browse",
        kotlinx.serialization.json.buildJsonObject {
            put("browseId", browseId)
            params?.let { put("params", it) }
        },
    )

    override suspend fun syncedBrowse(browseId: String) = runCatching {
        http.androidMusicPost(
            "browse",
            kotlinx.serialization.json.buildJsonObject { put("browseId", browseId) },
        )
    }.getOrNull()
}

private class AppMprisListener(private val playback: PlaybackController) : MprisCommandListener {
    override suspend fun onPlay() {
        if (playback.playbackState.value.status != PlaybackStatus.PLAYING) playback.togglePlayPause()
    }

    override suspend fun onPause() {
        if (playback.playbackState.value.status == PlaybackStatus.PLAYING) playback.togglePlayPause()
    }

    override suspend fun onPlayPause() = playback.togglePlayPause()
    override suspend fun onStop() = playback.stop()
    override suspend fun onNext() = playback.next()
    override suspend fun onPrevious() = playback.previous()
    override suspend fun onSeek(offsetMicros: Long) {
        val next = (playback.playbackState.value.positionMs + offsetMicros / 1000).coerceAtLeast(0)
        playback.seekTo(next)
    }

    override suspend fun onSetPosition(trackId: String, positionMicros: Long) = playback.seekTo(positionMicros / 1000)
    override suspend fun onSetVolume(volume: Double) = playback.setVolume((volume * 100).roundToInt())
    override suspend fun onSetLoop(loopStatus: MprisLoopStatus) = playback.setRepeatMode(
        when (loopStatus) {
            MprisLoopStatus.NONE -> RepeatMode.OFF
            MprisLoopStatus.TRACK -> RepeatMode.ONE
            MprisLoopStatus.PLAYLIST -> RepeatMode.ALL
        },
    )
    override suspend fun onSetShuffle(shuffle: Boolean) = playback.setShuffle(shuffle)
}

private class AppStreamCacheAdapter(
    private val cache: CacheManager,
    private val root: () -> Path,
    private val enabled: () -> Boolean,
) : StreamCachePort {
    override fun cachedFile(videoId: String): Path? {
        val entry = kotlinx.coroutines.runBlocking { cache.find(videoId) } ?: return null
        val base = root().toAbsolutePath().normalize()
        val file = base.resolve(entry.audioRelativePath).normalize()
        return file.takeIf { it.startsWith(base) && Files.isRegularFile(it) }
    }

    override fun onCompleted(videoId: String, extension: String, sizeBytes: Long, file: Path) {
        if (!enabled()) return
        kotlinx.coroutines.runBlocking {
            val base = root().toAbsolutePath().normalize()
            val target = base.resolve("audio").resolve("$videoId.${extension.filter { it.isLetterOrDigit() }.ifBlank { "bin" }}")
            Files.createDirectories(target.parent)
            Files.move(file, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            cache.registerAutoCache(
                CacheEntry(
                    videoId = videoId,
                    audioRelativePath = "audio/${target.fileName}",
                    sizeBytes = if (sizeBytes > 0) sizeBytes else runCatching { Files.size(target) }.getOrDefault(0),
                    lastAccessedAt = Instant.now(),
                    pinnedOffline = false,
                    title = videoId,
                    artist = "",
                ),
            )
        }
    }
}

private class AppOfflineContentSource(
    private val music: MusicStack,
    private val lyricsRepository: LyricsRepository,
    private val client: OkHttpClient,
    private val cacheDirectory: CacheDirectoryProvider,
) : OfflineContentSource {
    override suspend fun albumTracks(albumId: String): List<Track> = music.api.album(albumId).tracks

    override suspend fun playlistTracks(playlistId: String): List<Track> = music.api.playlist(playlistId).tracks

    override suspend fun download(
        track: Track,
        directory: Path,
        onProgress: (Int) -> Unit,
    ): OfflineContent {
        val stream = music.resolver.resolve(track.videoId, AudioQuality.STANDARD)
        Files.createDirectories(directory)
        val extension = when {
            stream.mimeType.contains("webm") -> "webm"
            stream.mimeType.contains("mp4") -> "m4a"
            else -> "audio"
        }
        val audio = directory.resolve("audio.$extension")
        client.newCall(Request.Builder().url(stream.url).header("User-Agent", "Prismy/1.0").build()).execute().use { response ->
            if (!response.isSuccessful) error("audio download failed (${response.code})")
            val body = response.body
            val total = body.contentLength().takeIf { it > 0 }
            body.byteStream().use { input ->
                Files.newOutputStream(audio, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var written = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        onProgress(total?.let { ((written * 100) / it).coerceIn(0, 100).toInt() } ?: 0)
                    }
                }
            }
        }
        val cover = track.thumbnailUrl?.let { url -> downloadCover(url, directory) }
        val lyricsResult = runCatching {
            lyricsRepository.find(
                io.prismy.core.lyrics.LyricsQuery(
                    videoId = track.videoId,
                    title = track.title,
                    artist = track.artistLine,
                    album = track.album,
                    durationSeconds = track.durationSeconds,
                ),
            )
        }.getOrNull()
        onProgress(100)
        return OfflineContent(
            audioFile = audio,
            audioExtension = extension,
            coverFile = cover,
            lyricsText = lyricsResult?.let(::lyricsAsLrc),
        )
    }

    private fun downloadCover(url: String, directory: Path): Path? = runCatching {
        client.newCall(Request.Builder().url(url).header("User-Agent", "Prismy/1.0").build()).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val target = directory.resolve("cover.jpg")
            response.body.byteStream().use { input -> Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING) }
            target
        }
    }.getOrNull()

    private fun lyricsAsLrc(lyrics: io.prismy.core.lyrics.Lyrics): String =
        if (lyrics.synced) {
            lyrics.lines.joinToString("\n") { line ->
                val minutes = line.startMs / 60_000
                val seconds = (line.startMs / 1_000) % 60
                val hundredths = (line.startMs % 1_000) / 10
                "[%02d:%02d.%02d]%s".format(minutes, seconds, hundredths, line.text)
            }
        } else {
            lyrics.plainText ?: lyrics.lines.joinToString("\n") { it.text }
        }
}
