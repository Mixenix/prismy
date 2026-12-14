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
    fun aclPrincipals(path: Path): List<String> = try {
        val view = Files.getFileAttributeView(path, AclFileAttributeView::class.java)
        view?.acl?.map { "${it.type()}:${it.principal().name}" }.orEmpty()
    } catch (_: Exception) {
        emptyList()
    }

    fun isOwnerOnly(path: Path, os: OperatingSystem = OperatingSystem.current()): Boolean {
        return when (os) {
            OperatingSystem.WINDOWS -> try {
                val view = Files.getFileAttributeView(path, AclFileAttributeView::class.java) ?: return false
                val current = System.getProperty("user.name")
                val domain = System.getenv("USERDOMAIN")
                val accepted = buildSet {
                    view.owner?.name?.let(::add)
                    current?.takeIf { it.isNotBlank() }?.let(::add)
                    if (!domain.isNullOrBlank()) current?.let { add("$it@$domain") }
                }
                view.acl.isNotEmpty() && view.acl.all { it.principal().name in accepted }
            } catch (_: Exception) {
                false
            }
            else -> try {
                val permissions = Files.getPosixFilePermissions(path)
                permissions.none {
                    it.name.startsWith("GROUP_") || it.name.startsWith("OTHERS_")
                }
            } catch (_: Exception) {
                false
            }
        }
    }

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
        val lookup = FileSystems.getDefault().userPrincipalLookupService
        val current = runCatching { lookup.lookupPrincipalByName(System.getProperty("user.name")) }.getOrNull()
        // On GitHub Windows runners aclView.owner is often BUILTIN\Administrators while
        // user.name is runneradmin; grant both so the resulting ACL is genuinely owner-only.
        val principals = listOfNotNull(view.owner, current).distinctBy { it.name }
        view.acl = principals.map { principal ->
            AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(principal)
                .setPermissions(EnumSet.allOf(AclEntryPermission::class.java))
                .build()
        }
        if (isOwnerOnly(path, OperatingSystem.WINDOWS)) return true
        // Windows may keep inherited ACEs after setAcl; explicitly disable inheritance and
        // grant full control to the runner's user (icacls is available on all Windows runners).
        try {
            ProcessBuilder(
                "icacls", path.toString(), "/inheritance:r",
                "/grant:r", "${System.getProperty("user.name")}:(F)",
            ).redirectErrorStream(true).start().waitFor()
        } catch (_: Exception) {
        }
        isOwnerOnly(path, OperatingSystem.WINDOWS)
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
