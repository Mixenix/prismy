package io.prismy.app.state

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import io.prismy.core.platform.OperatingSystem
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

/** Picks one text file without opening fragile Compose/AWT dialogs inside the app window. */
class DesktopFilePicker(
    private val command: (List<String>) -> String? = ::runCommand,
    private val commandExists: (String) -> Boolean = ::existsOnPath,
    private val awtPicker: (String) -> Path? = ::pickWithAwt,
) {
    suspend fun pick(title: String): Path? = withContext(Dispatchers.IO) {
        val home = Path.of(System.getProperty("user.home"))
        val os = OperatingSystem.current()
        val commands = buildList {
            if (os == OperatingSystem.MACOS && commandExists("osascript")) {
                add(listOf("osascript", "-e", "POSIX path of (choose file with prompt \"$title\")"))
            }
            if (os == OperatingSystem.WINDOWS && commandExists("powershell")) {
                add(
                    listOf(
                        "powershell", "-NoProfile", "-Command",
                        "Add-Type -AssemblyName System.Windows.Forms; \$d=New-Object System.Windows.Forms.OpenFileDialog; " +
                            "if(\$d.ShowDialog() -eq 'OK'){Write-Output \$d.FileName}",
                    ),
                )
            }
            if (os == OperatingSystem.LINUX && commandExists("kdialog")) {
                add(listOf("kdialog", "--getopenfilename", home.toString(), "*.txt *.conf *.json", "--title", title))
            }
            if (os == OperatingSystem.LINUX && commandExists("zenity")) {
                add(listOf("zenity", "--file-selection", "--title=$title", "--filename=$home/"))
            }
        }
        for (candidate in commands) {
            val output = command(candidate)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val path = runCatching { Path.of(output) }.getOrNull() ?: continue
            if (Files.isRegularFile(path)) return@withContext path
        }
        runCatching { awtPicker(title) }.getOrNull()?.takeIf { Files.isRegularFile(it) }
    }

    private companion object {
        fun existsOnPath(command: String): Boolean =
            System.getenv("PATH").orEmpty().split(java.io.File.pathSeparator)
                .filter { it.isNotBlank() }
                .any { directory -> Files.isExecutable(Path.of(directory, command)) }

        fun runCommand(command: List<String>): String? = try {
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val finished = process.waitFor(15, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                null
            } else if (process.exitValue() != 0) {
                null
            } else {
                process.inputStream.bufferedReader().use { it.readText() }.takeIf { it.isNotBlank() }
            }
        } catch (_: Exception) {
            null
        }

        fun pickWithAwt(title: String): Path? {
            var selected: Path? = null
            SwingUtilities.invokeAndWait {
                val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
                dialog.isVisible = true
                dialog.files.firstOrNull()?.let { selected = it.toPath() }
                dialog.dispose()
            }
            return selected
        }
    }
}
