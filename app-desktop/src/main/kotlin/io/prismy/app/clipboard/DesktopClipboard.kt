package io.prismy.app.clipboard

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed interface ClipboardReadResult {
    data class Text(val value: String) : ClipboardReadResult
    data class Failure(val reason: String) : ClipboardReadResult
}

/** AWT clipboard seam; tests replace it without touching the real desktop clipboard. */
interface AwtClipboard {
    fun readText(): String?
    fun writeText(text: String): Boolean
}

private class SystemAwtClipboard : AwtClipboard {
    override fun readText(): String? {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        val contents = clipboard.getContents(null) ?: return null
        if (contents.isDataFlavorSupported(DataFlavor.stringFlavor)) {
            (contents.getTransferData(DataFlavor.stringFlavor) as? String)
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }
        val flavor = DataFlavor.selectBestTextFlavor(contents.transferDataFlavors) ?: return null
        return flavor.getReaderForText(contents)?.use { reader -> reader.readText() }
            ?.takeIf { it.isNotBlank() }
    }

    override fun writeText(text: String): Boolean =
        runCatching {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
            true
        }.getOrDefault(false)
}

/**
 * Reads the desktop clipboard on Linux/KDE Wayland with a deterministic fallback cascade:
 * AWT (string or best text flavor) → `wl-paste --no-newline` → KDE Klipper (`qdbus6`/`qdbus`).
 * Never logs clipboard content; failures return a user-safe reason.
 */
class DesktopClipboard(
    private val awt: AwtClipboard = SystemAwtClipboard(),
    private val command: (List<String>) -> String? = ::runCommand,
    private val commandExists: (String) -> Boolean = ::existsOnPath,
) {
    suspend fun readText(): ClipboardReadResult = withContext(Dispatchers.IO) {
        val failures = mutableListOf<String>()
        val awtValue = runCatching { awt.readText() }.getOrNull()
        awtValue?.trim()?.takeIf { it.isNotEmpty() }?.let { return@withContext ClipboardReadResult.Text(it) }
        if (awtValue != null) failures += "AWT: пусто"

        if (commandExists("wl-paste")) {
            val value = runCatching { command(listOf("wl-paste", "--no-newline")) }.getOrNull()
            value?.trim()?.takeIf { it.isNotEmpty() }?.let { return@withContext ClipboardReadResult.Text(it) }
            failures += "wl-paste: нет текста"
        } else {
            failures += "wl-paste: не найден"
        }

        val klipperCommand = when {
            commandExists("qdbus6") -> "qdbus6"
            commandExists("qdbus") -> "qdbus"
            else -> null
        }
        if (klipperCommand != null) {
            val value = runCatching {
                command(listOf(klipperCommand, "org.kde.klipper", "/klipper", "getClipboardContents"))
            }.getOrNull()
            value?.trim()?.takeIf { it.isNotEmpty() }?.let { return@withContext ClipboardReadResult.Text(it) }
            failures += "Klipper: нет текста"
        } else {
            failures += "Klipper: qdbus не найден"
        }

        ClipboardReadResult.Failure(
            "буфер обмена: " + (failures.joinToString("; ").takeIf { it.isNotBlank() } ?: "недоступен"),
        )
    }

    fun writeText(text: String): Boolean {
        if (text.isEmpty()) return false
        if (runCatching { awt.writeText(text) }.getOrDefault(false)) return true
        if (!commandExists("wl-copy")) return false
        return runCatching {
            val process = ProcessBuilder("wl-copy").redirectErrorStream(true).start()
            process.outputStream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            process.waitFor(2, TimeUnit.SECONDS) && process.exitValue() == 0
        }.getOrDefault(false)
    }

    override fun toString(): String = "DesktopClipboard(content=<redacted>)"

    private companion object {
        fun existsOnPath(command: String): Boolean =
            System.getenv("PATH").orEmpty().split(java.io.File.pathSeparator)
                .filter { it.isNotBlank() }
                .any { directory -> java.nio.file.Files.isExecutable(java.nio.file.Path.of(directory, command)) }

        fun runCommand(command: List<String>): String? {
            return try {
                val process = ProcessBuilder(command).redirectErrorStream(true).start()
                val finished = process.waitFor(2, TimeUnit.SECONDS)
                if (!finished) {
                    process.destroyForcibly()
                    return null
                }
                if (process.exitValue() != 0) return null
                val text = process.inputStream.bufferedReader().use { it.readText() }
                text.takeIf { it.isNotBlank() }
            } catch (_: IOException) {
                null
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                null
            }
        }
    }
}
