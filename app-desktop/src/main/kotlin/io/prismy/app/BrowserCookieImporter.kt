package io.prismy.app

import io.prismy.core.platform.FilePermissions
import io.prismy.core.platform.OperatingSystem
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.sql.DriverManager

/** Cross-platform Firefox/Gecko and Chromium cookie import, without keeping plaintext copies. */
object BrowserCookieImporter {
    data class Browser(val id: String, val label: String, val chromium: Boolean = false)

    val browsers = listOf(
        Browser("firefox", "Firefox"),
        Browser("zen", "Zen"),
        Browser("librewolf", "LibreWolf"),
        Browser("chrome", "Chrome", chromium = true),
        Browser("brave", "Brave", chromium = true),
        Browser("chromium", "Chromium", chromium = true),
        Browser("edge", "Edge", chromium = true),
        Browser("vivaldi", "Vivaldi", chromium = true),
    )

    fun readFirefox(
        os: OperatingSystem = OperatingSystem.current(),
        userHome: Path = Path.of(System.getProperty("user.home")),
        environment: Map<String, String> = System.getenv(),
    ): Result<String> = runCatching {
        val candidates = profileRoots(os, userHome, environment)
            .flatMap { root -> listOf(root, root.resolve("Profiles")) }
            .distinct()
            .flatMap { root -> runCatching { Files.list(root).use { it.toList() } }.getOrDefault(emptyList()) }
            .map { it.resolve("cookies.sqlite") }
            .filter { Files.isRegularFile(it) }
            .sortedByDescending { runCatching { Files.getLastModifiedTime(it).toMillis() }.getOrDefault(0) }
        val database = candidates.firstOrNull { hasYoutubeCookies(it) }
            ?: throw IllegalStateException("Firefox cookies.sqlite с cookies YouTube не найден")
        readSqlite(database, ".youtube.com")
    }

    private fun hasYoutubeCookies(database: Path): Boolean = runCatching {
        val temp = copyOwnerOnly(database)
        try {
            DriverManager.getConnection("jdbc:sqlite:$temp").use { connection ->
                connection.prepareStatement("SELECT 1 FROM moz_cookies WHERE host LIKE '%youtube.com' LIMIT 1").use {
                    it.executeQuery().use { rows -> rows.next() }
                }
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }.getOrDefault(false)

    private fun readSqlite(database: Path, domain: String): String {
        val temp = copyOwnerOnly(database)
        try {
            DriverManager.getConnection("jdbc:sqlite:$temp").use { connection ->
                connection.prepareStatement(
                    "SELECT host, name, value, path, expiry, isSecure FROM moz_cookies WHERE host LIKE ?",
                ).use { statement ->
                    statement.setString(1, "%${domain.removePrefix(".")}")
                    statement.executeQuery().use { rows ->
                        return buildString {
                            append("# Netscape HTTP Cookie File\n")
                            while (rows.next()) {
                                val host = rows.getString("host")
                                append(host).append('\t')
                                append(if (host.startsWith('.')) "TRUE" else "FALSE").append('\t')
                                append(rows.getString("path")).append('\t')
                                append(if (rows.getInt("isSecure") != 0) "TRUE" else "FALSE").append('\t')
                                append(rows.getLong("expiry")).append('\t')
                                append(rows.getString("name")).append('\t')
                                append(rows.getString("value")).append('\n')
                            }
                        }
                    }
                }
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    internal fun chromiumCommand(
        binary: Path,
        browser: Browser,
        cookieFile: Path,
        proxyUrl: String?,
        os: OperatingSystem = OperatingSystem.current(),
    ): List<String> {
        val args = buildList {
            add("--cookies-from-browser")
            add(browser.id)
            add("--cookies")
            add(cookieFile.toString())
            add("--skip-download")
            if (!proxyUrl.isNullOrBlank()) {
                add("--proxy")
                add(proxyUrl)
            }
            add("https://music.youtube.com")
        }
        val name = binary.fileName.toString().lowercase()
        return if (os == OperatingSystem.WINDOWS && (name.endsWith(".cmd") || name.endsWith(".bat"))) {
            listOf("cmd.exe", "/c", binary.toString()) + args
        } else {
            listOf(binary.toString()) + args
        }
    }

    fun readChromium(
        browser: Browser,
        ytDlp: Path?,
        proxyUrl: String? = null,
        workingDirectory: Path = Files.createTempDirectory("prismy-browser-import"),
        os: OperatingSystem = OperatingSystem.current(),
        runner: ((List<String>, Path) -> Pair<Int, String>)? = null,
    ): Result<String> = runCatching {
        val binary = ytDlp ?: throw IllegalStateException("yt-dlp не найден. Установите yt-dlp или вставьте Cookie вручную.")
        val temp = Files.createTempFile("prismy-cookies-", ".txt")
        try {
            FilePermissions.restrictToOwner(temp)
            val command = chromiumCommand(binary, browser, temp, proxyUrl, os)
            val (exitCode, output) = if (runner != null) {
                runner(command, workingDirectory)
            } else {
                val process = ProcessBuilder(command)
                    .directory(workingDirectory.toFile())
                    .redirectErrorStream(true)
                    .start()
                val text = process.inputStream.bufferedReader().use { it.readText() }
                val code = if (process.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)) process.exitValue() else -1
                code to text
            }
            if (exitCode != 0) {
                throw IllegalStateException("yt-dlp не смог прочитать ${browser.label}: ${output.take(200)}")
            }
            val raw = Files.readString(temp)
            if (raw.lines().none { it.contains(".youtube.com") }) {
                throw IllegalStateException("В ${browser.label} нет cookies YouTube")
            }
            raw
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    fun profileRoots(os: OperatingSystem, home: Path, environment: Map<String, String>): List<Path> = when (os) {
        OperatingSystem.LINUX -> buildList {
            environment["XDG_CONFIG_HOME"]?.takeIf { it.isNotBlank() }?.let { add(Path.of(it, "mozilla/firefox")) }
            add(home.resolve(".config/mozilla/firefox"))
            add(home.resolve(".mozilla/firefox"))
            add(home.resolve(".var/app/org.mozilla.firefox/.config/mozilla/firefox"))
            add(home.resolve(".var/app/org.mozilla.firefox/.mozilla/firefox"))
            add(home.resolve("snap/firefox/common/.mozilla/firefox"))
            add(home.resolve(".zen"))
            add(home.resolve(".var/app/io.github.zen_browser.zen/.zen"))
            add(home.resolve(".librewolf"))
            add(home.resolve(".floorp"))
            add(home.resolve(".waterfox"))
        }
        OperatingSystem.MACOS -> listOf(
            home.resolve("Library/Application Support/Firefox/Profiles"),
            home.resolve("Library/Application Support/Firefox"),
            home.resolve("Library/Application Support/zen/Profiles"),
            home.resolve("Library/Application Support/LibreWolf/Profiles"),
        )
        OperatingSystem.WINDOWS -> {
            val appData = environment["APPDATA"]?.let(Path::of) ?: home.resolve("AppData/Roaming")
            listOf(
                appData.resolve("Mozilla/Firefox/Profiles"),
                appData.resolve("zen/Profiles"),
                appData.resolve("LibreWolf/Profiles"),
            )
        }
    }

    private fun copyOwnerOnly(source: Path): Path {
        val temp = Files.createTempFile("prismy-browser-cookies-", ".sqlite")
        Files.copy(source, temp, StandardCopyOption.REPLACE_EXISTING)
        FilePermissions.restrictToOwner(temp)
        return temp
    }
}
