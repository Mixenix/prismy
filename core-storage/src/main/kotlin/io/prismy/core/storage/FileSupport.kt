package io.prismy.core.storage

import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import io.prismy.core.platform.FilePermissions



/** Runs a best-effort filesystem action, ignoring failures such as a vanished or locked file. */
internal inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
    }
}

internal fun restrictFileToOwner(path: Path) {
    FilePermissions.restrictToOwner(path, isDirectory = false)
}

internal fun restrictDirectoryToOwner(path: Path) {
    FilePermissions.restrictToOwner(path, isDirectory = true)
}

/**
 * Writes [bytes] through a sibling temporary file and publishes it with an atomic rename, so a
 * crashed write never leaves a partially written file behind.
 */
internal fun writeAtomically(target: Path, bytes: ByteArray) {
    val absoluteTarget = target.toAbsolutePath().normalize()
    val directory = absoluteTarget.parent ?: throw IOException("cannot write to a filesystem root")
    Files.createDirectories(directory)
    val temporary = Files.createTempFile(directory, ".${absoluteTarget.fileName}.", ".tmp")
    try {
        Files.write(temporary, bytes)
        restrictFileToOwner(temporary)
        try {
            Files.move(
                temporary,
                absoluteTarget,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary, absoluteTarget, StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        quietly { Files.deleteIfExists(temporary) }
    }
}
