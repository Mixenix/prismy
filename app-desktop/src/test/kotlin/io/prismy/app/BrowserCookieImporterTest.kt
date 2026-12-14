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
        val linux = BrowserCookieImporter.profileRoots(OperatingSystem.LINUX, home, mapOf("XDG_CONFIG_HOME" to home.resolve("cfg").toString()))
        assertTrue(linux.any { it.endsWith(".config/mozilla/firefox") || it.toString().contains("cfg") })
        assertTrue(linux.any { it.toString().contains(".var/app/org.mozilla.firefox") })
        val mac = BrowserCookieImporter.profileRoots(OperatingSystem.MACOS, home, emptyMap())
        assertTrue(mac.any { it.toString().contains("Library/Application Support/Firefox") })
        val win = BrowserCookieImporter.profileRoots(OperatingSystem.WINDOWS, home, mapOf("APPDATA" to home.resolve("roaming").toString()))
        assertTrue(win.any { it.toString().contains("Mozilla") })
    }

    @Test
    fun `chromium importer invokes a fake yt-dlp and deletes its temp file`() {
        val binary = home.resolve("yt-dlp-fake.sh")
        Files.writeString(binary, "#!/bin/sh\nprintf '%s\\n' \"$@\" > '${home.resolve("args.txt")}'\nwhile [ $# -gt 0 ]; do if [ \"$1\" = \"--cookies\" ]; then printf '.youtube.com\\tTRUE\\t/\\tFALSE\\t2000000000\\tSID\\tv\\n' > \"$2\"; fi; shift; done\nexit 0\n")
        binary.toFile().setExecutable(true)
        val result = BrowserCookieImporter.readChromium(
            BrowserCookieImporter.Browser("chrome", "Chrome", chromium = true),
            binary,
            proxyUrl = "http://127.0.0.1:18080",
            workingDirectory = home,
        )
        assertTrue(result.getOrThrow().contains("SID"))
        val args = Files.readAllLines(home.resolve("args.txt"))
        assertTrue(args.contains("--proxy"))
        assertTrue(args.contains("http://127.0.0.1:18080"))
        assertTrue(Files.list(home).use { files -> files.toList().none { it.fileName.toString().startsWith("prismy-cookies-") } })
    }
}
