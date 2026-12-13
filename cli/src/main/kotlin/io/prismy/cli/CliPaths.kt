package io.prismy.cli

import java.nio.file.Path

data class CliPaths(
    val dataDirectory: Path,
    val runtimeDirectory: Path,
) {
    val servePidFile: Path get() = runtimeDirectory.resolve("serve.pid")

    companion object {
        fun default(environment: Map<String, String> = System.getenv()): CliPaths {
            val home = Path.of(System.getProperty("user.home"))
            val dataHome = environment["XDG_DATA_HOME"]?.takeIf { it.isNotBlank() }?.let(Path::of)
                ?: home.resolve(".local").resolve("share")
            val runtimeHome = environment["XDG_RUNTIME_DIR"]?.takeIf { it.isNotBlank() }?.let(Path::of)
                ?: Path.of(System.getProperty("java.io.tmpdir"))
            return CliPaths(
                dataDirectory = dataHome.resolve("prismy").resolve("cli"),
                runtimeDirectory = runtimeHome.resolve("prismy"),
            )
        }
    }
}
