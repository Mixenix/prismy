package io.prismy.core.linux

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DefaultDirectoryPickerTest {

    @TempDir
    lateinit var tempDirectory: Path

    private data class Harness(
        val picker: DefaultDirectoryPicker,
        val binDirectory: Path,
        val argumentsLog: Path,
        val swing: FakeSwingChooser?,
        val portal: FakePortal?,
    )

    @Test
    fun `kdialog selection wins and argument passing is explicit`() = runTest {
        val chosen = Files.createDirectory(tempDirectory.resolve("chosen"))
        val harness = harness(kdialog = ScriptResult(chosen.toString(), 0))

        val result = harness.picker.pickDirectory("Pick a folder")

        assertEquals(chosen, result.selectedPath)
        assertFalse(result.cancelled)
        assertEquals(
            listOf("kdialog --getexistingdirectory --title Pick a folder"),
            readArguments(harness.argumentsLog),
        )
    }

    @Test
    fun `initial directory is passed to kdialog`() = runTest {
        val chosen = Files.createDirectory(tempDirectory.resolve("chosen"))
        val initial = Files.createDirectory(tempDirectory.resolve("initial"))
        val harness = harness(kdialog = ScriptResult(chosen.toString(), 0))

        harness.picker.pickDirectory("Pick a folder", initial)

        assertEquals(
            listOf("kdialog --getexistingdirectory $initial --title Pick a folder"),
            readArguments(harness.argumentsLog),
        )
    }

    @Test
    fun `user cancellation stops the fallback chain`() = runTest {
        val harness = harness(
            kdialog = ScriptResult("", 1),
            zenity = ScriptResult("", 0),
        )

        val result = harness.picker.pickDirectory("Pick a folder")

        assertNull(result.selectedPath)
        assertTrue(result.cancelled)
        assertEquals(listOf("kdialog --getexistingdirectory --title Pick a folder"), readArguments(harness.argumentsLog))
    }

    @Test
    fun `zenity is used when kdialog is absent and file uris are decoded`() = runTest {
        val chosen = Files.createDirectory(tempDirectory.resolve("zenity-chosen"))
        val harness = harness(zenity = ScriptResult(chosen.toUri().toString(), 0))

        val result = harness.picker.pickDirectory("Pick a folder")

        assertEquals(chosen, result.selectedPath)
        assertEquals(
            listOf("zenity --file-selection --directory --title=Pick a folder"),
            readArguments(harness.argumentsLog),
        )
    }

    @Test
    fun `zenity receives the initial directory as file name`() = runTest {
        val chosen = Files.createDirectory(tempDirectory.resolve("zenity-chosen"))
        val initial = Files.createDirectory(tempDirectory.resolve("initial"))
        val harness = harness(zenity = ScriptResult(chosen.toString(), 0))

        harness.picker.pickDirectory("Pick a folder", initial)

        assertTrue(readArguments(harness.argumentsLog).single().contains("--filename=$initial/"))
    }

    @Test
    fun `command failures fall through to swing`() = runTest {
        val chosen = Files.createDirectory(tempDirectory.resolve("swing-chosen"))
        val harness = harness(
            kdialog = ScriptResult("", 2),
            zenity = ScriptResult("", 3),
            swing = FakeSwingChooser(available = true, attempt = DirectoryAttempt.Picked(chosen)),
        )

        val result = harness.picker.pickDirectory("Pick a folder")

        assertEquals(chosen, result.selectedPath)
        assertTrue(harness.swing?.called == true)
    }

    @Test
    fun `swing cancellation yields a cancelled result`() = runTest {
        val harness = harness(
            swing = FakeSwingChooser(available = true, attempt = DirectoryAttempt.Cancelled),
        )

        val result = harness.picker.pickDirectory("Pick a folder")

        assertNull(result.selectedPath)
        assertTrue(result.cancelled)
    }

    @Test
    fun `no mechanism reports unavailable`() = runTest {
        val harness = harness(swing = FakeSwingChooser(available = false, attempt = DirectoryAttempt.Unavailable))

        assertFalse(harness.picker.available)
        assertFailsWith<LinuxIntegrationError.DirectoryPickerUnavailable> {
            harness.picker.pickDirectory("Pick a folder")
        }
    }

    @Test
    fun `portal selection bypasses native commands`() = runTest {
        val chosen = Files.createDirectory(tempDirectory.resolve("portal-chosen"))
        val portal = FakePortal(DirectoryAttempt.Picked(chosen))
        val harness = harness(kdialog = ScriptResult(chosen.toString(), 0), portal = portal)

        val result = harness.picker.pickDirectory("Pick a folder")

        assertEquals(chosen, result.selectedPath)
        assertEquals(1, portal.calls)
        assertFalse(Files.exists(harness.argumentsLog))
    }

    @Test
    fun `portal cancellation is final`() = runTest {
        val harness = harness(
            kdialog = ScriptResult(tempDirectory.toString(), 0),
            portal = FakePortal(DirectoryAttempt.Cancelled),
        )

        val result = harness.picker.pickDirectory("Pick a folder")

        assertTrue(result.cancelled)
        assertFalse(Files.exists(harness.argumentsLog))
    }

    @Test
    fun `portal unavailability falls back to kdialog`() = runTest {
        val chosen = Files.createDirectory(tempDirectory.resolve("chosen"))
        val harness = harness(
            kdialog = ScriptResult(chosen.toString(), 0),
            portal = FakePortal(DirectoryAttempt.Unavailable),
        )

        val result = harness.picker.pickDirectory("Pick a folder")

        assertEquals(chosen, result.selectedPath)
        assertEquals(1, harness.portal?.calls)
    }

    @Test
    fun `portal failures fall back to kdialog`() = runTest {
        val chosen = Files.createDirectory(tempDirectory.resolve("chosen"))
        val harness = harness(
            kdialog = ScriptResult(chosen.toString(), 0),
            portal = FakePortal(failure = IllegalStateException("portal crashed")),
        )

        val result = harness.picker.pickDirectory("Pick a folder")

        assertEquals(chosen, result.selectedPath)
    }

    @Test
    fun `empty command output falls through to swing`() = runTest {
        val chosen = Files.createDirectory(tempDirectory.resolve("swing-chosen"))
        val harness = harness(
            kdialog = ScriptResult("", 0),
            swing = FakeSwingChooser(available = true, attempt = DirectoryAttempt.Picked(chosen)),
        )

        val result = harness.picker.pickDirectory("Pick a folder")

        assertEquals(chosen, result.selectedPath)
    }

    @Test
    fun `picker output parsing handles paths and file uris`() {
        val directory = Files.createDirectory(tempDirectory.resolve("parsed"))

        assertEquals(directory, parsePickerOutput("  $directory  \n"))
        assertEquals(directory, parsePickerOutput(directory.toUri().toString()))
        assertNull(parsePickerOutput(""))
        assertNull(parsePickerOutput("   "))
        assertNull(parsePickerOutput("http://example.test/not-a-file"))
    }

    private fun harness(
        kdialog: ScriptResult? = null,
        zenity: ScriptResult? = null,
        swing: FakeSwingChooser = FakeSwingChooser(available = false, attempt = DirectoryAttempt.Unavailable),
        portal: FakePortal? = null,
    ): Harness {
        val binDirectory = Files.createDirectory(tempDirectory.resolve("bin"))
        val argumentsLog = tempDirectory.resolve("arguments.log")
        val environment = mutableMapOf(
            "PATH" to binDirectory.toString(),
            "PRISMY_ARGS_LOG" to argumentsLog.toString(),
        )
        kdialog?.let { installScript(binDirectory, "kdialog", it) }
        zenity?.let { installScript(binDirectory, "zenity", it) }
        val picker = DefaultDirectoryPicker(
            portal = portal,
            commandRunner = ProcessCommandRunner(environment),
            swingChooser = swing,
            timeout = Duration.ofSeconds(10),
        )
        return Harness(picker, binDirectory, argumentsLog, swing, portal)
    }

    private fun installScript(binDirectory: Path, name: String, result: ScriptResult) {
        val script = binDirectory.resolve(name)
        val quotedOutput = "'" + result.output.replace("'", "'\\''") + "'"
        Files.writeString(
            script,
            """
            #!/bin/sh
            echo "$name ${'$'}@" >> "${'$'}PRISMY_ARGS_LOG"
            printf '%s\n' $quotedOutput
            exit ${result.exitCode}
            """.trimIndent() + "\n",
        )
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"))
    }

    private fun readArguments(log: Path): List<String> =
        if (!Files.exists(log)) emptyList() else Files.readAllLines(log)

    private data class ScriptResult(val output: String, val exitCode: Int)

    private class FakeSwingChooser(
        override val available: Boolean,
        private val attempt: DirectoryAttempt,
    ) : SwingChooser {
        var called: Boolean = false

        override fun pick(title: String, initialDirectory: Path?): DirectoryAttempt {
            called = true
            return attempt
        }
    }

    private class FakePortal(
        private val attempt: DirectoryAttempt = DirectoryAttempt.Unavailable,
        private val failure: Exception? = null,
    ) : PortalDirectoryChooser {
        var calls: Int = 0

        override suspend fun pick(title: String, initialDirectory: Path?): DirectoryAttempt {
            calls++
            failure?.let { throw it }
            return attempt
        }
    }
}
