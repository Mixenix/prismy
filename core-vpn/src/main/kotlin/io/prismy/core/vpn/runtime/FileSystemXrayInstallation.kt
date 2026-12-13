package io.prismy.core.vpn.runtime

import io.prismy.core.vpn.GeoAsset
import io.prismy.core.vpn.XrayInstallation
import java.nio.file.Files
import java.nio.file.Path

class FileSystemXrayInstallation(
    override val binary: Path,
    override val assetDirectory: Path? = binary.parent,
) : XrayInstallation {

    override fun missingAssets(required: Set<GeoAsset>): Set<GeoAsset> {
        if (required.isEmpty()) return emptySet()
        val directory = assetDirectory ?: binary.parent ?: return required
        return required.filterNot { asset -> Files.isRegularFile(directory.resolve(asset.fileName)) }.toSet()
    }
}

object XrayInstallationResolver {
    private const val BINARY_NAME = "xray"
    private const val ASSET_ENV = "XRAY_LOCATION_ASSET"
    private const val BINARY_ENV = "XRAY_BINARY"

    fun resolve(
        explicitBinary: Path? = null,
        projectDirectory: Path? = null,
        environment: Map<String, String> = System.getenv(),
    ): FileSystemXrayInstallation? {
        val candidates = buildList {
            explicitBinary?.let(::add)
            environment[BINARY_ENV]?.takeIf { it.isNotBlank() }?.let { add(Path.of(it)) }
            binaryOnPath(environment["PATH"]).let { if (it != null) add(it) }
            val projectRoot = projectDirectory ?: Path.of(System.getProperty("user.dir"))
            add(projectRoot.resolve("tools").resolve("xray").resolve(BINARY_NAME))
        }
        val binary = candidates.firstOrNull { Files.isExecutable(it) } ?: return null
        val configuredAssets = environment[ASSET_ENV]?.takeIf { it.isNotBlank() }?.let(Path::of)
        return FileSystemXrayInstallation(
            binary = binary.toAbsolutePath().normalize(),
            assetDirectory = configuredAssets ?: binary.toAbsolutePath().parent,
        )
    }

    private fun binaryOnPath(pathValue: String?): Path? {
        val path = pathValue?.takeIf { it.isNotBlank() } ?: return null
        return path.split(java.io.File.pathSeparator)
            .asSequence()
            .filter { it.isNotBlank() }
            .map { Path.of(it, BINARY_NAME) }
            .firstOrNull { Files.isExecutable(it) }
    }
}
