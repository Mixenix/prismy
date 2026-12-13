package io.prismy.app.clipboard

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopClipboardTest {
    private class FakeAwt(var value: String? = null) : AwtClipboard {
        var written: String? = null
        override fun readText(): String? = value
        override fun writeText(text: String): Boolean {
            written = text
            return true
        }
    }

    @Test
    fun `uses AWT text and trims line breaks`() = runTest {
        val clipboard = DesktopClipboard(FakeAwt("  https://example.test/link\n"))
        val result = clipboard.readText()
        val text = (result as? ClipboardReadResult.Text)?.value
        assertEquals("https://example.test/link", text)
    }

    @Test
    fun `falls back to wl-paste then Klipper`() = runTest {
        val calls = mutableListOf<List<String>>()
        val clipboard = DesktopClipboard(
            awt = FakeAwt(null),
            commandExists = { it == "wl-paste" || it == "qdbus6" },
            command = { args ->
                calls += args
                if (args.first() == "wl-paste") null else "klipper text\n"
            },
        )

        val result = clipboard.readText()

        val text = (result as? ClipboardReadResult.Text)?.value
        assertEquals("klipper text", text)
        assertEquals("wl-paste", calls[0].first())
        assertEquals("qdbus6", calls[1].first())
    }

    @Test
    fun `reports failure without clipboard content`() = runTest {
        val clipboard = DesktopClipboard(
            awt = FakeAwt(null),
            command = { null },
            commandExists = { false },
        )
        val result = clipboard.readText()
        val reason = (result as? ClipboardReadResult.Failure)?.reason ?: ""
        assertTrue(reason.contains("буфер"))
        assertFalse(reason.contains("secret"))
        assertFalse(clipboard.toString().contains("secret"))
    }

    @Test
    fun `writes through AWT`() {
        val awt = FakeAwt()
        val clipboard = DesktopClipboard(awt)
        assertTrue(clipboard.writeText("text"))
        assertEquals("text", awt.written)
    }
}
