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
import io.prismy.core.music.CascadingStreamResolver
import io.prismy.core.music.DefaultMusicRepository
import io.prismy.core.music.InMemoryStreamUrlCache
import io.prismy.core.music.MusicApi
import io.prismy.core.music.MusicRepository
import io.prismy.core.music.SearchFilter
import io.prismy.core.music.StreamResolver
import io.prismy.core.music.Track
import io.prismy.core.music.innertube.InnerTubeBootstrap
import io.prismy.core.music.innertube.InnerTubeHttp
import io.prismy.core.music.innertube.InnerTubeMusicApi
import io.prismy.core.music.innertube.InnerTubePlayerSource
import io.prismy.core.music.innertube.MusicClientSettings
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
    val positional: List<String> = emptyList(),
)

internal fun parseM2Options(arguments: List<String>): M2Options {
    var route: RouteMode? = null
    var gl = "US"
    var hl = "ru"
    var limit = 10
    var silent = false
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
)

internal fun buildMusicStack(
    provider: ProxyEndpointProvider,
    settings: MusicClientSettings = MusicClientSettings(),
): MusicStack {
    val client = HttpClientFactory.create(provider, 10_000, 20_000)
    val bootstrap = InnerTubeBootstrap(client, settings)
    val http = InnerTubeHttp(client, bootstrap, settings)
    val newPipe = NewPipeExtractorGateway(client, settings)
    val api = InnerTubeMusicApi(http, newPipe)
    val resolver = CascadingStreamResolver(
        innerTube = InnerTubePlayerSource(http),
        newPipe = newPipe,
        external = YtDlpSource.locate()?.let { binary -> YtDlpSource(binary, provider) },
        cache = InMemoryStreamUrlCache(),
    )
    return MusicStack(
        repository = DefaultMusicRepository(api),
        api = api,
        resolver = resolver,
        httpClient = client,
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
    return withRoute(service, options) { provider ->
        val stack = buildMusicStack(provider, MusicClientSettings().withOptions(options))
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
    return withRoute(service, options) { provider ->
        val stack = buildMusicStack(provider, MusicClientSettings().withOptions(options))
        val track = stack.api.track(videoId)
        if (track == null) {
            System.err.println("Track metadata is not available for $videoId")
            return@withRoute 1
        }
        val repository = CascadingLyricsRepository(
            providers = listOf(
                LrclibProvider(stack.httpClient),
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
        System.err.println("Usage: cli play <videoId> [route flags]")
        return 2
    }
    return withRoute(service, options) { provider ->
        val stack = buildMusicStack(provider, MusicClientSettings().withOptions(options))
        val track = stack.api.track(videoId)
            ?: Track(videoId = videoId, title = videoId, artists = emptyList())
        val workingDirectory = streamWorkingDirectory()
        val server = DefaultLocalStreamServer(
            client = stack.httpClient,
            resolver = stack.resolver,
            workingDirectory = workingDirectory,
        )
        val mpvConfig = MpvPlayerConfig(
            extraArguments = if (options.silent) listOf("--ao=null") else emptyList(),
        )
        val player = MpvAudioPlayer(config = mpvConfig)
        val controller = DefaultPlaybackController(
            resolver = stack.resolver,
            server = server,
            player = player,
            cache = NoOpStreamCachePort(),
            playerEvents = player.events,
        )
        val cleanup = Thread({
            try {
                runBlocking { server.stop() }
            } catch (_: Exception) {
                // shutdown must not fail
            }
            try {
                runBlocking { player.release() }
            } catch (_: Exception) {
                // shutdown must not fail
            }
            try {
                java.nio.file.Files.deleteIfExists(mpvConfig.socketPath)
            } catch (_: Exception) {
                // stale socket is harmless
            }
        }, "prismy-cli-play-shutdown")
        Runtime.getRuntime().addShutdownHook(cleanup)
        try {
            println("Playing: ${track.title} — ${track.artistLine}")
            try {
                controller.playNow(track)
            } catch (error: Exception) {
                System.err.println("Playback failed: ${error.message ?: error::class.simpleName}")
                return@withRoute 1
            }
            val deadline = System.currentTimeMillis() +
                ((track.durationSeconds ?: 300).coerceIn(30, 900) + 60) * 1_000L
            while (System.currentTimeMillis() < deadline) {
                delay(500)
                val state = controller.playbackState.value
                when (state.status) {
                    PlaybackStatus.ENDED -> return@withRoute 0
                    PlaybackStatus.ERROR -> {
                        System.err.println("Playback failed: ${state.error?.message ?: "unknown error"}")
                        return@withRoute 1
                    }
                    else -> Unit
                }
            }
            0
        } finally {
            try {
                Runtime.getRuntime().removeShutdownHook(cleanup)
            } catch (_: IllegalStateException) {
                // shutting down
            }
            try {
                controller.close()
            } catch (_: Exception) {
                // best effort
            }
            try {
                player.release()
            } catch (_: Exception) {
                // best effort
            }
            try {
                java.nio.file.Files.deleteIfExists(mpvConfig.socketPath)
            } catch (_: Exception) {
                // stale socket is harmless
            }
            try {
                server.stop()
            } catch (_: Exception) {
                // best effort
            }
        }
    }
}

private fun streamWorkingDirectory(): java.nio.file.Path {
    val cacheHome = System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() }
        ?.let { java.nio.file.Path.of(it) }
        ?: java.nio.file.Path.of(System.getProperty("user.home"), ".cache")
    return cacheHome.resolve("prismy").resolve("tmp")
}

internal fun printTrack(track: Track) {
    val duration = track.durationSeconds?.let { seconds ->
        "%d:%02d".format(seconds / 60, seconds % 60)
    } ?: "--:--"
    val artists = track.artistLine.ifBlank { "unknown artist" }
    println("${track.videoId}  $duration  ${track.title}  —  $artists")
}
