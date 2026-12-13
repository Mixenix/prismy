package io.prismy.core.audio

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assumptions
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.math.PI
import kotlin.math.sin

/**
 * Opt-in smoke test against the real mpv binary. Skipped when mpv is not installed, so the unit
 * suite never depends on external processes.
 */
class UnixSocketMpvIpcIntegrationTest {

    @Test
    fun `real mpv answers JSON IPC commands and property events`() = runBlocking {
        val mpv = findMpv()
        Assumptions.assumeTrue(mpv != null, "mpv is not installed")
        val directory = Files.createTempDirectory("prismy-mpv-integration")
        val socket = directory.resolve("mpv.sock")
        val process = ProcessBuilder(
            mpv!!.absolutePath,
            "--no-video",
            "--idle=yes",
            "--no-config",
            "--no-terminal",
            "--input-ipc-server=$socket",
        )
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        val client = UnixSocketMpvIpcClient(
            socketPath = socket,
            connectTimeoutMs = 5_000,
            commandTimeoutMs = 5_000,
        )
        try {
            connectWithRetry(client)
            val version = client.command("get_property", "mpv-version")
            assertTrue(version is String && version.isNotBlank(), "mpv-version must be reported")

            client.command("observe_property", 1, "idle-active")
            val event = withTimeout(5_000) {
                client.events().first { it is MpvEvent.PropertyChanged && it.name == "idle-active" }
            }
            assertTrue(event is MpvEvent.PropertyChanged)
        } finally {
            try {
                client.disconnect()
            } catch (_: Exception) {
            }
            process.destroy()
            if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly()
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun `real mpv plays a local file through the player and reports the end of file`() = runBlocking {
        val mpv = findMpv()
        Assumptions.assumeTrue(mpv != null, "mpv is not installed")
        val directory = Files.createTempDirectory("prismy-mpv-playback-integration")
        val socket = directory.resolve("mpv.sock")
        val audioFile = directory.resolve("tone.wav")
        writeWav(audioFile, durationMs = 500)
        val player = MpvAudioPlayer(
            config = MpvPlayerConfig(
                executable = mpv!!.absolutePath,
                socketPath = socket,
                connectTimeoutMs = 5_000,
                commandTimeoutMs = 5_000,
                versionProbeTimeoutMs = 5_000,
                extraArguments = listOf("--ao=null"),
            ),
        )
        try {
            player.load(audioFile.toUri().toString())
            player.play()

            val ended = withTimeout(15_000) {
                player.state.first {
                    it.status == PlaybackStatus.ENDED || it.status == PlaybackStatus.ERROR
                }
            }

            assertEquals(PlaybackStatus.ENDED, ended.status)
            assertTrue(ended.durationMs in 400..600, "unexpected duration ${ended.durationMs}")
        } finally {
            player.release()
            directory.toFile().deleteRecursively()
        }
    }

    private fun writeWav(path: Path, durationMs: Int) {
        val sampleRate = 8_000
        val frameCount = sampleRate * durationMs / 1_000
        val dataSize = frameCount * 2
        val buffer = ByteBuffer.allocate(WAV_HEADER_SIZE + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray())
        buffer.putInt(36 + dataSize)
        buffer.put("WAVE".toByteArray())
        buffer.put("fmt ".toByteArray())
        buffer.putInt(16)
        buffer.putShort(1)
        buffer.putShort(1)
        buffer.putInt(sampleRate)
        buffer.putInt(sampleRate * 2)
        buffer.putShort(2)
        buffer.putShort(16)
        buffer.put("data".toByteArray())
        buffer.putInt(dataSize)
        for (frame in 0 until frameCount) {
            val sample = (3_000 * sin(2 * PI * 440 * frame / sampleRate)).toInt().toShort()
            buffer.putShort(sample)
        }
        Files.write(path, buffer.array())
    }

    private suspend fun connectWithRetry(client: UnixSocketMpvIpcClient) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (true) {
            try {
                client.connect()
                return
            } catch (failure: AudioError.IpcConnectionFailed) {
                if (System.nanoTime() > deadline) throw failure
                delay(50)
            }
        }
    }

    private fun findMpv(): File? {
        val path = System.getenv("PATH") ?: return null
        for (entry in path.split(File.pathSeparatorChar)) {
            if (entry.isBlank()) continue
            val candidate = Path.of(entry, "mpv").toFile()
            if (candidate.canExecute()) return candidate
        }
        return null
    }

    private companion object {
        const val WAV_HEADER_SIZE = 44
    }
}
