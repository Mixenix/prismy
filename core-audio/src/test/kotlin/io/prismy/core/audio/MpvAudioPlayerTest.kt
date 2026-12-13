package io.prismy.core.audio

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MpvAudioPlayerTest {

    private lateinit var tempDirectory: Path
    private lateinit var socketPath: Path

    private class Harness(
        val player: MpvAudioPlayer,
        val ipc: FakeMpvIpcClient,
        val launcher: MpvProcessLauncher,
    ) {
        val fakeLauncher: FakeMpvProcessLauncher get() = launcher as FakeMpvProcessLauncher
    }

    @BeforeTest
    fun setUp() {
        tempDirectory = Files.createTempDirectory("prismy-mpv-player")
        socketPath = tempDirectory.resolve("prismy").resolve("mpv.sock")
    }

    @AfterTest
    fun tearDown() {
        tempDirectory.toFile().deleteRecursively()
    }

    private fun TestScope.harness(
        versionOutput: String = "mpv v0.38.0 Copyright © 2000-2024 mpv/MPlayer/mplayer2 projects",
        executable: String = "mpv",
        connectTimeoutMs: Long = 1_000,
        launcher: MpvProcessLauncher = FakeMpvProcessLauncher(versionOutput),
    ): Harness {
        val ipc = FakeMpvIpcClient()
        val player = MpvAudioPlayer(
            config = MpvPlayerConfig(
                executable = executable,
                socketPath = socketPath,
                connectTimeoutMs = connectTimeoutMs,
                commandTimeoutMs = 1_000,
                versionProbeTimeoutMs = 1_000,
            ),
            launcher = launcher,
            ipcClientFactory = { ipc },
            dispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        return Harness(player, ipc, launcher)
    }

    private val streamUrl = "http://127.0.0.1:4321/stream/track?ext=webm"

    @Test
    fun `load launches mpv with the required flags and observes playback properties`() = runTest {
        val harness = harness()

        harness.player.load(streamUrl, startAtMs = 5_000)

        val versionProbe = harness.fakeLauncher.launchedCommands.first()
        assertEquals(listOf("mpv", "--version"), versionProbe)
        assertEquals(
            listOf("mpv") +
                MpvAudioPlayer.PLAYBACK_FLAGS +
                listOf("--input-ipc-server=$socketPath"),
            harness.fakeLauncher.playbackCommand,
        )
        assertEquals(6, harness.ipc.commandsNamed("observe_property").size)
        assertEquals(
            listOf(
                listOf("observe_property", 1, "time-pos"),
                listOf("observe_property", 2, "duration"),
                listOf("observe_property", 3, "pause"),
                listOf("observe_property", 4, "eof-reached"),
                listOf("observe_property", 5, "idle-active"),
                listOf("observe_property", 6, "volume"),
            ),
            harness.ipc.commandsNamed("observe_property"),
        )
        assertEquals(
            listOf(listOf("loadfile", streamUrl, "replace", -1, "start=5")),
            harness.ipc.commandsNamed("loadfile"),
        )
        assertEquals(PlaybackStatus.LOADING, harness.player.state.value.status)
        assertEquals(5_000, harness.player.state.value.positionMs)
    }

    @Test
    fun `load on mpv before 0_38 passes per file options as third argument`() = runTest {
        val harness = harness(versionOutput = readResource("mpv/version-0.37.0.txt"))

        harness.player.load(streamUrl, startAtMs = 1_500)

        assertEquals(
            listOf(listOf("loadfile", streamUrl, "replace", "start=1.5")),
            harness.ipc.commandsNamed("loadfile"),
        )
    }

    @Test
    fun `load without offset omits the per file options`() = runTest {
        val harness = harness()

        harness.player.load(streamUrl)

        assertEquals(
            listOf(listOf("loadfile", streamUrl, "replace")),
            harness.ipc.commandsNamed("loadfile"),
        )
    }

    @Test
    fun `property and file events drive the playback state`() = runTest {
        val harness = harness()
        harness.player.load(streamUrl)

        harness.ipc.emit(MpvEvent.FileLoaded(durationMs = 213_440))
        harness.ipc.emit(MpvEvent.PropertyChanged("duration", 213.44))
        harness.ipc.emit(MpvEvent.PropertyChanged("time-pos", 12.5))
        harness.ipc.emit(MpvEvent.PausedChanged(true))

        val paused = harness.player.state.value
        assertEquals(PlaybackStatus.PAUSED, paused.status)
        assertEquals(213_440, paused.durationMs)
        assertEquals(12_500, paused.positionMs)

        harness.ipc.emit(MpvEvent.PropertyChanged("volume", 55.0))
        assertEquals(55, harness.player.state.value.volumePercent)

        harness.ipc.emit(MpvEvent.PropertyChanged("eof-reached", true))
        val ended = harness.player.state.value
        assertEquals(PlaybackStatus.ENDED, ended.status)
        assertEquals(213_440, ended.positionMs)

        harness.ipc.emit(MpvEvent.PropertyChanged("idle-active", true))
        assertEquals(PlaybackStatus.IDLE, harness.player.state.value.status)
        assertEquals(0, harness.player.state.value.positionMs)
    }

    @Test
    fun `end file events update the status`() = runTest {
        val harness = harness()
        harness.player.load(streamUrl)
        harness.ipc.emit(MpvEvent.FileLoaded(durationMs = 60_000))
        harness.ipc.emit(MpvEvent.PropertyChanged("duration", 60.0))

        harness.ipc.emit(MpvEvent.EndFile(EndReason.EOF))

        assertEquals(PlaybackStatus.ENDED, harness.player.state.value.status)
        assertEquals(60_000, harness.player.state.value.positionMs)

        harness.player.load(streamUrl)
        harness.ipc.emit(MpvEvent.EndFile(EndReason.STOP))
        assertEquals(PlaybackStatus.IDLE, harness.player.state.value.status)
    }

    @Test
    fun `control commands are sent to mpv`() = runTest {
        val harness = harness()
        harness.player.load(streamUrl)

        harness.player.play()
        harness.player.pause()
        harness.player.seekTo(30_000)
        harness.player.setVolume(40)
        harness.player.setMuted(true)
        harness.player.setSpeed(1.25)
        assertEquals(30_000, harness.player.state.value.positionMs)
        harness.player.stop()

        assertEquals(
            listOf(listOf("set_property", "pause", false)),
            harness.ipc.commandsNamed("set_property").filter { it.getOrNull(1) == "pause" && it.getOrNull(2) == false },
        )
        assertTrue(
            harness.ipc.commandsNamed("set_property")
                .any { it == listOf("set_property", "pause", true) },
        )
        assertTrue(
            harness.ipc.commandsNamed("seek")
                .any { it == listOf("seek", "30", "absolute+exact") },
        )
        assertTrue(
            harness.ipc.commandsNamed("set_property")
                .any { it == listOf("set_property", "volume", 40) },
        )
        assertTrue(
            harness.ipc.commandsNamed("set_property")
                .any { it == listOf("set_property", "mute", true) },
        )
        assertTrue(
            harness.ipc.commandsNamed("set_property")
                .any { it == listOf("set_property", "speed", 1.25) },
        )
        assertEquals(listOf(listOf("stop")), harness.ipc.commandsNamed("stop"))
        assertEquals(40, harness.player.state.value.volumePercent)
        assertEquals(true, harness.player.state.value.muted)
        assertEquals(1.25, harness.player.state.value.speed)
        assertEquals(0, harness.player.state.value.positionMs)
    }

    @Test
    fun `audio filters are recomposed from equalizer normalization and pitch`() = runTest {
        val harness = harness()
        harness.player.load(streamUrl)

        harness.player.setEqualizer(
            EqualizerSettings(enabled = true, bands = listOf(EqBand(1_000, 3f))),
        )
        harness.player.setNormalization(true)
        harness.player.setPitch(1.05)

        val afCommands = harness.ipc.commandsNamed("set_property").filter { it.getOrNull(1) == "af" }
        assertEquals(
            listOf("set_property", "af", "lavfi=[equalizer=f=1000:width_type=o:width=2:g=3],lavfi=[loudnorm],rubberband=pitch-scale=1.05"),
            afCommands.last(),
        )
        assertEquals(1.05, harness.player.state.value.pitch)

        harness.player.setEqualizer(EqualizerSettings())
        harness.player.setNormalization(false)
        harness.player.setPitch(1.0)

        assertEquals(
            listOf("set_property", "af", ""),
            harness.ipc.commandsNamed("set_property").filter { it.getOrNull(1) == "af" }.last(),
        )
    }

    @Test
    fun `connect retries until the ipc socket answers`() = runTest {
        val ipc = FakeMpvIpcClient().apply { connectFailures = 2 }
        val launcher = FakeMpvProcessLauncher()
        val player = MpvAudioPlayer(
            config = MpvPlayerConfig(
                socketPath = socketPath,
                connectTimeoutMs = 2_000,
                versionProbeTimeoutMs = 1_000,
            ),
            launcher = launcher,
            ipcClientFactory = { ipc },
            dispatcher = UnconfinedTestDispatcher(testScheduler),
        )

        player.load(streamUrl)

        assertEquals(3, ipc.connectCount)
        assertTrue(ipc.connected)
    }

    @Test
    fun `missing mpv binary is reported with searched paths`() = runTest {
        val failingLauncher = MpvProcessLauncher { throw IOException("cannot run mpv") }
        val harness = harness(launcher = failingLauncher)

        val failure = assertFailsWith<AudioError.MpvBinaryNotFound> {
            harness.player.load(streamUrl)
        }

        assertEquals(listOf("mpv"), failure.searchedPaths)
    }

    @Test
    fun `release is idempotent and stops the mpv process`() = runTest {
        val harness = harness()
        harness.player.load(streamUrl)
        val process = harness.fakeLauncher.playbackProcess

        harness.player.release()
        harness.player.release()

        assertFalse(process.isAlive)
        assertTrue(harness.ipc.commandsNamed("quit").isNotEmpty())
        assertEquals(1, harness.ipc.disconnectCount)
        assertFailsWith<IllegalStateException> { harness.player.load(streamUrl) }
    }

    @Test
    fun `decoded events are exposed for the playback controller`() = runTest {
        val harness = harness()
        harness.player.load(streamUrl)

        harness.ipc.emit(MpvEvent.FileLoaded(durationMs = 1_000))

        assertEquals(MpvEvent.FileLoaded(1_000), withTimeout(1_000) { harness.player.events.first() })
    }

    @Test
    fun `unexpected mpv exit reports a crash`() = runTest {
        val harness = harness()
        harness.player.load(streamUrl)

        harness.fakeLauncher.playbackProcess.crash(exitCode = 9)

        val state = harness.player.state.value
        assertEquals(PlaybackStatus.ERROR, state.status)
        assertEquals(AudioError.PlayerCrashed(9).message, state.error?.message)
    }
}
