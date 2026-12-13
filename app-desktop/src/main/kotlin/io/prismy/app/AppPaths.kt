package io.prismy.app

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
        fun default(environment: Map<String, String> = System.getenv()): AppPaths {
            val home = Path.of(System.getProperty("user.home"))
            fun base(name: String, fallback: Path): Path =
                environment[name]?.takeIf { it.isNotBlank() }?.let(Path::of) ?: fallback
            val data = base("XDG_DATA_HOME", home.resolve(".local/share"))
            val cache = base("XDG_CACHE_HOME", home.resolve(".cache"))
            val config = base("XDG_CONFIG_HOME", home.resolve(".config"))
            val runtime = base("XDG_RUNTIME_DIR", Path.of(System.getProperty("java.io.tmpdir")))
            return AppPaths(
                dataDir = data.resolve("prismy"),
                cacheDir = cache.resolve("prismy"),
                configDir = config.resolve("prismy"),
                runtimeDir = runtime.resolve("prismy"),
            )
        }

        fun test(root: Path): AppPaths = AppPaths(
            dataDir = root.resolve("data"),
            cacheDir = root.resolve("cache"),
            configDir = root.resolve("config"),
            runtimeDir = root.resolve("run"),
        )
    }
}
