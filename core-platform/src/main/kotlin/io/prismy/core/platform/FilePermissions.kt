package io.prismy.core.platform

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.util.EnumSet

/** Owner-only permissions that work on POSIX, macOS and NTFS. Never throws by design. */
object FilePermissions {
    fun restrictToOwner(path: Path, isDirectory: Boolean = false, os: OperatingSystem = OperatingSystem.current()): Boolean {
        return when (os) {
            OperatingSystem.WINDOWS -> restrictWindows(path)
            else -> restrictPosix(path, isDirectory)
        }
    }

    private fun restrictPosix(path: Path, isDirectory: Boolean): Boolean = try {
        Files.setPosixFilePermissions(
            path,
            PosixFilePermissions.fromString(if (isDirectory) "rwx------" else "rw-------"),
        )
        true
    } catch (_: UnsupportedOperationException) {
        legacyOwnerOnly(path, isDirectory)
    } catch (_: Exception) {
        false
    }

    private fun restrictWindows(path: Path): Boolean = try {
        val view = Files.getFileAttributeView(path, AclFileAttributeView::class.java)
            ?: return legacyOwnerOnly(path, isDirectory = Files.isDirectory(path))
        val user = FileSystems.getDefault().userPrincipalLookupService
            .lookupPrincipalByName(System.getProperty("user.name"))
        val entry = AclEntry.newBuilder()
            .setType(AclEntryType.ALLOW)
            .setPrincipal(user)
            .setPermissions(EnumSet.allOf(AclEntryPermission::class.java))
            .build()
        view.acl = listOf(entry)
        true
    } catch (_: Exception) {
        legacyOwnerOnly(path, isDirectory = Files.isDirectory(path))
    }

    private fun legacyOwnerOnly(path: Path, isDirectory: Boolean): Boolean {
        val file = path.toFile()
        val readable = file.setReadable(true, true)
        val writable = file.setWritable(true, true)
        val executable = if (isDirectory) file.setExecutable(true, true) else true
        return readable && writable && executable
    }
}
