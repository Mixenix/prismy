package io.prismy.cli

import io.prismy.core.audio.DefaultLocalStreamServer
import io.prismy.core.audio.DefaultPlaybackController
import io.prismy.core.audio.MpvAudioPlayer
import io.prismy.core.audio.MpvPlayerConfig
import io.prismy.core.audio.NoOpStreamCachePort
import io.prismy.core.audio.PlaybackStatus
import io.prismy.core.lyrics.CascadingLyricsRepository
import io.prismy.core.lyrics.LocalLrcProvider
import io.prismy.core.lyrics.Lyrics
import io.prismy.core.lyrics.LyricsQuery
import io.prismy.core.lyrics.LrclibProvider
import io.prismy.core.lyrics.YouTubeMusicLyricsProvider
import io.prismy.core.lyrics.YouTubeMusicLyricsTransport
import io.prismy.core.music.AudioQuality
import io.prismy.core.music.CascadingStreamResolver
import io.prismy.core.music.DefaultMusicRepository
import io.prismy.core.music.InMemoryStreamUrlCache
import io.prismy.core.music.MusicApi
import io.prismy.core.music.MusicError
import io.prismy.core.music.MusicRepository
import io.prismy.core.music.SearchFilter
import io.prismy.core.music.ResolvedStream
import io.prismy.core.music.StreamResolver
import io.prismy.core.music.Track
import kotlinx.serialization.json.put
import io.prismy.core.music.innertube.InnerTubeBootstrap
import io.prismy.core.music.innertube.InnerTubeHttp
import io.prismy.core.music.innertube.InnerTubeMusicApi
import io.prismy.core.music.innertube.InnerTubePlayerSource
import io.prismy.core.music.innertube.MusicClientSettings
import io.prismy.core.music.auth.GoogleAuthProvider
import io.prismy.core.music.auth.InnerTubeAuthInterceptor
import io.prismy.core.music.innertube.SignedInPlayerSource
import io.prismy.core.music.innertube.VisionOsClient
import io.prismy.core.music.innertube.VisionOsStreamSource
import io.prismy.core.music.newpipe.NewPipeExtractorGateway
import io.prismy.core.music.ytdlp.YtDlpSource
import io.prismy.core.vpn.ProxyEndpoint
import io.prismy.core.vpn.ProxyEndpointProvider
import io.prismy.core.vpn.SubscriptionService
import io.prismy.core.vpn.net.HttpClientFactory
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.net.URI

internal sealed interface RouteMode {
    data class Location(val id: String) : RouteMode
    data object Direct : RouteMode
    data class HttpProxy(val host: String, val port: Int) : RouteMode
}

internal data class M2Options(
    val route: RouteMode = RouteMode.Direct,
    val gl: String = "US",
    val hl: String = "ru",
    val limit: Int = 10,
    val silent: Boolean = false,
    val quality: AudioQuality = AudioQuality.STANDARD,
    val positional: List<String> = emptyList(),
)

internal fun parseM2Options(arguments: List<String>): M2Options {
    var route: RouteMode? = null
    var gl = "US"
    var hl = "ru"
    var limit = 10
    var silent = false
    var quality = AudioQuality.STANDARD
    val positional = mutableListOf<String>()
    var index = 0
    while (index < arguments.size) {
        when (val argument = arguments[index]) {
            "--location" -> {
                if (route != null) throw IllegalArgumentException("only one route option is allowed")
                route = RouteMode.Location(requireValue(arguments, ++index, "--location"))
            }
            "--direct" -> {
                if (route != null) throw IllegalArgumentException("only one route option is allowed")
                route = RouteMode.Direct
            }
            "--proxy" -> {
                if (route != null) throw IllegalArgumentException("only one route option is allowed")
                val uri = runCatching { URI(requireValue(arguments, ++index, "--proxy")) }.getOrElse {
                    throw IllegalArgumentException("invalid --proxy uri")
                }
                val port = uri.port
                if (port !in 1..65535) throw IllegalArgumentException("invalid --proxy port")
                route = RouteMode.HttpProxy(uri.host ?: "127.0.0.1", port)
            }
            "--gl" -> gl = requireValue(arguments, ++index, "--gl")
            "--hl" -> hl = requireValue(arguments, ++index, "--hl")
            "--limit" -> limit = requireValue(arguments, ++index, "--limit").toIntOrNull()
                ?.takeIf { it > 0 } ?: throw IllegalArgumentException("invalid --limit")
            "--silent" -> silent = true
            "--quality" -> quality = when (requireValue(arguments, ++index, "--quality").lowercase()) {
                "economy", "low" -> AudioQuality.ECONOMY
                "standard", "normal" -> AudioQuality.STANDARD
                "max", "high" -> AudioQuality.MAX
                else -> throw IllegalArgumentException("invalid --quality")
            }
            else -> {
                if (argument.startsWith("--")) throw IllegalArgumentException("unknown option $argument")
                positional += argument
            }
        }
        index++
    }
    return M2Options(
        route = route ?: RouteMode.Direct,
        gl = gl,
        hl = hl,
        limit = limit,
        silent = silent,
        quality = quality,
        positional = positional,
    )
}

private fun requireValue(arguments: List<String>, index: Int, flag: String): String =
    arguments.getOrNull(index)?.takeIf { it.isNotEmpty() }
        ?: throw IllegalArgumentException("$flag requires a value")

internal suspend fun <T> withRoute(
    service: SubscriptionService,
    options: M2Options,
    block: suspend (ProxyEndpointProvider) -> T,
): T = when (val route = options.route) {
    RouteMode.Direct -> block(ProxyEndpointProvider { null })
    is RouteMode.HttpProxy -> {
        val endpoint = ProxyEndpoint(
            host = route.host,
            socksPort = route.port,
            httpPort = route.port,
            entryPort = null,
        )
        block(ProxyEndpointProvider { endpoint })
    }
    is RouteMode.Location -> {
        val controller = createVpnController(service)
        try {
            controller.connect(route.id)
            block(controller)
        } finally {
            try {
                controller.disconnect()
            } catch (_: Exception) {
                // route cleanup is best effort
            }
        }
    }
}

internal class MusicStack(
    val repository: MusicRepository,
    val api: MusicApi,
    val resolver: StreamResolver,
    val httpClient: OkHttpClient,
    val innerTubeHttp: InnerTubeHttp,
)

internal fun buildMusicStack(
    provider: ProxyEndpointProvider,
    settings: MusicClientSettings = MusicClientSettings(),
    account: GoogleAuthProvider? = null,
): MusicStack {
    val baseClient = HttpClientFactory.create(provider, 10_000, 20_000)
    val client = if (account == null) {
        baseClient
    } else {
        baseClient.newBuilder().addInterceptor(InnerTubeAuthInterceptor(account)).build()
    }
    val bootstrap = InnerTubeBootstrap(client, settings)
    val http = InnerTubeHttp(client, bootstrap, settings, account)
    val newPipe = NewPipeExtractorGateway(client, settings)
    val api = InnerTubeMusicApi(http, newPipe, account)
    val resolver = CascadingStreamResolver(
        visionOs = VisionOsStreamSource(VisionOsClient(client, settings)),
        account = SignedInPlayerSource(http, account),
        innerTube = InnerTubePlayerSource(http),
        newPipe = newPipe,
        external = YtDlpSource.locate()?.let { binary ->
            YtDlpSource(binary, provider, cookieProvider = { account?.cookieHeader() })
        },
        cache = InMemoryStreamUrlCache(),
    )
    return MusicStack(
        repository = DefaultMusicRepository(api),
        api = api,
        resolver = resolver,
        httpClient = client,
        innerTubeHttp = http,
    )
}

internal fun MusicClientSettings.withOptions(options: M2Options): MusicClientSettings =
    copy(gl = options.gl, hl = options.hl)

internal suspend fun searchCommand(arguments: List<String>, service: SubscriptionService): Int {
    val options = try {
        parseM2Options(arguments)
    } catch (error: IllegalArgumentException) {
        System.err.println(error.message)
        return 2
    }
    val query = options.positional.joinToString(" ").trim()
    if (query.isEmpty()) {
        System.err.println("Usage: cli search <query> [--location <id> | --direct | --proxy <url>]")
        return 2
    }
    val account = loadAccount(CliPaths.default())
    return withRoute(service, options) { provider ->
        val stack = buildMusicStack(provider, MusicClientSettings().withOptions(options), account)
        val result = stack.repository.search(query, SearchFilter.SONGS)
        if (result.tracks.isEmpty()) {
            System.err.println("No tracks found for: $query")
            1
        } else {
            result.tracks.take(options.limit).forEach(::printTrack)
            0
        }
    }
}

internal suspend fun lyricsCommand(arguments: List<String>, service: SubscriptionService): Int {
    val options = try {
        parseM2Options(arguments)
    } catch (error: IllegalArgumentException) {
        System.err.println(error.message)
        return 2
    }
    val videoId = options.positional.firstOrNull()
    if (videoId.isNullOrBlank()) {
        System.err.println("Usage: cli lyrics <videoId> [route flags]")
        return 2
    }
    val account = loadAccount(CliPaths.default())
    return withRoute(service, options) { provider ->
        val stack = buildMusicStack(provider, MusicClientSettings().withOptions(options), account)
        val track = stack.api.track(videoId)
        if (track == null) {
            System.err.println("Track metadata is not available for $videoId")
            return@withRoute 1
        }
        val repository = CascadingLyricsRepository(
            providers = listOf(
                LrclibProvider(stack.httpClient),
                YouTubeMusicLyricsProvider(InnerTubeLyricsTransport(stack.innerTubeHttp)),
                LocalLrcProvider(defaultLyricsDirectory()),
            ),
        )
        val lyrics = repository.find(
            LyricsQuery(
                videoId = videoId,
                title = track.title,
                artist = track.artistLine,
                album = track.album,
                durationSeconds = track.durationSeconds,
            ),
        )
        if (lyrics == null) {
            System.err.println("No lyrics found for ${track.title}")
            1
        } else {
            printLyrics(track, lyrics)
            0
        }
    }
}

private fun printLyrics(track: Track, lyrics: Lyrics) {
    println("${track.title} — ${track.artistLine}")
    if (lyrics.synced && lyrics.lines.isNotEmpty()) {
        lyrics.lines.forEach { line ->
            val timestamp = "[%d:%02d]".format(line.startMs / 60_000, (line.startMs / 1_000) % 60)
            val text = if (line.words.isEmpty()) {
                line.text
            } else {
                line.words.joinToString("") { word -> word.text }
            }
            println("$timestamp $text")
        }
    } else {
        println(lyrics.plainText ?: "(empty)")
    }
}

private fun defaultLyricsDirectory(): java.nio.file.Path {
    val cacheHome = System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() }
        ?.let { java.nio.file.Path.of(it) }
        ?: java.nio.file.Path.of(System.getProperty("user.home"), ".cache")
    return cacheHome.resolve("prismy").resolve("lyrics")
}

internal suspend fun playCommand(arguments: List<String>, service: SubscriptionService): Int {
    val options = try {
        parseM2Options(arguments)
    } catch (error: IllegalArgumentException) {
        System.err.println(error.message)
        return 2
    }
    val videoId = options.positional.firstOrNull()
    if (videoId.isNullOrBlank()) {
        System.err.println("Usage: cli play <videoId> [route flags] [--silent]")
        return 2
    }
    val paths = CliPaths.default()
    return CliStorage(paths).use { storage ->
        val cached = storage.cache.find(videoId)
        if (cached != null) {
            val track = Track(
                videoId = videoId,
                title = cached.title,
                artists = listOf(cached.artist).filter { it.isNotBlank() },
                durationSeconds = cached.durationMs?.let { (it / 1000).toInt() },
            )
            println("Playing from cache (no VPN): ${track.title}")
            return@use playWithMpris(
                track = track,
                resolver = OFFLINE_RESOLVER,
                client = HttpClientFactory.createDirect(10_000, 20_000),
                cache = storage.cachePort { track },
                workingDirectory = storage.cacheRoot().resolve("tmp"),
                silent = options.silent,
                artUrl = coverFileUrl(storage.cacheRoot(), cached.coverRelativePath),
            )
        }
        val account = loadAccount(paths)
        withRoute(service, options) { provider ->
            val stack = buildMusicStack(provider, MusicClientSettings().withOptions(options), account)
            val track = stack.api.track(videoId)
                ?: Track(videoId = videoId, title = videoId, artists = emptyList())
            playWithMpris(
                track = track,
                resolver = InstrumentedStreamResolver(stack.resolver),
                client = stack.httpClient,
                cache = storage.cachePort { track },
                workingDirectory = storage.cacheRoot().resolve("tmp"),
                silent = options.silent,
                artUrl = null,
            )
        }
    }
}

private val OFFLINE_RESOLVER = object : StreamResolver {
    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream =
        throw MusicError.NotFound(videoId)
}

internal class InnerTubeLyricsTransport(
    private val http: InnerTubeHttp,
) : YouTubeMusicLyricsTransport {
    override suspend fun next(videoId: String): kotlinx.serialization.json.JsonObject =
        http.webPost(
            "next",
            kotlinx.serialization.json.buildJsonObject {
                put("videoId", videoId)
                put("isAudioOnly", true)
            },
        )

    override suspend fun browse(
        browseId: String,
        params: String?,
    ): kotlinx.serialization.json.JsonObject = http.webPost(
        "browse",
        kotlinx.serialization.json.buildJsonObject {
            put("browseId", browseId)
            params?.let { put("params", it) }
        },
    )

    override suspend fun syncedBrowse(browseId: String): kotlinx.serialization.json.JsonObject? =
        runCatching {
            http.androidMusicPost(
                "browse",
                kotlinx.serialization.json.buildJsonObject { put("browseId", browseId) },
            )
        }.getOrNull()
}

internal suspend fun likeCommand(arguments: List<String>, service: SubscriptionService): Int {
    val unlike = arguments.contains("--off")
    val filtered = arguments.filterNot { it == "--off" || it == "--on" }
    val options = try {
        parseM2Options(filtered)
    } catch (error: IllegalArgumentException) {
        System.err.println(error.message)
        return 2
    }
    val videoId = options.positional.firstOrNull()
    if (videoId.isNullOrBlank()) {
        System.err.println("Usage: cli like <videoId> [--off] [route flags]")
        return 2
    }
    val paths = CliPaths.default()
    val account = loadAccount(paths)
    if (account.status() !is io.prismy.core.music.auth.GoogleAccountStatus.Authenticated) {
        System.err.println("Connect a YouTube Music account to change likes")
        return 1
    }
    return withRoute(service, options) { provider ->
        val stack = buildMusicStack(provider, MusicClientSettings().withOptions(options), account)
        val changed = stack.api.setLiked(videoId, !unlike)
        if (!changed) {
            System.err.println("YouTube Music did not accept the like change")
            return@withRoute 1
        }
        val track = stack.api.track(videoId)
        if (track != null) {
            CliStorage(paths).use { storage -> storage.library.setFavorite(track, !unlike) }
        }
        println(if (unlike) "Unliked $videoId in YouTube Music and locally" else "Liked $videoId in YouTube Music and locally")
        0
    }
}

internal suspend fun homeCommand(arguments: List<String>, service: SubscriptionService): Int {
    val options = try {
        parseM2Options(arguments)
    } catch (error: IllegalArgumentException) {
        System.err.println(error.message)
        return 2
    }
    val account = loadAccount(CliPaths.default())
    println("Account: ${describeStatus(account.status())}")
    return withRoute(service, options) { provider ->
        val stack = buildMusicStack(provider, MusicClientSettings().withOptions(options), account)
        val sections = stack.api.home()
        if (sections.isEmpty()) {
            System.err.println("Home is empty (account may be required or YouTube refused the request)")
            1
        } else {
            sections.take(8).forEach { section ->
                println("== ${section.title}")
                section.items.take(options.limit).forEach { item ->
                    when (item) {
                        is io.prismy.core.music.MediaItem.Song -> printTrack(item.track)
                        is io.prismy.core.music.MediaItem.PlaylistRef -> println("${item.playlist.id}  [playlist]  ${item.playlist.title}")
                        is io.prismy.core.music.MediaItem.AlbumRef -> println("${item.album.id}  [album]  ${item.album.title}")
                        is io.prismy.core.music.MediaItem.ArtistRef -> println("${item.artist.id}  [artist]  ${item.artist.name}")
                    }
                }
            }
            0
        }
    }
}

internal suspend fun libraryCommand(arguments: List<String>, service: SubscriptionService): Int {
    val options = try {
        parseM2Options(arguments)
    } catch (error: IllegalArgumentException) {
        System.err.println(error.message)
        return 2
    }
    val account = loadAccount(CliPaths.default())
    val status = account.status()
    println("Account: ${describeStatus(status)}")
    if (status !is io.prismy.core.music.auth.GoogleAccountStatus.Authenticated) {
        System.err.println("Connect a YouTube Music account to read the account library")
        return 1
    }
    return withRoute(service, options) { provider ->
        val stack = buildMusicStack(provider, MusicClientSettings().withOptions(options), account)
        val liked = stack.api.likedTracks()
        val playlists = stack.api.userPlaylists()
        println("Liked tracks: ${liked.size}")
        liked.take(options.limit).forEach(::printTrack)
        println("Account playlists: ${playlists.size}")
        playlists.take(options.limit).forEach { playlist ->
            println("${playlist.id}  ${playlist.title}")
        }
        0
    }
}

internal class InstrumentedStreamResolver(
    private val delegate: StreamResolver,
) : StreamResolver {
    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream {
        val started = System.nanoTime()
        return try {
            delegate.resolve(videoId, quality).also { stream ->
                val millis = (System.nanoTime() - started) / 1_000_000
                System.err.println("Stream source: ${stream.source} (${millis} ms)")
            }
        } catch (error: Exception) {
            val millis = (System.nanoTime() - started) / 1_000_000
            System.err.println("Stream resolution failed after ${millis} ms: ${error::class.simpleName}")
            throw error
        }
    }
}

internal fun printTrack(track: Track) {
    val duration = track.durationSeconds?.let { seconds ->
        "%d:%02d".format(seconds / 60, seconds % 60)
    } ?: "--:--"
    val artists = track.artistLine.ifBlank { "unknown artist" }
    println("${track.videoId}  $duration  ${track.title}  —  $artists")
}
