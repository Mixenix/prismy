package io.prismy.core.linux

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.GraphicsEnvironment
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Duration
import java.util.concurrent.TimeUnit
import javax.swing.JFileChooser
import javax.swing.SwingUtilities

class DefaultDirectoryPicker internal constructor(
    private val portal: PortalDirectoryChooser?,
    private val commandRunner: CommandRunner,
    private val swingChooser: SwingChooser,
    private val timeout: Duration,
) : DirectoryPicker {

    constructor() : this(
        portal = XdgPortalDirectoryChooser.fromEnvironment(),
        commandRunner = ProcessCommandRunner(System.getenv()),
        swingChooser = FileChooserSwingChooser(),
        timeout = DEFAULT_TIMEOUT,
    )

    private val commandMechanisms = listOf(
        CommandDirectoryMechanism("kdialog", commandRunner, ::kdialogArguments),
        CommandDirectoryMechanism("zenity", commandRunner, ::zenityArguments),
    )

    override val available: Boolean =
        portal != null || commandMechanisms.any { it.available } || swingChooser.available

    override suspend fun pickDirectory(title: String, initialDirectory: Path?): DirectoryPickResult {
        if (!available) throw LinuxIntegrationError.DirectoryPickerUnavailable()

        portal?.let { chooser ->
            val portalAttempt = runCatching { chooser.pick(title, initialDirectory) }
                .getOrElse { DirectoryAttempt.Unavailable }
            when (portalAttempt) {
                is DirectoryAttempt.Picked -> return DirectoryPickResult(portalAttempt.path, cancelled = false)
                DirectoryAttempt.Cancelled -> return DirectoryPickResult(null, cancelled = true)
                DirectoryAttempt.Unavailable -> Unit
            }
        }

        for (mechanism in commandMechanisms) {
            val attempt = withContext(Dispatchers.IO) { mechanism.pick(title, initialDirectory, timeout) }
            when (attempt) {
                is DirectoryAttempt.Picked -> return DirectoryPickResult(attempt.path, cancelled = false)
                DirectoryAttempt.Cancelled -> return DirectoryPickResult(null, cancelled = true)
                DirectoryAttempt.Unavailable -> Unit
            }
        }

        if (swingChooser.available) {
            val attempt = withContext(Dispatchers.IO) {
                runCatching { swingChooser.pick(title, initialDirectory) }
                    .getOrElse { DirectoryAttempt.Unavailable }
            }
            when (attempt) {
                is DirectoryAttempt.Picked -> return DirectoryPickResult(attempt.path, cancelled = false)
                DirectoryAttempt.Cancelled -> return DirectoryPickResult(null, cancelled = true)
                DirectoryAttempt.Unavailable -> Unit
            }
        }

        return DirectoryPickResult(null, cancelled = true)
    }

    private companion object {
        val DEFAULT_TIMEOUT: Duration = Duration.ofMinutes(2)

        fun kdialogArguments(title: String, initialDirectory: Path?): List<String> = buildList {
            add("--getexistingdirectory")
            initialDirectory?.let { add(it.toString()) }
            add("--title")
            add(title)
        }

        fun zenityArguments(title: String, initialDirectory: Path?): List<String> = buildList {
            add("--file-selection")
            add("--directory")
            add("--title=$title")
            initialDirectory?.let {
                val directory = it.toString().trimEnd(File.separatorChar) + File.separator
                add("--filename=$directory")
            }
        }
    }
}

internal interface CommandRunner {
    fun resolve(name: String): Path?

    fun run(executable: Path, arguments: List<String>, timeout: Duration): CommandResult
}

internal data class CommandResult(val exitCode: Int, val stdout: String, val stderr: String)

internal class ProcessCommandRunner(
    private val environment: Map<String, String> = System.getenv(),
) : CommandRunner {

    override fun resolve(name: String): Path? {
        val searchPath = environment["PATH"] ?: return null
        return searchPath.split(File.pathSeparatorChar)
            .asSequence()
            .filter { it.isNotBlank() }
            .map { Path.of(it, name) }
            .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
    }

    override fun run(executable: Path, arguments: List<String>, timeout: Duration): CommandResult {
        val process = ProcessBuilder(listOf(executable.toString()) + arguments)
            .apply { environment().putAll(environment) }
            .start()
        val finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)
        if (!finished) {
            process.destroyForcibly()
            process.waitFor(5, TimeUnit.SECONDS)
            return CommandResult(exitCode = -1, stdout = "", stderr = "picker command timed out")
        }
        val stdout = process.inputStream.bufferedReader().use { it.readText() }
        val stderr = process.errorStream.bufferedReader().use { it.readText() }
        return CommandResult(process.exitValue(), stdout, stderr)
    }
}

internal class CommandDirectoryMechanism(
    private val executableName: String,
    private val runner: CommandRunner,
    private val arguments: (String, Path?) -> List<String>,
) {
    val available: Boolean get() = runner.resolve(executableName) != null

    fun pick(title: String, initialDirectory: Path?, timeout: Duration): DirectoryAttempt {
        val executable = runner.resolve(executableName) ?: return DirectoryAttempt.Unavailable
        val result = try {
            runner.run(executable, arguments(title, initialDirectory), timeout)
        } catch (_: Exception) {
            return DirectoryAttempt.Unavailable
        }
        return when (result.exitCode) {
            0 -> parsePickerOutput(result.stdout)
                ?.let { DirectoryAttempt.Picked(it) }
                ?: DirectoryAttempt.Unavailable
            1 -> DirectoryAttempt.Cancelled
            else -> DirectoryAttempt.Unavailable
        }
    }
}

internal fun parsePickerOutput(output: String): Path? {
    val line = output.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
    return runCatching {
        when {
            line.startsWith("file:") -> Paths.get(URI(line))
            line.contains("://") -> null
            else -> Path.of(line)
        }
    }.getOrNull()
}

internal interface SwingChooser {
    val available: Boolean

    fun pick(title: String, initialDirectory: Path?): DirectoryAttempt
}

internal class FileChooserSwingChooser : SwingChooser {
    override val available: Boolean = !GraphicsEnvironment.isHeadless()

    override fun pick(title: String, initialDirectory: Path?): DirectoryAttempt {
        if (!available) return DirectoryAttempt.Unavailable
        var attempt: DirectoryAttempt = DirectoryAttempt.Cancelled
        try {
            SwingUtilities.invokeAndWait {
                val chooser = JFileChooser().apply {
                    dialogTitle = title
                    fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                    if (initialDirectory != null && Files.isDirectory(initialDirectory)) {
                        currentDirectory = initialDirectory.toFile()
                    }
                }
                attempt = if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                    chooser.selectedFile?.toPath()
                        ?.let { DirectoryAttempt.Picked(it) }
                        ?: DirectoryAttempt.Cancelled
                } else {
                    DirectoryAttempt.Cancelled
                }
            }
        } catch (_: Exception) {
            return DirectoryAttempt.Unavailable
        }
        return attempt
    }
}
