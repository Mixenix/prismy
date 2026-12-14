package io.prismy.core.audio

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.io.InputStream
import io.prismy.core.platform.OperatingSystem
import java.nio.file.Files
import java.nio.file.Path
import io.prismy.core.platform.FilePermissions
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

fun defaultMpvExecutable(os: OperatingSystem = OperatingSystem.current()): String {
    val name = "mpv" + os.executableSuffix
    val candidates = buildList {
        System.getProperty("compose.application.resources.dir")?.let { resources ->
            val base = Path.of(resources)
            add(base.resolve("bin").resolve(name))
            base.parent?.resolve("bin")?.resolve(name)?.let(::add)
        }
        if (os == OperatingSystem.MACOS) {
            add(Path.of("/opt/homebrew/bin", name))
            add(Path.of("/usr/local/bin", name))
        }
        add(Path.of(name))
    }
    return candidates.firstOrNull { Files.isExecutable(it) }?.toString() ?: name
}

fun defaultMpvSocketPath(): Path {
    val runtimeDirectory = System.getenv("XDG_RUNTIME_DIR")?.takeIf { it.isNotBlank() }
        ?: System.getProperty("java.io.tmpdir")
    return Path.of(runtimeDirectory, "prismy", "mpv.sock")
}

data class MpvPlayerConfig(
    val executable: String = defaultMpvExecutable(),
    val socketPath: Path = defaultMpvSocketPath(),
    val connectTimeoutMs: Long = 2_000,
    val commandTimeoutMs: Long = 2_000,
    val versionProbeTimeoutMs: Long = 3_000,
    val volumePercent: Int = 100,
    val speed: Double = 1.0,
    val extraArguments: List<String> = emptyList(),
)

interface MpvProcess {
    val isAlive: Boolean

    val standardOutput: InputStream

    fun onExit(): CompletableFuture<Int>

    fun destroy()
}

fun interface MpvProcessLauncher {
    fun launch(command: List<String>): MpvProcess
}

class SystemMpvProcess(private val process: Process) : MpvProcess {

    override val isAlive: Boolean get() = process.isAlive

    override val standardOutput: InputStream get() = process.inputStream

    override fun onExit(): CompletableFuture<Int> = process.onExit().thenApply(Process::exitValue)

    override fun destroy() {
        process.destroy()
        try {
            if (!process.waitFor(PROCESS_EXIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            process.destroyForcibly()
        }
    }

    private companion object {
        const val PROCESS_EXIT_TIMEOUT_MS = 1_000L
    }
}

class SystemMpvProcessLauncher(private val workingDirectory: Path? = null) : MpvProcessLauncher {

    override fun launch(command: List<String>): MpvProcess {
        val builder = ProcessBuilder(command)
        if (command.any { it == VERSION_FLAG }) {
            builder.redirectErrorStream(true)
        } else {
            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD)
            builder.redirectError(ProcessBuilder.Redirect.DISCARD)
        }
        workingDirectory?.let { builder.directory(it.toFile()) }
        return SystemMpvProcess(builder.start())
    }

    private companion object {
        const val VERSION_FLAG = "--version"
    }
}

/**
 * mpv-backed [AudioPlayer]. The process is started lazily on the first playback command and is
 * controlled exclusively through [MpvIpcClient]; the process launcher and IPC factory are
 * constructor seams so unit tests never need a real mpv binary.
 */
class MpvAudioPlayer(
    private val config: MpvPlayerConfig = MpvPlayerConfig(),
    private val launcher: MpvProcessLauncher = SystemMpvProcessLauncher(),
    private val ipcClientFactory: (Path) -> MpvIpcClient = { path ->
        NamedPipeMpvIpcClient.forCurrentOs(path)
    },
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AudioPlayer {

    private class PropertyObservation(val id: Int, val name: String)

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lifecycle = Mutex()

    private val _state = MutableStateFlow(
        PlaybackState(volumePercent = config.volumePercent.coerceIn(MIN_VOLUME, MAX_VOLUME)),
    )
    override val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<MpvEvent>(
        replay = EVENT_REPLAY,
        extraBufferCapacity = EVENT_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Decoded mpv events, used by [DefaultPlaybackController] for the FR-AUD-6 recovery. */
    val events: Flow<MpvEvent> = _events.asSharedFlow()

    private var process: MpvProcess? = null
    private var ipcClient: MpvIpcClient? = null
    private var eventJob: Job? = null
    private var exitJob: Job? = null
    private var version: MpvVersion? = null

    private var equalizer = EqualizerSettings()
    private var pitch = 1.0
    private var normalizationEnabled = false

    @Volatile
    private var released = false

    override suspend fun load(streamUrl: String, startAtMs: Long) {
        ensureStarted()
        val client = requireClient()
        val startPosition = startAtMs.coerceAtLeast(0)
        val mpvVersion = version ?: MpvVersion.MPV_0_38
        _state.update {
            it.copy(
                status = PlaybackStatus.LOADING,
                positionMs = startPosition,
                error = null,
            )
        }
        client.command(*MpvLoadfile.command(mpvVersion, streamUrl, startPosition).toTypedArray())
    }

    override suspend fun play() {
        ensureStarted()
        requireClient().command("set_property", "pause", false)
        _state.update { current ->
            if (current.status in ACTIVE_STATUSES) {
                current.copy(status = PlaybackStatus.PLAYING, error = null)
            } else {
                current
            }
        }
    }

    override suspend fun pause() {
        ensureStarted()
        requireClient().command("set_property", "pause", true)
        _state.update { current ->
            if (current.status in ACTIVE_STATUSES) {
                current.copy(status = PlaybackStatus.PAUSED)
            } else {
                current
            }
        }
    }

    override suspend fun togglePause() {
        if (_state.value.status == PlaybackStatus.PAUSED) play() else pause()
    }

    override suspend fun stop() {
        ensureStarted()
        requireClient().command("stop")
        _state.update {
            it.copy(
                status = PlaybackStatus.IDLE,
                positionMs = 0,
                durationMs = 0,
                buffering = false,
            )
        }
    }

    override suspend fun seekTo(positionMs: Long) {
        ensureStarted()
        val position = positionMs.coerceAtLeast(0)
        requireClient().command(
            "seek",
            MpvLoadfile.seconds(position),
            SEEK_ABSOLUTE_EXACT,
        )
        _state.update { it.copy(positionMs = position) }
    }

    override suspend fun setVolume(percent: Int) {
        ensureStarted()
        val volume = percent.coerceIn(MIN_VOLUME, MAX_VOLUME)
        requireClient().command("set_property", "volume", volume)
        _state.update { it.copy(volumePercent = volume) }
    }

    override suspend fun setMuted(muted: Boolean) {
        ensureStarted()
        requireClient().command("set_property", "mute", muted)
        _state.update { it.copy(muted = muted) }
    }

    override suspend fun setSpeed(speed: Double) {
        ensureStarted()
        val adjusted = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        requireClient().command("set_property", "speed", adjusted)
        _state.update { it.copy(speed = adjusted) }
    }

    override suspend fun setPitch(pitch: Double) {
        this.pitch = pitch.coerceIn(MIN_PITCH, MAX_PITCH)
        applyAudioFilters()
        _state.update { it.copy(pitch = this.pitch) }
    }

    override suspend fun setEqualizer(settings: EqualizerSettings) {
        equalizer = settings
        applyAudioFilters()
    }

    override suspend fun setNormalization(enabled: Boolean) {
        normalizationEnabled = enabled
        applyAudioFilters()
    }

    override suspend fun release() {
        lifecycle.withLock {
            if (released) return
            released = true
            try {
                ipcClient?.command("quit")
            } catch (_: AudioError) {
            }
            teardown()
            _state.value = PlaybackState(
                volumePercent = config.volumePercent.coerceIn(MIN_VOLUME, MAX_VOLUME),
            )
        }
        scope.cancel()
    }

    private suspend fun applyAudioFilters() {
        ensureStarted()
        requireClient().command(
            "set_property",
            "af",
            MpvAudioFilters.build(equalizer, pitch, normalizationEnabled),
        )
    }

    private suspend fun ensureStarted() {
        if (process?.isAlive == true && ipcClient != null) return
        lifecycle.withLock {
            if (process?.isAlive == true && ipcClient != null) return
            check(!released) { "mpv player was already released" }
            startLocked()
        }
    }

    private suspend fun startLocked() {
        teardown()
        val mpvVersion = version ?: probeVersion().also { version = it }
        val socket = config.socketPath
        socket.parent?.let { directory ->
            Files.createDirectories(directory)
            FilePermissions.restrictToOwner(directory, isDirectory = true)
        }
        try {
            Files.deleteIfExists(socket)
        } catch (_: IOException) {
        }

        val launched = try {
            launcher.launch(playbackCommand(socket))
        } catch (_: IOException) {
            throw AudioError.MpvBinaryNotFound(listOf(config.executable))
        } catch (_: SecurityException) {
            throw AudioError.MpvBinaryNotFound(listOf(config.executable))
        }
        process = launched

        val client = ipcClientFactory(socket)
        ipcClient = client
        try {
            connectWithRetry(client)
        } catch (failure: Exception) {
            launched.destroy()
            process = null
            ipcClient = null
            throw failure
        }

        eventJob = scope.launch { client.events().collect { event -> onEvent(event) } }
        exitJob = scope.launch {
            val exitCode = try {
                launched.onExit().awaitExit()
            } catch (_: Exception) {
                return@launch
            }
            onProcessExited(exitCode)
        }

        observeProperties(client)
        applyConfiguredSettings(client)
    }

    private suspend fun connectWithRetry(client: MpvIpcClient) {
        val deadline = System.nanoTime() + config.connectTimeoutMs * NANOS_PER_MILLI
        while (true) {
            try {
                client.connect()
                return
            } catch (failure: AudioError) {
                if (System.nanoTime() > deadline) {
                    throw AudioError.IpcConnectionFailed(
                        "mpv IPC did not appear at ${config.socketPath}",
                        failure,
                    )
                }
                delay(CONNECT_RETRY_DELAY_MS)
            }
        }
    }

    private suspend fun observeProperties(client: MpvIpcClient) {
        for (observation in OBSERVED_PROPERTIES) {
            try {
                client.command("observe_property", observation.id, observation.name)
            } catch (_: AudioError) {
                // Older mpv builds may not expose every property; playback still works.
            }
        }
    }

    private suspend fun applyConfiguredSettings(client: MpvIpcClient) {
        if (config.volumePercent != DEFAULT_VOLUME) {
            client.command("set_property", "volume", config.volumePercent.coerceIn(MIN_VOLUME, MAX_VOLUME))
        }
        if (config.speed != DEFAULT_SPEED) {
            client.command("set_property", "speed", config.speed.coerceIn(MIN_SPEED, MAX_SPEED))
        }
    }

    private suspend fun probeVersion(): MpvVersion {
        val probe = try {
            launcher.launch(listOf(config.executable, VERSION_ARGUMENT))
        } catch (_: IOException) {
            throw AudioError.MpvBinaryNotFound(listOf(config.executable))
        } catch (_: SecurityException) {
            throw AudioError.MpvBinaryNotFound(listOf(config.executable))
        }
        try {
            val line = withTimeout(config.versionProbeTimeoutMs) {
                withContext(dispatcher) { probe.standardOutput.bufferedReader().readLine() }
            }
            if (line.isNullOrBlank()) throw AudioError.MpvBinaryNotFound(listOf(config.executable))
            return MpvVersion.parse(line)
                ?: throw AudioError.IpcConnectionFailed("cannot parse mpv version from '$line'")
        } finally {
            probe.destroy()
        }
    }

    private fun playbackCommand(socket: Path): List<String> = buildList {
        add(config.executable)
        addAll(PLAYBACK_FLAGS)
        add("--input-ipc-server=$socket")
        addAll(config.extraArguments)
    }

    private suspend fun teardown() {
        eventJob?.cancel()
        eventJob = null
        exitJob?.cancel()
        exitJob = null
        val client = ipcClient
        ipcClient = null
        try {
            client?.disconnect()
        } catch (_: Exception) {
        }
        process?.destroy()
        process = null
    }

    private fun requireClient(): MpvIpcClient =
        ipcClient ?: throw AudioError.IpcConnectionFailed("mpv IPC is not connected")

    private fun onProcessExited(exitCode: Int) {
        if (released || process?.isAlive == true) return
        _state.update { current ->
            if (current.status == PlaybackStatus.IDLE) {
                current
            } else {
                current.copy(status = PlaybackStatus.ERROR, error = AudioError.PlayerCrashed(exitCode))
            }
        }
    }

    private fun onEvent(event: MpvEvent) {
        _events.tryEmit(event)
        when (event) {
            is MpvEvent.FileLoaded -> _state.update { current ->
                current.copy(
                    status = if (current.status == PlaybackStatus.PAUSED) {
                        PlaybackStatus.PAUSED
                    } else {
                        PlaybackStatus.PLAYING
                    },
                    durationMs = event.durationMs.takeIf { it > 0 } ?: current.durationMs,
                    error = null,
                )
            }
            is MpvEvent.PausedChanged -> _state.update { current ->
                if (current.status == PlaybackStatus.IDLE) {
                    current
                } else {
                    current.copy(
                        status = if (event.paused) PlaybackStatus.PAUSED else PlaybackStatus.PLAYING,
                    )
                }
            }
            is MpvEvent.PlaybackRestart -> _state.update { it.copy(positionMs = event.positionMs) }
            is MpvEvent.EndFile -> _state.update { current ->
                when (event.reason) {
                    EndReason.EOF -> current.copy(
                        status = PlaybackStatus.ENDED,
                        positionMs = if (current.durationMs > 0) current.durationMs else current.positionMs,
                    )
                    EndReason.ERROR -> current.copy(status = PlaybackStatus.ERROR)
                    EndReason.STOP, EndReason.QUIT -> current.copy(
                        status = PlaybackStatus.IDLE,
                        positionMs = 0,
                        durationMs = 0,
                    )
                    else -> current
                }
            }
            is MpvEvent.ErrorMessage -> _state.update { it.copy(status = PlaybackStatus.ERROR) }
            is MpvEvent.PropertyChanged -> applyProperty(event.name, event.value)
        }
    }

    private fun applyProperty(name: String, value: Any?) {
        when (name) {
            "time-pos" -> (value as? Number)?.let { seconds ->
                _state.update { it.copy(positionMs = secondsToMillis(seconds.toDouble())) }
            }
            "duration" -> (value as? Number)?.let { seconds ->
                _state.update { it.copy(durationMs = secondsToMillis(seconds.toDouble())) }
            }
            "pause" -> (value as? Boolean)?.let { paused ->
                _state.update { current ->
                    if (current.status == PlaybackStatus.IDLE) {
                        current
                    } else {
                        current.copy(
                            status = if (paused) PlaybackStatus.PAUSED else PlaybackStatus.PLAYING,
                        )
                    }
                }
            }
            "eof-reached" -> if (value == true) {
                _state.update { current ->
                    current.copy(
                        status = PlaybackStatus.ENDED,
                        positionMs = if (current.durationMs > 0) current.durationMs else current.positionMs,
                    )
                }
            }
            "idle-active" -> if (value == true) {
                _state.update {
                    it.copy(status = PlaybackStatus.IDLE, positionMs = 0, durationMs = 0)
                }
            }
            "volume" -> (value as? Number)?.let { volume ->
                _state.update { it.copy(volumePercent = volume.toInt().coerceIn(MIN_VOLUME, MAX_VOLUME)) }
            }
        }
    }

    private fun secondsToMillis(seconds: Double): Long =
        if (seconds.isNaN() || seconds < 0) 0L else (seconds * 1_000.0).toLong()

    private suspend fun CompletableFuture<Int>.awaitExit(): Int = suspendCancellableCoroutine { continuation ->
        whenComplete { exitCode, failure ->
            if (failure != null) {
                continuation.resumeWithException(failure)
            } else {
                continuation.resume(requireNotNull(exitCode))
            }
        }
    }

    companion object {
        val PLAYBACK_FLAGS = listOf(
            "--no-video",
            "--idle=yes",
            "--cache=yes",
            "--cache-pause-initial=no",
            "--cache-secs=10",
            "--demuxer-lavf-probesize=32768",
            "--demuxer-lavf-analyzeduration=0.5",
            "--demuxer-max-bytes=64MiB",
            "--demuxer-readahead-secs=20",
            "--gapless-audio=yes",
            "--audio-display=no",
        )

        private const val VERSION_ARGUMENT = "--version"
        private const val SEEK_ABSOLUTE_EXACT = "absolute+exact"
        private const val CONNECT_RETRY_DELAY_MS = 25L
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val EVENT_REPLAY = 8
        private const val EVENT_BUFFER = 64
        private const val DEFAULT_VOLUME = 100
        private const val DEFAULT_SPEED = 1.0
        private const val MIN_VOLUME = 0
        private const val MAX_VOLUME = 100
        private const val MIN_SPEED = 0.25
        private const val MAX_SPEED = 4.0
        private const val MIN_PITCH = 0.5
        private const val MAX_PITCH = 2.0

        private val ACTIVE_STATUSES = setOf(
            PlaybackStatus.LOADING,
            PlaybackStatus.PLAYING,
            PlaybackStatus.PAUSED,
            PlaybackStatus.BUFFERING,
        )

        private val OBSERVED_PROPERTIES = listOf(
            PropertyObservation(1, "time-pos"),
            PropertyObservation(2, "duration"),
            PropertyObservation(3, "pause"),
            PropertyObservation(4, "eof-reached"),
            PropertyObservation(5, "idle-active"),
            PropertyObservation(6, "volume"),
        )
    }
}
