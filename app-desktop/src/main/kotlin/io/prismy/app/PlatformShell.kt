package io.prismy.app

import io.prismy.core.platform.OperatingSystem
import java.nio.file.Path

/** Small OS-specific process adapter used by UI actions. */
object PlatformShell {
    fun openUrl(url: String, os: OperatingSystem = OperatingSystem.current()): Boolean = try {
        val command = when (os) {
            OperatingSystem.LINUX -> listOf("xdg-open", url)
            OperatingSystem.MACOS -> listOf("open", url)
            OperatingSystem.WINDOWS -> listOf("rundll32", "url.dll,FileProtocolHandler", url)
        }
        ProcessBuilder(command).start()
        true
    } catch (_: Exception) {
        false
    }

    fun openInFileManager(path: Path, os: OperatingSystem = OperatingSystem.current()): Boolean = try {
        val command = when (os) {
            OperatingSystem.LINUX -> listOf("xdg-open", path.toString())
            OperatingSystem.MACOS -> listOf("open", path.toString())
            OperatingSystem.WINDOWS -> listOf("explorer", path.toString())
        }
        ProcessBuilder(command).start()
        true
    } catch (_: Exception) {
        try {
            java.awt.Desktop.getDesktop().open(path.toFile())
            true
        } catch (_: Exception) {
            false
        }
    }
}
