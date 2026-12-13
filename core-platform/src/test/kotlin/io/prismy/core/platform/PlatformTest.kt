package io.prismy.core.platform

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlatformTest {
    @TempDir
    lateinit var root: Path

    @Test
    fun `operating system detection is deterministic`() {
        assertEquals(OperatingSystem.WINDOWS, OperatingSystem.detect("Windows 11"))
        assertEquals(OperatingSystem.MACOS, OperatingSystem.detect("Mac OS X"))
        assertEquals(OperatingSystem.LINUX, OperatingSystem.detect("Linux"))
        assertEquals(".exe", OperatingSystem.WINDOWS.executableSuffix)
        assertEquals("", OperatingSystem.MACOS.executableSuffix)
        assertTrue(OperatingSystem.LINUX.isUnix)
        assertFalse(OperatingSystem.WINDOWS.isUnix)
    }

    @Test
    fun `owner-only file permissions are applied without throwing`() {
        val file = Files.writeString(root.resolve("secret"), "secret")
        assertTrue(FilePermissions.restrictToOwner(file))
        val directory = Files.createDirectory(root.resolve("private"))
        assertTrue(FilePermissions.restrictToOwner(directory, isDirectory = true))
    }
}
