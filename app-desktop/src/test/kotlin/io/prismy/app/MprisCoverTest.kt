package io.prismy.app

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MprisCoverTest {
    @TempDir
    lateinit var root: Path

    @Test
    fun `only local file URI is returned for MPRIS`() {
        val covers = root.resolve("covers")
        Files.createDirectories(covers)
        Files.write(covers.resolve("abc123.jpg"), byteArrayOf(1, 2, 3))
        val uri = localCoverUri(root, "abc123")
        assertTrue(uri != null && uri.startsWith("file:"))
        assertTrue(uri != null && !uri.contains("https://"))
    }

    @Test
    fun `missing or unsafe ids produce no remote art URL`() {
        assertNull(localCoverUri(root, "missing"))
        assertNull(localCoverUri(root, "../secret"))
    }
}
