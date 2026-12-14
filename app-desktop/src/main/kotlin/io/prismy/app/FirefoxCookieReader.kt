package io.prismy.app

import io.prismy.core.platform.OperatingSystem
import java.nio.file.Path

/** Backwards-compatible alias for the cross-browser importer. */
object FirefoxCookieReader {
    fun read(
        os: OperatingSystem = OperatingSystem.current(),
        userHome: Path = Path.of(System.getProperty("user.home")),
        environment: Map<String, String> = System.getenv(),
    ): Result<String> = BrowserCookieImporter.readFirefox(os, userHome, environment)
}
