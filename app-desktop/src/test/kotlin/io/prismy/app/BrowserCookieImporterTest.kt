package io.prismy.app

import io.prismy.core.platform.OperatingSystem
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BrowserCookieImporterTest {
    @TempDir
    lateinit var home: Path

    @Test
    fun `finds XDG Firefox profile and reads only youtube cookies`() {
        val profile = Files.createDirectories(home.resolve(".config/mozilla/firefox/abc.default"))
        DriverManager.getConnection("jdbc:sqlite:${profile.resolve("cookies.sqlite")}").use { c ->
            c.createStatement().use {
                it.execute("CREATE TABLE moz_cookies(host TEXT, name TEXT, value TEXT, path TEXT, expiry INTEGER, isSecure INTEGER)")
                it.execute("INSERT INTO moz_cookies VALUES('.youtube.com','SID','v','/',2000000000,1)")
            }
        }
        val result = BrowserCookieImporter.readFirefox(OperatingSystem.LINUX, home, emptyMap()).getOrThrow()
        assertTrue(result.contains("SID"))
        assertFalse(result.contains("example.com"))
    }

    @Test
    fun `macOS windows and flatpak profile roots are covered`() {
        fun String.slash() = replace('\\', '/')
        val linux = BrowserCookieImporter.profileRoots(OperatingSystem.LINUX, home, mapOf("XDG_CONFIG_HOME" to home.resolve("cfg").toString()))
        assertTrue(linux.any { it.toString().slash().endsWith(".config/mozilla/firefox") || it.toString().slash().contains("cfg") })
        assertTrue(linux.any { it.toString().slash().contains(".var/app/org.mozilla.firefox") })
        val mac = BrowserCookieImporter.profileRoots(OperatingSystem.MACOS, home, emptyMap())
        assertTrue(mac.any { it.toString().slash().contains("Library/Application Support/Firefox") })
        val win = BrowserCookieImporter.profileRoots(OperatingSystem.WINDOWS, home, mapOf("APPDATA" to home.resolve("roaming").toString()))
        assertTrue(win.any { it.toString().slash().contains("Mozilla") })
    }

    @Test
    fun `chromium importer passes proxy and deletes its temp file`() {
        val binary = home.resolve("yt-dlp-fake")
        val argsSeen = mutableListOf<String>()
        val result = BrowserCookieImporter.readChromium(
            BrowserCookieImporter.Browser("chrome", "Chrome", chromium = true),
            binary,
            proxyUrl = "http://127.0.0.1:18080",
            workingDirectory = home,
            runner = { command, _ ->
                argsSeen += command
                val cookieFile = Path.of(command[command.indexOf("--cookies") + 1])
                Files.writeString(cookieFile, ".youtube.com\tTRUE\t/\tFALSE\t2000000000\tSID\tv\n")
                0 to ""
            },
        )
        assertTrue(result.getOrThrow().contains("SID"))
        assertTrue(argsSeen.contains("--proxy"))
        assertTrue(argsSeen.contains("http://127.0.0.1:18080"))
        assertTrue(Files.list(home).use { files -> files.toList().none { it.fileName.toString().startsWith("prismy-cookies-") } })
    }

    @Test
    fun `windows batch yt-dlp is invoked through cmd exe`() {
        val command = BrowserCookieImporter.chromiumCommand(
            home.resolve("yt-dlp.cmd"),
            BrowserCookieImporter.Browser("chrome", "Chrome", chromium = true),
            home.resolve("cookies.txt"),
            proxyUrl = "http://127.0.0.1:18080",
            os = OperatingSystem.WINDOWS,
        )
        assertEquals("cmd.exe", command.first())
        assertEquals("/c", command[1])
        assertTrue(command.contains("--proxy"))
    }
}
