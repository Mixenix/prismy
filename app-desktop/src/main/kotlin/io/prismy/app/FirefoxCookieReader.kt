package io.prismy.app

import io.prismy.core.platform.FilePermissions
import io.prismy.core.platform.OperatingSystem
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.sql.DriverManager

/** Imports YouTube cookies from a local Firefox profile without keeping a plaintext copy. */
object FirefoxCookieReader {
    fun read(
        os: OperatingSystem = OperatingSystem.current(),
        userHome: Path = Path.of(System.getProperty("user.home")),
        environment: Map<String, String> = System.getenv(),
    ): Result<String> = runCatching {
        val profiles = profileRoots(os, userHome, environment)
            .flatMap { root -> listOfNotNull(root, root.resolve("Profiles")) }
            .distinct()
        val database = profiles.asSequence()
            .flatMap { root -> runCatching { Files.list(root).use { it.toList() } }.getOrDefault(emptyList()).asSequence() }
            .map { it.resolve("cookies.sqlite") }
            .firstOrNull { Files.isRegularFile(it) }
            ?: throw IllegalStateException("Firefox cookies.sqlite не найден")
        val temp = Files.createTempFile("prismy-firefox-cookies-", ".sqlite")
        try {
            Files.copy(database, temp, StandardCopyOption.REPLACE_EXISTING)
            FilePermissions.restrictToOwner(temp)
            DriverManager.getConnection("jdbc:sqlite:$temp").use { connection ->
                connection.prepareStatement(
                    "SELECT host, name, value, path, expiry, isSecure, isHttpOnly FROM moz_cookies WHERE host LIKE '%youtube.com'",
                ).use { statement ->
                    statement.executeQuery().use { rows ->
                        buildString {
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

    private fun profileRoots(os: OperatingSystem, home: Path, environment: Map<String, String>): List<Path> = when (os) {
        OperatingSystem.LINUX -> listOf(home.resolve(".mozilla/firefox"))
        OperatingSystem.MACOS -> listOf(home.resolve("Library/Application Support/Firefox/Profiles"), home.resolve("Library/Application Support/Firefox"))
        OperatingSystem.WINDOWS -> listOf(
            environment["APPDATA"]?.let { Path.of(it, "Mozilla", "Firefox", "Profiles") } ?: home.resolve("AppData/Roaming/Mozilla/Firefox/Profiles"),
        )
    }
}
