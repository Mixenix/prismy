package io.prismy.core.storage

import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

internal val POSIX_PERMISSIONS_SUPPORTED: Boolean =
    FileSystems.getDefault().supportedFileAttributeViews().contains("posix")

/** Runs a best-effort filesystem action, ignoring failures such as a vanished or locked file. */
internal inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
    }
}

internal fun restrictFileToOwner(path: Path) {
    if (!POSIX_PERMISSIONS_SUPPORTED) return
    try {
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
    } catch (_: IOException) {
    } catch (_: UnsupportedOperationException) {
    }
}

internal fun restrictDirectoryToOwner(path: Path) {
    if (!POSIX_PERMISSIONS_SUPPORTED) return
    try {
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"))
    } catch (_: IOException) {
    } catch (_: UnsupportedOperationException) {
    }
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
