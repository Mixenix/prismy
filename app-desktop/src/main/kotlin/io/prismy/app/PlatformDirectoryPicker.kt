package io.prismy.app

import io.prismy.core.linux.DefaultDirectoryPicker
import io.prismy.core.linux.DirectoryPickResult
import io.prismy.core.linux.DirectoryPicker
import io.prismy.core.platform.OperatingSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.swing.JFileChooser
import javax.swing.SwingUtilities

/** Linux keeps the XDG/kdialog/zenity adapter; other OS use a Swing directory chooser. */
class PlatformDirectoryPicker(
    private val linux: DirectoryPicker = DefaultDirectoryPicker(),
) : DirectoryPicker {
    override val available: Boolean = true

    override suspend fun pickDirectory(title: String, initialDirectory: Path?): DirectoryPickResult {
        val os = OperatingSystem.current()
        if (os == OperatingSystem.LINUX) return linux.pickDirectory(title, initialDirectory)
        nativePick(os, title, initialDirectory)?.let { return DirectoryPickResult(it, cancelled = false) }
        return withContext(Dispatchers.IO) {
            var selected: Path? = null
            var cancelled = false
            SwingUtilities.invokeAndWait {
                val chooser = JFileChooser(initialDirectory?.toFile())
                chooser.dialogTitle = title
                chooser.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                chooser.isAcceptAllFileFilterUsed = false
                when (chooser.showOpenDialog(null)) {
                    JFileChooser.APPROVE_OPTION -> selected = chooser.selectedFile?.toPath()
                    else -> cancelled = true
                }
            }
            DirectoryPickResult(selected, cancelled)
        }
    }

    private fun nativePick(os: OperatingSystem, title: String, initial: Path?): Path? = try {
        val command = when (os) {
            OperatingSystem.MACOS -> listOf(
                "osascript", "-e",
                "POSIX path of (choose folder with prompt \"$title\"" + (initial?.let { " default location (POSIX file \"$it\")" } ?: "") + ")",
            )
            OperatingSystem.WINDOWS -> listOf(
                "powershell", "-NoProfile", "-Command",
                "Add-Type -AssemblyName System.Windows.Forms; " +
                    "\$d=New-Object System.Windows.Forms.FolderBrowserDialog; \$d.Description='$title'; " +
                    "if(\$d.ShowDialog() -eq 'OK'){Write-Output \$d.SelectedPath}",
            )
            else -> return null
        }
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        if (!process.waitFor(60, TimeUnit.SECONDS) || process.exitValue() != 0) {
            process.destroyForcibly()
            return null
        }
        val path = process.inputStream.bufferedReader().use { it.readText() }.trim().takeIf { it.isNotBlank() }
            ?.let { Path.of(it) } ?: return null
        path.takeIf { Files.isDirectory(it) }
    } catch (_: Exception) {
        null
    }
}
