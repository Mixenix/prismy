package io.prismy.cli

import io.prismy.core.music.auth.GoogleAccountInfo
import io.prismy.core.music.auth.GoogleAccountInfoFetcher
import io.prismy.core.music.auth.GoogleAccountStatus
import io.prismy.core.music.auth.GoogleCookieParser
import io.prismy.core.music.auth.GoogleCookieSession
import io.prismy.core.music.auth.GoogleSessionInfoFetcher
import io.prismy.core.music.innertube.MusicClientSettings
import io.prismy.core.vpn.net.HttpClientFactory
import io.prismy.core.storage.EncryptedSecretStore
import io.prismy.core.storage.GoogleAccountStore
import io.prismy.core.vpn.SubscriptionService
import java.nio.file.Files
import java.nio.file.Path

internal suspend fun loadAccount(paths: CliPaths): GoogleAccountStore {
    val store = GoogleAccountStore(EncryptedSecretStore(paths.appDataDirectory))
    store.initialize()
    return store
}

internal suspend fun authCommand(arguments: List<String>, service: SubscriptionService): Int {
    val paths = CliPaths.default()
    return when (arguments.firstOrNull()) {
        "import" -> authImport(arguments.drop(1), service, paths)
        "status" -> authStatus(paths)
        "logout" -> authLogout(paths)
        else -> {
            System.err.println("Usage: cli auth <import --file <cookies.txt> | --cookie-file <header.txt> | status | logout>")
            2
        }
    }
}

private suspend fun authImport(
    arguments: List<String>,
    service: SubscriptionService,
    paths: CliPaths,
): Int {
    var file: Path? = null
    val routeArgs = mutableListOf<String>()
    var index = 0
    while (index < arguments.size) {
        when (val argument = arguments[index]) {
            "--file" -> file = Path.of(requireArg(arguments, ++index, "--file"))
            "--cookie-file" -> {
                file = Path.of(requireArg(arguments, ++index, "--cookie-file"))
            }
            "--location", "--proxy" -> {
                routeArgs += argument
                routeArgs += requireArg(arguments, ++index, argument)
            }
            "--direct" -> routeArgs += argument
            else -> {
                System.err.println("Unknown auth import option: $argument")
                return 2
            }
        }
        index++
    }
    val source = file ?: run {
        System.err.println("Usage: cli auth import --file <cookies.txt> | --cookie-file <header.txt>")
        return 2
    }
    val raw = try {
        Files.readString(source)
    } catch (error: Exception) {
        System.err.println("Cannot read cookie file: ${error.message ?: "I/O error"}")
        return 1
    }
    val session = try {
        GoogleCookieParser.parse(raw)
    } catch (error: Exception) {
        System.err.println("Invalid cookies: ${error.message ?: "parse error"}")
        return 1
    }
    val options = try {
        parseM2Options(routeArgs)
    } catch (error: IllegalArgumentException) {
        System.err.println(error.message)
        return 2
    }
    return withRoute(service, options) { provider ->
        val networkClient = HttpClientFactory.create(provider, 10_000, 20_000)
        val info = GoogleSessionInfoFetcher(networkClient).fetch(session.cookieHeader)
        val enriched = session.copy(
            visitorData = info.visitorData,
            dataSyncId = info.dataSyncId,
        )
        val accountInfo = fetchAccountInfo(networkClient, enriched)
        val store = loadAccount(paths)
        store.importCookies(enriched, accountInfo?.name)
        println("Imported YouTube Music cookies")
        println("Status: ${describeStatus(store.status())}")
        println("Note: cookie values are stored only in EncryptedSecretStore and are never printed")
        0
    }
}

private suspend fun fetchAccountInfo(
    client: okhttp3.OkHttpClient,
    session: GoogleCookieSession,
): GoogleAccountInfo? = runCatching {
    GoogleAccountInfoFetcher(client).fetch(session)
}.getOrNull()

private suspend fun authStatus(paths: CliPaths): Int {
    val store = loadAccount(paths)
    println("YouTube Music account: ${describeStatus(store.status())}")
    return 0
}

private suspend fun authLogout(paths: CliPaths): Int {
    val store = loadAccount(paths)
    store.clear()
    println("YouTube Music cookies removed")
    return 0
}

private fun requireArg(arguments: List<String>, index: Int, flag: String): String =
    arguments.getOrNull(index)?.takeIf { it.isNotEmpty() }
        ?: throw IllegalArgumentException("$flag requires a value")

internal fun describeStatus(status: GoogleAccountStatus): String = when (status) {
    GoogleAccountStatus.Anonymous -> "Anonymous"
    is GoogleAccountStatus.Authenticated -> status.accountName?.let { "Authenticated ($it)" } ?: "Authenticated"
    is GoogleAccountStatus.SessionExpired -> status.accountName?.let { "SessionExpired ($it)" } ?: "SessionExpired"
}
