package io.prismy.cli

import io.prismy.core.vpn.DefaultVpnController
import io.prismy.core.vpn.ImportError
import io.prismy.core.vpn.Location
import io.prismy.core.vpn.ProxyEndpoint
import io.prismy.core.vpn.ProxyEndpointProvider
import io.prismy.core.vpn.Subscription
import io.prismy.core.vpn.SubscriptionError
import io.prismy.core.vpn.SubscriptionService
import io.prismy.core.vpn.VpnError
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
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    val exitCode = runBlocking { runCli(args.toList()) }
    if (exitCode != 0) exitProcess(exitCode)
}

private suspend fun runCli(args: List<String>): Int {
    val paths = CliPaths.default()
    val cache = CliSubscriptionCache(paths.dataDirectory)
    val endpointHolder = MutableEndpointHolder()
    val service = buildSubscriptionService(cache, endpointHolder)

    return try {
        when (args.firstOrNull()) {
            "import" -> importCommand(args.drop(1), service)
            "locations" -> locationsCommand(service)
            "search" -> searchCommand(args.drop(1), service)
            "lyrics" -> lyricsCommand(args.drop(1), service)
            "play" -> playCommand(args.drop(1), service)
            "download" -> downloadCommand(args.drop(1), service)
            "cache-stats" -> cacheStatsCommand()
            "cache-dir" -> cacheDirCommand(args.drop(1))
            "cache-clear" -> cacheClearCommand(args.drop(1))
            "auth" -> authCommand(args.drop(1), service)
            "home" -> homeCommand(args.drop(1), service)
            "library" -> libraryCommand(args.drop(1), service)
            "like" -> likeCommand(args.drop(1), service)
            "serve" -> serveCommand(args.drop(1), service, endpointHolder, paths)
            "check" -> checkCommand(args.drop(1), service, endpointHolder)
            "stop" -> stopCommand(paths)
            null, "help", "--help", "-h" -> {
                printHelp()
                0
            }
            else -> {
                System.err.println("Unknown command: ${args.first()}")
                printHelp()
                2
            }
        }
    } catch (error: Throwable) {
        System.err.println(describeError(error))
        1
    }
}

private fun buildSubscriptionService(
    cache: CliSubscriptionCache,
    endpointHolder: ProxyEndpointProvider,
): SubscriptionService {
    val keyRing = JsonKeyRing.bundled()
    val importer = DefaultLinkImporter(JcaCrypt5Cipher(keyRing))
    val fetcher = OkHttpSubscriptionFetcher(endpointHolder)
    val decryptor = HappSubscriptionDecryptor(JcaAesGcmDecryptor(keyRing))
    return DefaultSubscriptionService(
        importer = importer,
        fetcher = fetcher,
        decryptor = decryptor,
        parser = HappSubscriptionParser(),
        cache = cache,
    )
}

private suspend fun importCommand(arguments: List<String>, service: SubscriptionService): Int {
    val input = when {
        arguments.isEmpty() -> null
        arguments.first() == "--file" -> arguments.getOrNull(1)?.let { path ->
            runCatching { Files.readString(Path.of(path)).trim() }.getOrNull()
        }
        else -> arguments.first()
    }
    if (input.isNullOrBlank()) {
        System.err.println("Usage: cli import <happ-link> | cli import --file <path>")
        return 2
    }

    val subscription = service.importLink(input)
    println("Imported: ${subscription.metadata.title ?: "(untitled)"}; locations=${subscription.locations.size}")
    subscription.locations.forEach { location ->
        println("  ${location.id}  ${location.remarks}")
    }
    return 0
}

private suspend fun locationsCommand(service: SubscriptionService): Int {
    val subscription = service.loadCached()
    if (subscription == null) {
        System.err.println("No cached subscription. Run: cli import --file <path>")
        return 1
    }
    printSubscription(subscription)
    return 0
}

private suspend fun serveCommand(
    arguments: List<String>,
    service: SubscriptionService,
    endpointHolder: MutableEndpointHolder,
    paths: CliPaths,
): Int {
    val locationId = arguments.firstOrNull()
    if (locationId == null) {
        System.err.println("Usage: cli serve <locationId>")
        return 2
    }
    service.loadCached() ?: run {
        System.err.println("No cached subscription. Run: cli import --file <path>")
        return 1
    }
    val controller = createVpnController(service)
    val shutdownCleanup = Thread({
        try {
            deleteServePid(paths)
        } catch (_: Exception) {
            // shutdown must not fail on a stale pid file
        }
        try {
            runBlocking { controller.disconnect() }
        } catch (_: Exception) {
            // xray manager has its own shutdown hook; this is best effort
        }
    }, "prismy-cli-serve-shutdown")
    Runtime.getRuntime().addShutdownHook(shutdownCleanup)
    return try {
        controller.connect(locationId)
        val endpoint = requireNotNull(controller.currentEndpoint()) { "xray endpoint is not available" }
        endpointHolder.endpoint = endpoint
        writeServePid(paths)
        println("xray ready: httpPort=${endpoint.httpPort} socksPort=${endpoint.socksPort}" +
            (endpoint.entryPort?.let { " entryPort=$it" } ?: ""))
        println("press Ctrl+C to stop")
        awaitCancellation()
    } finally {
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownCleanup)
        } catch (_: IllegalStateException) {
            // already shutting down
        }
        try {
            controller.disconnect()
        } catch (_: Exception) {
            // best effort; the serve command exits anyway
        }
        deleteServePid(paths)
    }
}

private suspend fun checkCommand(
    arguments: List<String>,
    service: SubscriptionService,
    endpointHolder: MutableEndpointHolder,
): Int {
    val locationId = arguments.firstOrNull()
    if (locationId == null) {
        System.err.println("Usage: cli check <locationId>")
        return 2
    }
    service.loadCached() ?: run {
        System.err.println("No cached subscription. Run: cli import --file <path>")
        return 1
    }
    val controller = createVpnController(service)
    return try {
        controller.connect(locationId)
        val endpoint = requireNotNull(controller.currentEndpoint()) { "xray endpoint is not available" }
        endpointHolder.endpoint = endpoint
        val client = HttpClientFactory.create(controller, 10_000, 20_000)
        val request = Request.Builder().url("https://api.ipify.org").get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                System.err.println("ipify request failed with HTTP ${response.code}")
                return 1
            }
            val ip = response.body.string().trim()
            println("egress ip: $ip")
        }
        0
    } finally {
        try {
            controller.disconnect()
        } catch (_: Exception) {
            // best effort; the check command exits anyway
        }
        endpointHolder.endpoint = null
    }
}

private fun stopCommand(paths: CliPaths): Int {
    if (!Files.isRegularFile(paths.servePidFile)) {
        System.err.println("No running 'cli serve' pid file")
        return 1
    }
    val pid = runCatching { Files.readString(paths.servePidFile).trim().toLong() }.getOrNull()
    if (pid == null) {
        System.err.println("Invalid pid file")
        return 1
    }
    val handle = ProcessHandle.of(pid).orElse(null)
    if (handle == null || !handle.isAlive) {
        Files.deleteIfExists(paths.servePidFile)
        System.err.println("Serve process is not running")
        return 1
    }
    handle.destroy()
    Files.deleteIfExists(paths.servePidFile)
    println("Stopped serve process $pid")
    return 0
}

internal fun createVpnController(service: SubscriptionService): DefaultVpnController {
    val installation = XrayInstallationResolver.resolve(
        projectDirectory = Path.of(System.getProperty("user.dir")),
    ) ?: throw VpnError.XrayBinaryNotFound(listOf("xray on PATH", "tools/xray/xray"))
    val normalizer = TrackBConfigNormalizer()
    val allocator = ServerSocketPortAllocator()
    val manager = DefaultXrayProcessManager(installation)
    val pinger = XraySpawnPinger(normalizer, installation, allocator)
    return DefaultVpnController(
        subscriptionService = service,
        normalizer = normalizer,
        portAllocator = allocator,
        xrayManager = manager,
        pinger = pinger,
    )
}

private fun writeServePid(paths: CliPaths) {
    Files.createDirectories(paths.runtimeDirectory)
    Files.writeString(paths.servePidFile, ProcessHandle.current().pid().toString())
}

private fun deleteServePid(paths: CliPaths) {
    try {
        Files.deleteIfExists(paths.servePidFile)
    } catch (_: Exception) {
        // stale pid file is harmless
    }
}

private fun printSubscription(subscription: Subscription) {
    println("Subscription: ${subscription.metadata.title ?: "(untitled)"}")
    subscription.metadata.announce?.let { println("Announce: $it") }
    subscription.metadata.supportUrl?.let { println("Support: $it") }
    subscription.metadata.updateIntervalHours?.let { println("Update interval: ${it}h") }
    subscription.metadata.userInfo?.let { info ->
        println(
            "Traffic: upload=${info.uploadBytes ?: 0} download=${info.downloadBytes ?: 0} " +
                "total=${info.totalBytes ?: 0} expire=${info.expireEpochSeconds ?: 0}",
        )
    }
    subscription.locations.forEach { location: Location ->
        println("  ${location.id}  ${location.remarks}")
    }
}

private fun describeError(error: Throwable): String = when (error) {
    is ImportError.DecoyDetected ->
        "Provider returned a decoy subscription; the working cache was kept"
    is ImportError.UnknownMarker ->
        "This crypt5 key marker is not supported by the v1 keyring"
    is ImportError.UnsupportedCryptVersion ->
        "Happ ${error.version.scheme} is not supported in v1 (only crypt5)"
    is ImportError.BlankInput ->
        "Import input is empty"
    is ImportError.UnsupportedInput ->
        "Unsupported link format"
    is ImportError.MalformedPayload ->
        "Malformed Happ payload"
    is ImportError.DecryptionFailed ->
        "Happ decryption failed"
    is SubscriptionError.HttpStatusFailure ->
        "Subscription endpoint responded with HTTP ${error.statusCode}"
    is SubscriptionError.NetworkFailure ->
        "Network failure while contacting ${error.host}"
    is SubscriptionError.BodyDecryptionFailed ->
        "AES-GCM subscription decryption failed"
    is SubscriptionError.KeyExpired ->
        "Subscription key is expired or revoked"
    is VpnError.XrayBinaryNotFound ->
        "xray binary not found (install xray or place it in tools/xray/xray)"
    is VpnError.MissingGeoAssets ->
        "xray geo assets are missing (geoip.dat/geosite.dat next to the xray binary)"
    is VpnError.UnsupportedXrayVersion ->
        "xray version is not supported (need major >= 26)"
    is VpnError.PortsNotReady ->
        "xray listeners did not become ready in time"
    is VpnError.UnknownLocation ->
        "Unknown location id"
    else -> "${error::class.simpleName}: ${redact(error.message.orEmpty())}"
}

private fun redact(message: String): String = message
    .replace(Regex("happ://\\S+"), "<redacted-link>")
    .replace(Regex("https?://\\S+"), "<redacted-url>")

private class MutableEndpointHolder : ProxyEndpointProvider {
    @Volatile
    var endpoint: ProxyEndpoint? = null

    override fun currentEndpoint(): ProxyEndpoint? = endpoint
}

private fun printHelp() {
    println(
        """
        Prismy CLI — M1 verification tool

        Commands:
          import <happ-link> | import --file <path>   decrypt and cache subscription
          locations                                  list cached locations
          search <query> [route flags]               search YouTube Music
          lyrics <videoId> [route flags]              print synced lyrics
          play <videoId> [route flags] [--silent]     play through the local stream server
          download <videoId> [route flags] [--quality q]  pinned offline download
          cache-stats                                cache usage summary
          cache-dir <path> [--mode move|index|empty] change/migrate cache directory
          cache-clear <auto|tmp>                     clear automatic cache / temporary files
          auth import --file <cookies.txt> | --cookie-file <header.txt>  import YouTube Music cookies
          auth status                               show account status (redacted)
          auth logout                               remove stored cookies
          home [route flags]                        personal YouTube Music home
          library [route flags]                     account liked tracks and playlists
          like <videoId> [--off] [route flags]      like/unlike with local favorites sync
          check <locationId>                         start xray, check egress IP, stop
          serve <locationId>                         run xray in foreground (Ctrl+C to stop)
          stop                                       stop a foreground serve process

        Route flags for search/play/lyrics:
          --location <id>   start xray inside the process and stop it on exit
          --direct          no VPN
          --proxy <url>     use an already running xray, e.g. http://127.0.0.1:12345
        """.trimIndent(),
    )
}
