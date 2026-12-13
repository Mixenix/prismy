package io.prismy.app

import java.nio.file.Files
import java.nio.file.Path

private val SAFE_ID = Regex("[A-Za-z0-9_-]+")
private val EXTENSIONS = listOf("jpg", "jpeg", "png", "webp")

/**
 * MPRIS must receive a local `file://` URI only. KDE Plasma resolves artUrl outside our VPN
 * process, so a remote googlevideo/lh3 URL makes the widget hang and spin forever.
 */
fun localCoverUri(cacheRoot: Path, videoId: String): String? {
    if (!SAFE_ID.matches(videoId) || videoId == "." || videoId == "..") return null
    val root = cacheRoot.toAbsolutePath().normalize()
    val covers = root.resolve("covers").normalize()
    if (!covers.startsWith(root)) return null
    return EXTENSIONS
        .asSequence()
        .map { covers.resolve("$videoId.$it") }
        .firstOrNull { Files.isRegularFile(it) }
        ?.toUri()
        ?.toString()
}
