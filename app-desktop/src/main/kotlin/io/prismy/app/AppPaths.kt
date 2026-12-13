package io.prismy.app

import io.prismy.core.platform.OperatingSystem
import java.nio.file.Path

data class AppPaths(
    val dataDir: Path,
    val cacheDir: Path,
    val configDir: Path,
    val runtimeDir: Path,
) {
    val databaseFile: Path get() = dataDir.resolve("prismy.sqlite")
    val cacheRootStateFile: Path get() = dataDir.resolve("cache-root")
    val coversDir: Path get() = cacheDir.resolve("covers")
    val lyricsDir: Path get() = cacheDir.resolve("lyrics")

    companion object {
        fun default(
            environment: Map<String, String> = System.getenv(),
            os: OperatingSystem = OperatingSystem.current(),
            userHome: Path = Path.of(System.getProperty("user.home")),
            tempDirectory: Path = Path.of(System.getProperty("java.io.tmpdir")),
        ): AppPaths {
            fun env(name: String): String? =
                environment[name]?.takeIf { it.isNotBlank() }
                    ?: environment[name.lowercase()]?.takeIf { it.isNotBlank() }
            fun path(name: String, fallback: Path): Path =
                env(name)?.let(Path::of) ?: fallback
            return when (os) {
                OperatingSystem.LINUX -> {
                    val data = path("XDG_DATA_HOME", userHome.resolve(".local/share"))
                    val cache = path("XDG_CACHE_HOME", userHome.resolve(".cache"))
                    val config = path("XDG_CONFIG_HOME", userHome.resolve(".config"))
                    val runtime = path("XDG_RUNTIME_DIR", tempDirectory)
                    AppPaths(
                        dataDir = data.resolve("prismy"),
                        cacheDir = cache.resolve("prismy"),
                        configDir = config.resolve("prismy"),
                        runtimeDir = runtime.resolve("prismy"),
                    )
                }
                OperatingSystem.MACOS -> {
                    val support = userHome.resolve("Library/Application Support/Prismy")
                    // Short /tmp path: mpv.sock + path must stay below UNIX socket's 104-byte limit.
                    val user = System.getProperty("user.name").orEmpty().ifBlank { "user" }
                    val runtime = Path.of("/tmp", "prismy-" + user.filter { it.isLetterOrDigit() || it == '_' })
                    AppPaths(
                        dataDir = support,
                        cacheDir = userHome.resolve("Library/Caches/Prismy"),
                        configDir = support,
                        runtimeDir = runtime,
                    )
                }
                OperatingSystem.WINDOWS -> {
                    val appData = path("APPDATA", userHome.resolve("AppData/Roaming"))
                    val localAppData = path("LOCALAPPDATA", userHome.resolve("AppData/Local"))
                    AppPaths(
                        dataDir = localAppData.resolve("Prismy"),
                        cacheDir = localAppData.resolve("Prismy/Cache"),
                        configDir = appData.resolve("Prismy"),
                        runtimeDir = path("TEMP", tempDirectory).resolve("Prismy"),
                    )
                }
            }
        }

        fun test(root: Path): AppPaths = AppPaths(
            dataDir = root.resolve("data"),
            cacheDir = root.resolve("cache"),
            configDir = root.resolve("config"),
            runtimeDir = root.resolve("run"),
        )
    }
}
