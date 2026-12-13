package io.prismy.core.vpn.runtime

import io.prismy.core.platform.OperatingSystem
import io.prismy.core.vpn.GeoAsset
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class XrayInstallationResolverTest {
    @TempDir
    lateinit var root: Path

    private fun executable(path: Path): Path {
        val target = if (OperatingSystem.current() == OperatingSystem.WINDOWS && !path.fileName.toString().endsWith(".exe")) {
            path.resolveSibling(path.fileName.toString() + ".exe")
        } else {
            path
        }
        Files.createDirectories(target.parent)
        Files.writeString(target, "#!/bin/sh\nexit 0\n")
        if (OperatingSystem.current() != OperatingSystem.WINDOWS) {
            Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rwxr-xr-x"))
        }
        return target
    }

    private fun assets(directory: Path) {
        Files.createDirectories(directory)
        Files.writeString(directory.resolve("geoip.dat"), "geoip")
        Files.writeString(directory.resolve("geosite.dat"), "geosite")
    }

    @Test
    fun `finds xray in the parent tools directory when Gradle runs from app-desktop`() {
        val appDir = root.resolve("repo/app-desktop")
        val tools = root.resolve("repo/tools/xray")
        Files.createDirectories(appDir)
        val binary = executable(tools.resolve("xray"))
        assets(tools)

        val installation = assertNotNull(
            XrayInstallationResolver.resolve(
                projectDirectory = appDir,
                environment = emptyMap(),
                systemProperties = emptyMap(),
                userHome = root.resolve("home"),
            ),
        )

        assertEquals(binary.toAbsolutePath().normalize(), installation.binary)
        assertTrue(installation.missingAssets(setOf(GeoAsset.GEOIP, GeoAsset.GEOSITE)).isEmpty())
    }

    @Test
    fun `explicit setting wins and XRAY_BINARY is accepted`() {
        val explicit = executable(root.resolve("custom/xray"))
        val fromEnv = executable(root.resolve("env/xray"))
        val project = root.resolve("repo")
        Files.createDirectories(project)
        assets(root.resolve("custom"))
        assets(root.resolve("env"))

        val explicitInstallation = assertNotNull(
            XrayInstallationResolver.resolve(
                explicitBinary = explicit,
                projectDirectory = project,
                environment = mapOf("XRAY_BINARY" to fromEnv.toString()),
                systemProperties = emptyMap(),
                userHome = root.resolve("home"),
            ),
        )
        assertEquals(explicit.toAbsolutePath().normalize(), explicitInstallation.binary)

        val envInstallation = assertNotNull(
            XrayInstallationResolver.resolve(
                projectDirectory = project,
                environment = mapOf("XRAY_BINARY" to fromEnv.toString()),
                systemProperties = emptyMap(),
                userHome = root.resolve("home"),
            ),
        )
        assertEquals(fromEnv.toAbsolutePath().normalize(), envInstallation.binary)
    }

    @Test
    fun `finds a per-user XDG installation when no tools directory exists`() {
        val binary = executable(root.resolve("xdg/prismy/bin/xray"))
        assets(root.resolve("xdg/prismy/bin"))
        val project = root.resolve("empty-project")
        Files.createDirectories(project)

        val installation = assertNotNull(
            XrayInstallationResolver.resolve(
                projectDirectory = project,
                environment = mapOf("XDG_DATA_HOME" to root.resolve("xdg").toString()),
                systemProperties = emptyMap(),
                userHome = root.resolve("home"),
            ),
        )

        assertEquals(binary.toAbsolutePath().normalize(), installation.binary)
        assertTrue(installation.missingAssets(GeoAsset.entries.toSet()).isEmpty())
    }
}
