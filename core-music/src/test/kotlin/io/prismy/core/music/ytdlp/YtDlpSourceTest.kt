package io.prismy.core.music.ytdlp

import io.prismy.core.music.AudioQuality
import io.prismy.core.music.StreamSource
import io.prismy.core.platform.OperatingSystem
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import io.prismy.core.vpn.ProxyEndpoint
import io.prismy.core.vpn.ProxyEndpointProvider
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@DisabledOnOs(OS.WINDOWS)
class YtDlpSourceTest {
    @TempDir
    lateinit var directory: Path

    private val clock = Clock.fixed(Instant.parse("2026-12-13T12:00:00Z"), ZoneOffset.UTC)
    private val endpoint = ProxyEndpoint(host = "127.0.0.1", socksPort = 1080, httpPort = 18080, entryPort = null)
    private val provider = ProxyEndpointProvider { endpoint }

    private fun script(body: String, path: Path = directory.resolve("yt-dlp")): Path {
        val target = if (OperatingSystem.current() == OperatingSystem.WINDOWS && !path.fileName.toString().endsWith(".exe")) {
            path.resolveSibling(path.fileName.toString() + ".exe")
        } else {
            path
        }
        target.parent?.let(Files::createDirectories)
        Files.writeString(target, "#!/bin/sh\n$body\n")
        if (OperatingSystem.current() != OperatingSystem.WINDOWS) {
            Files.setPosixFilePermissions(
                target,
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE),
            )
        }
        return target
    }

    @Test
    fun `resolves url and forwards the proxy`() = runTest {
        val argsFile = directory.resolve("args.txt")
        val binary = script(
            "printf '%s\\n' \"\$@\" > '${argsFile}'\n" +
                "printf 'https://media.invalid/audio?expire=2000000000\\twebm\\t128.4\\n'",
        )
        val source = YtDlpSource(binary, provider, clock, timeoutMs = 5_000)

        val stream = requireNotNull(source.resolve("vid00000001", AudioQuality.STANDARD))

        assertEquals(StreamSource.YTDLP, stream.source)
        assertEquals("audio/webm", stream.mimeType)
        assertEquals(128, stream.bitrateKbps)
        assertEquals(Instant.ofEpochSecond(2_000_000_000), stream.expiresAt)
        val args = Files.readAllLines(argsFile)
        assertTrue(args.contains("--proxy"))
        assertTrue(args.contains("http://127.0.0.1:18080"))
        assertTrue(args.any { it.endsWith("watch?v=vid00000001") })
    }

    @Test
    fun `retries once after a transient failure`() = runTest {
        val marker = directory.resolve("retry-marker")
        val binary = script(
            "if [ -f '${marker}' ]; then\n" +
                "  printf 'https://media.invalid/audio?expire=2000000000\\twebm\\t96\\n'\n" +
                "else\n  touch '${marker}'\n  exit 1\nfi",
        )
        val source = YtDlpSource(binary, provider, clock, timeoutMs = 5_000)

        val stream = requireNotNull(source.resolve("vid00000001", AudioQuality.STANDARD))

        assertEquals("audio/webm", stream.mimeType)
        assertEquals(96, stream.bitrateKbps)
    }

    @Test
    fun `passes cookies through a temporary file and deletes it`() = runTest {
        val argsFile = directory.resolve("cookie-args.txt")
        val binary = script(
            "printf '%s\\n' \"\$@\" > '${argsFile}'\n" +
                "printf 'https://media.invalid/audio?expire=2000000000\\twebm\\t128\\n'",
        )
        val source = YtDlpSource(
            binary,
            provider,
            clock,
            timeoutMs = 5_000,
            cookieProvider = { "SAPISID=synthetic-secret; SID=synthetic-sid" },
        )

        val stream = requireNotNull(source.resolve("vid00000001", AudioQuality.STANDARD))

        assertEquals(StreamSource.YTDLP, stream.source)
        val args = Files.readAllLines(argsFile)
        val cookieIndex = args.indexOf("--cookies")
        assertTrue(cookieIndex >= 0)
        val cookieFile = Path.of(args[cookieIndex + 1])
        assertFalse(Files.exists(cookieFile))
    }

    @Test
    fun `non zero exit returns null`() = runTest {
        val binary = script("exit 3")
        val source = YtDlpSource(binary, provider, clock, timeoutMs = 5_000)

        assertNull(source.resolve("vid00000001", AudioQuality.STANDARD))
    }

    @Test
    fun `locate searches the parent tools directory when run from a module`() {
        val project = directory.resolve("repo/app-desktop")
        Files.createDirectories(project)
        val binary = script("exit 0", directory.resolve("repo/tools/yt-dlp/yt-dlp"))

        assertEquals(
            binary.toAbsolutePath().normalize(),
            YtDlpSource.locate(
                projectRoot = project,
                pathVariable = "",
                environment = emptyMap(),
                systemProperties = emptyMap(),
                userHome = directory.resolve("home"),
            ),
        )
    }

    @Test
    fun `locate accepts YT_DLP and the per-user XDG directory`() {
        val envBinary = script("exit 0", directory.resolve("env/yt-dlp"))
        val xdgBinary = script("exit 0", directory.resolve("xdg/prismy/bin/yt-dlp"))
        val project = directory.resolve("empty")
        Files.createDirectories(project)

        assertEquals(
            envBinary.toAbsolutePath().normalize(),
            YtDlpSource.locate(
                projectRoot = project,
                pathVariable = "",
                environment = mapOf("YT_DLP" to envBinary.toString()),
                systemProperties = emptyMap(),
                userHome = directory.resolve("home"),
            ),
        )
        assertEquals(
            xdgBinary.toAbsolutePath().normalize(),
            YtDlpSource.locate(
                projectRoot = project,
                pathVariable = "",
                environment = mapOf("XDG_DATA_HOME" to directory.resolve("xdg").toString()),
                systemProperties = emptyMap(),
                userHome = directory.resolve("home"),
            ),
        )
    }

    @Test
    fun `locate prefers configured binary`() {
        val binary = script("exit 0", directory.resolve("tools/yt-dlp/yt-dlp"))

        assertEquals(binary, YtDlpSource.locate(projectRoot = directory, pathVariable = ""))
        assertFalse(Files.isExecutable(directory.resolve("missing")))
    }
}
