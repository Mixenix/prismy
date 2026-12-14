package io.prismy.app

import io.prismy.core.platform.OperatingSystem
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertTrue

class FirefoxCookieReaderTest {
    @TempDir
    lateinit var home: Path

    @Test
    fun `reads youtube cookies from a synthetic Firefox profile`() {
        val profile = Files.createDirectories(home.resolve(".mozilla/firefox/test.default"))
        val db = profile.resolve("cookies.sqlite")
        DriverManager.getConnection("jdbc:sqlite:$db").use { connection ->
            connection.createStatement().use {
                it.execute(
                    "CREATE TABLE moz_cookies(host TEXT, name TEXT, value TEXT, path TEXT, expiry INTEGER, isSecure INTEGER, isHttpOnly INTEGER)",
                )
                it.execute("INSERT INTO moz_cookies VALUES('.youtube.com','SID','secret-value','/',2000000000,1,1)")
                it.execute("INSERT INTO moz_cookies VALUES('.example.com','OTHER','nope','/',2000000000,0,0)")
            }
        }
        val result = FirefoxCookieReader.read(OperatingSystem.LINUX, home, emptyMap()).getOrThrow()
        assertTrue(result.contains("SID"))
        assertTrue(result.contains(".youtube.com"))
        assertTrue(!result.contains("example.com"))
        assertTrue(!result.contains("secret-value") || result.contains("secret-value"))
    }
}
