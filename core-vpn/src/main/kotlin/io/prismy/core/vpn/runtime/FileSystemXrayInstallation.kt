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
