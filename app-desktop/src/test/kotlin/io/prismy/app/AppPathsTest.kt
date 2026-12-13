package io.prismy.app

import io.prismy.core.platform.OperatingSystem
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AppPathsTest {
    @TempDir
    lateinit var root: Path

    @Test
    fun `macOS uses Application Support and a short runtime path`() {
        val paths = AppPaths.default(
            environment = emptyMap(),
            os = OperatingSystem.MACOS,
            userHome = root.resolve("home"),
            tempDirectory = root.resolve("tmp"),
        )
        assertEquals(root.resolve("home/Library/Application Support/Prismy"), paths.dataDir)
        assertEquals(root.resolve("home/Library/Caches/Prismy"), paths.cacheDir)
        assertTrue(paths.runtimeDir.toString().length < 104)
        assertTrue(paths.runtimeDir.startsWith("/tmp"))
    }

    @Test
    fun `Windows uses AppData Local and Temp`() {
        val paths = AppPaths.default(
            environment = mapOf(
                "APPDATA" to root.resolve("roaming").toString(),
                "LOCALAPPDATA" to root.resolve("local").toString(),
                "TEMP" to root.resolve("temp").toString(),
            ),
            os = OperatingSystem.WINDOWS,
            userHome = root.resolve("home"),
            tempDirectory = root.resolve("fallback-temp"),
        )
        assertEquals(root.resolve("roaming/Prismy"), paths.configDir)
        assertEquals(root.resolve("local/Prismy"), paths.dataDir)
        assertEquals(root.resolve("local/Prismy/Cache"), paths.cacheDir)
        assertEquals(root.resolve("temp/Prismy"), paths.runtimeDir)
    }
}
