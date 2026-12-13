package io.prismy.core.vpn.runtime

import io.prismy.core.platform.OperatingSystem
import io.prismy.core.vpn.GeoAsset
import java.nio.file.Files
import java.nio.file.Path

/**
 * Finds a real Xray installation without relying on the Gradle working directory.
 *
 * Search order: explicit setting → system property → `XRAY_BINARY` → `PATH` →
 * `./tools/xray/xray` → `../tools/xray/xray` → `$XDG_DATA_HOME/prismy/bin/xray`.
 * Geo assets are looked up next to the binary, in the tools directories and in the
 * per-user installation directory.
 */
object XrayInstallationResolver {
    private val BINARY_NAME: String get() = "xray" + OperatingSystem.current().executableSuffix
    private const val ASSET_ENV = "XRAY_LOCATION_ASSET"
    private const val BINARY_ENV = "XRAY_BINARY"
    private const val BINARY_PROPERTY = "prismy.xrayBinary"

    fun resolve(
        explicitBinary: Path? = null,
        projectDirectory: Path? = null,
        environment: Map<String, String> = System.getenv(),
        systemProperties: Map<String, String> = System.getProperties().stringPropertyNames()
            .associateWith { System.getProperty(it) },
        userHome: Path = Path.of(System.getProperty("user.home")),
    ): FileSystemXrayInstallation? {
        val projectRoot = (projectDirectory ?: Path.of(System.getProperty("user.dir")))
            .toAbsolutePath()
            .normalize()
        val os = OperatingSystem.current()
        val candidates = buildList {
            explicitBinary?.let(::add)
            systemProperties[BINARY_PROPERTY]?.takeIf { it.isNotBlank() }?.let { add(Path.of(it)) }
            environment[BINARY_ENV]?.takeIf { it.isNotBlank() }?.let { add(Path.of(it)) }
            binaryOnPath(environment["PATH"])?.let(::add)
            if (os == OperatingSystem.MACOS) {
                add(Path.of("/opt/homebrew/bin", BINARY_NAME))
                add(Path.of("/usr/local/bin", BINARY_NAME))
            }
            add(projectRoot.resolve("tools").resolve("xray").resolve(BINARY_NAME))
            add(projectRoot.parent?.resolve("tools")?.resolve("xray")?.resolve(BINARY_NAME) ?: return@buildList)
            System.getProperty("compose.application.resources.dir")?.let { resources ->
                val base = Path.of(resources)
                add(base.resolve("bin").resolve(BINARY_NAME))
                base.parent?.resolve("bin")?.resolve(BINARY_NAME)?.let(::add)
            }
            add(xdgDataHome(environment, userHome).resolve("prismy").resolve("bin").resolve(BINARY_NAME))
            if (os == OperatingSystem.WINDOWS) {
                environment["LOCALAPPDATA"]?.let { add(Path.of(it, "Prismy", "bin", BINARY_NAME)) }
            }
        }
        val binary = candidates
            .map { it.toAbsolutePath().normalize() }
            .firstOrNull { Files.isExecutable(it) }
            ?: return null

        val configuredAssets = environment[ASSET_ENV]?.takeIf { it.isNotBlank() }?.let(Path::of)
        val assetDirectories = buildList {
            configuredAssets?.let(::add)
            binary.parent?.let(::add)
            projectRoot.resolve("tools").resolve("xray").let(::add)
            projectRoot.parent?.resolve("tools")?.resolve("xray")?.let(::add)
            add(xdgDataHome(environment, userHome).resolve("prismy").resolve("bin"))
        }.map { it.toAbsolutePath().normalize() }

        val assetDirectory = assetDirectories.firstOrNull { directory ->
            GeoAsset.entries.all { asset -> Files.isRegularFile(directory.resolve(asset.fileName)) }
        } ?: configuredAssets ?: binary.parent

        return FileSystemXrayInstallation(binary, assetDirectory)
    }

    private fun binaryOnPath(pathValue: String?): Path? {
        val path = pathValue?.takeIf { it.isNotBlank() } ?: return null
        return path.split(java.io.File.pathSeparator)
            .asSequence()
            .filter { it.isNotBlank() }
            .map { Path.of(it, BINARY_NAME) }
            .firstOrNull { Files.isExecutable(it) }
    }

    private fun xdgDataHome(environment: Map<String, String>, userHome: Path): Path =
        environment["XDG_DATA_HOME"]?.takeIf { it.isNotBlank() }?.let(Path::of)
            ?: userHome.resolve(".local").resolve("share")
}
