package io.prismy.core.audio

import io.prismy.core.music.AudioQuality
import io.prismy.core.music.ResolvedStream
import io.prismy.core.music.StreamResolver
import io.prismy.core.music.StreamSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.BufferedWriter
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStreamWriter
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

internal fun awaitUntil(timeoutMs: Long = 5_000, intervalMs: Long = 25, condition: () -> Boolean) {
    val deadline = System.nanoTime() + timeoutMs * 1_000_000
    while (System.nanoTime() < deadline) {
        if (condition()) return
        Thread.sleep(intervalMs)
    }
    throw AssertionError("condition was not met within ${timeoutMs}ms")
}

internal fun readResource(path: String): String {
    val resource = Thread.currentThread().contextClassLoader?.getResourceAsStream(path)
        ?: ClassLoader.getSystemResourceAsStream(path)
    return resource?.bufferedReader()?.use { it.readText() }
        ?: error("missing test resource $path")
}

internal fun readResourceLines(path: String): List<String> =
    readResource(path).lineSequence().filter(String::isNotBlank).toList()

internal fun supportsUnixDomainSockets(): Boolean = runCatching {
    val directory = Files.createTempDirectory("prismy-unix-probe")
    val path = directory.resolve("probe.sock")
    val channel = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
    try {
        channel.bind(UnixDomainSocketAddress.of(path))
        true
    } finally {
        channel.close()
        Files.deleteIfExists(path)
        Files.deleteIfExists(directory)
    }
}.getOrDefault(false)

internal fun syntheticStream(
    videoId: String,
    url: String = "https://synthetic.invalid/audio/$videoId",
    mimeType: String = "audio/webm",
    contentLengthBytes: Long? = null,
    expiresAt: Instant = Instant.now().plusSeconds(3_600),
): ResolvedStream = ResolvedStream(
    videoId = videoId,
    url = url,
    expiresAt = expiresAt,
    mimeType = mimeType,
    codec = "opus",
    bitrateKbps = 128,
    contentLengthBytes = contentLengthBytes,
    itag = 251,
    source = StreamSource.INNERTUBE_ANDROID_MUSIC,
)

internal class FakeStreamResolver(
    private val mimeType: String = "audio/webm",
    private val contentLengthBytes: Long? = null,
    private val expiresAt: Instant = Instant.now().plusSeconds(3_600),
    private val urlProvider: (String) -> String = { videoId -> "https://synthetic.invalid/audio/$videoId" },
    var failure: (() -> Exception?)? = null,
) : StreamResolver {

    val resolvedVideoIds = CopyOnWriteArrayList<String>()
    val resolvedQualities = CopyOnWriteArrayList<AudioQuality>()
    val resolveCount: Int get() = resolvedVideoIds.size

    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream {
        resolvedVideoIds += videoId
        resolvedQualities += quality
        failure?.invoke()?.let { throw it }
        return syntheticStream(
            videoId = videoId,
            url = urlProvider(videoId),
            mimeType = mimeType,
            contentLengthBytes = contentLengthBytes,
            expiresAt = expiresAt,
        )
    }
}

internal class FakeLocalStreamServer : LocalStreamServer {

    val startCount = AtomicInteger()
    val stopCount = AtomicInteger()
    val urlRequests = CopyOnWriteArrayList<Pair<String, String>>()
    var port: Int = 45_678

    override suspend fun start(): Int {
        startCount.incrementAndGet()
        return port
    }

    override suspend fun stop() {
        stopCount.incrementAndGet()
    }

    override fun urlFor(videoId: String, fileExtension: String): String {
        urlRequests += videoId to fileExtension
        return "http://127.0.0.1:$port/stream/$videoId?ext=$fileExtension"
    }
}

internal class FakeAudioPlayer : AudioPlayer {

    private val mutableState = MutableStateFlow(PlaybackState())
    override val state: StateFlow<PlaybackState> = mutableState

    val loadedUrls = CopyOnWriteArrayList<Pair<String, Long>>()
    val calls = CopyOnWriteArrayList<String>()
    var loadFailure: Exception? = null

    override suspend fun load(streamUrl: String, startAtMs: Long) {
        loadFailure?.let { throw it }
        loadedUrls += streamUrl to startAtMs
        calls += "load"
        mutableState.value = mutableState.value.copy(
            status = PlaybackStatus.PLAYING,
            positionMs = startAtMs,
        )
    }

    override suspend fun play() {
        calls += "play"
        mutableState.value = mutableState.value.copy(status = PlaybackStatus.PLAYING)
    }

    override suspend fun pause() {
        calls += "pause"
        mutableState.value = mutableState.value.copy(status = PlaybackStatus.PAUSED)
    }

    override suspend fun togglePause() {
        calls += "togglePause"
        mutableState.value = mutableState.value.copy(
            status = if (mutableState.value.status == PlaybackStatus.PAUSED) {
                PlaybackStatus.PLAYING
            } else {
                PlaybackStatus.PAUSED
            },
        )
    }

    override suspend fun stop() {
        calls += "stop"
        mutableState.value = mutableState.value.copy(
            status = PlaybackStatus.IDLE,
            positionMs = 0,
            durationMs = 0,
        )
    }

    override suspend fun seekTo(positionMs: Long) {
        calls += "seek:$positionMs"
        mutableState.value = mutableState.value.copy(positionMs = positionMs)
    }

    override suspend fun setVolume(percent: Int) {
        calls += "volume:$percent"
        mutableState.value = mutableState.value.copy(volumePercent = percent)
    }

    override suspend fun setMuted(muted: Boolean) {
        calls += "mute:$muted"
        mutableState.value = mutableState.value.copy(muted = muted)
    }

    override suspend fun setSpeed(speed: Double) {
        calls += "speed:$speed"
        mutableState.value = mutableState.value.copy(speed = speed)
    }

    override suspend fun setPitch(pitch: Double) {
        calls += "pitch:$pitch"
        mutableState.value = mutableState.value.copy(pitch = pitch)
    }

    override suspend fun setEqualizer(settings: EqualizerSettings) {
        calls += "equalizer"
    }

    override suspend fun setNormalization(enabled: Boolean) {
        calls += "normalization:$enabled"
    }

    override suspend fun release() {
        calls += "release"
    }

    fun setPosition(ms: Long) {
        mutableState.value = mutableState.value.copy(positionMs = ms)
    }

    fun setStatus(status: PlaybackStatus) {
        mutableState.value = mutableState.value.copy(status = status)
    }
}

internal class RecordingStreamCachePort : StreamCachePort {

    data class Completion(
        val videoId: String,
        val extension: String,
        val sizeBytes: Long,
        val file: Path,
        val content: ByteArray,
    )

    val completions = CopyOnWriteArrayList<Completion>()
    val cachedFiles = ConcurrentHashMap<String, Path>()

    override fun onCompleted(videoId: String, extension: String, sizeBytes: Long, file: Path) {
        completions += Completion(
            videoId = videoId,
            extension = extension,
            sizeBytes = sizeBytes,
            file = file,
            content = runCatching { Files.readAllBytes(file) }.getOrDefault(ByteArray(0)),
        )
    }

    override fun cachedFile(videoId: String): Path? = cachedFiles[videoId]
}

internal class FakeMpvIpcClient : MpvIpcClient {

    private val eventFlow = MutableSharedFlow<MpvEvent>(extraBufferCapacity = 64)

    val commands = CopyOnWriteArrayList<List<Any>>()
    var onCommand: (List<Any>) -> Any? = { null }
    var commandFailure: AudioError? = null

    var connectFailures: Int = 0

    @Volatile
    var connected: Boolean = false
        private set

    var connectCount = 0
    var disconnectCount = 0

    override suspend fun connect() {
        connectCount++
        if (connectFailures > 0) {
            connectFailures--
            throw AudioError.IpcConnectionFailed("ipc is not ready yet")
        }
        connected = true
    }

    override suspend fun disconnect() {
        if (connected) {
            connected = false
            disconnectCount++
        }
    }

    override suspend fun command(vararg arguments: Any): Any? {
        val command = arguments.toList()
        commands += command
        commandFailure?.let { throw it }
        return onCommand(command)
    }

    override fun events(): Flow<MpvEvent> = eventFlow

    suspend fun emit(event: MpvEvent) {
        eventFlow.emit(event)
    }

    fun commandsNamed(name: String): List<List<Any>> = commands.filter { it.firstOrNull() == name }
}

internal class FakeMpvProcess(
    private val versionOutput: String = "mpv v0.38.0 Copyright © 2000-2024 mpv/MPlayer/mplayer2 projects",
) : MpvProcess {

    private val exit = CompletableFuture<Int>()

    @Volatile
    private var alive = true

    override val isAlive: Boolean get() = alive

    override val standardOutput: InputStream
        get() = ByteArrayInputStream((versionOutput + "\n").toByteArray())

    override fun onExit(): CompletableFuture<Int> = exit

    override fun destroy() {
        alive = false
        exit.complete(0)
    }

    fun crash(exitCode: Int = 1) {
        alive = false
        exit.complete(exitCode)
    }
}

internal class FakeMpvProcessLauncher(
    private val versionOutput: String = "mpv v0.38.0 Copyright © 2000-2024 mpv/MPlayer/mplayer2 projects",
) : MpvProcessLauncher {

    val launchedCommands = CopyOnWriteArrayList<List<String>>()
    val processes = CopyOnWriteArrayList<FakeMpvProcess>()

    override fun launch(command: List<String>): MpvProcess {
        launchedCommands += command
        val process = FakeMpvProcess(versionOutput)
        processes += process
        return process
    }

    val playbackCommand: List<String>
        get() = launchedCommands.first { !it.contains("--version") }

    val playbackProcess: FakeMpvProcess
        get() = processes[launchedCommands.indexOfFirst { !it.contains("--version") }]
}

/**
 * Minimal mpv JSON IPC server over a real UNIX socket. Every received line is parsed and handed
 * to [responder]; returned lines are written back to the same connection.
 */
internal class MockMpvUnixSocketServer(private val socketPath: Path) : AutoCloseable {

    private val json = Json
    private val serverChannel = ServerSocketChannel.open(StandardProtocolFamily.UNIX).apply {
        bind(UnixDomainSocketAddress.of(socketPath))
    }
    private val connections = CopyOnWriteArrayList<SocketChannel>()

    @Volatile
    private var running = true

    val receivedLines = CopyOnWriteArrayList<String>()
    val receivedMessages = CopyOnWriteArrayList<JsonObject>()

    var greeting: List<String> = emptyList()

    var responder: (JsonObject) -> List<String> = { emptyList() }

    val connectionCount: Int get() = connections.size

    private val acceptThread = Thread({ acceptLoop() }, "mock-mpv-ipc-accept").apply {
        isDaemon = true
        start()
    }

    fun awaitConnection(timeoutMs: Long = 3_000) {
        awaitUntil(timeoutMs) { connections.isNotEmpty() }
    }

    fun awaitReceivedLineCount(count: Int, timeoutMs: Long = 3_000) {
        awaitUntil(timeoutMs) { receivedLines.size >= count }
    }

    private fun acceptLoop() {
        while (running) {
            val channel = try {
                serverChannel.accept()
            } catch (_: Exception) {
                return
            }
            connections += channel
            Thread({ serve(channel) }, "mock-mpv-ipc-connection").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun serve(channel: SocketChannel) {
        val reader = Channels.newInputStream(channel).bufferedReader(StandardCharsets.UTF_8)
        val writer = BufferedWriter(OutputStreamWriter(Channels.newOutputStream(channel), StandardCharsets.UTF_8))
        try {
            greeting.forEach { line ->
                writer.write(line)
                writer.newLine()
            }
            writer.flush()
            while (true) {
                val line = reader.readLine() ?: break
                receivedLines += line
                val message = json.parseToJsonElement(line) as? JsonObject ?: continue
                receivedMessages += message
                responder(message).forEach { reply ->
                    writer.write(reply)
                    writer.newLine()
                }
                writer.flush()
            }
        } catch (_: IOException) {
        }
    }

    override fun close() {
        running = false
        try {
            serverChannel.close()
        } catch (_: IOException) {
        }
        connections.forEach { channel ->
            try {
                channel.close()
            } catch (_: IOException) {
            }
        }
        try {
            Files.deleteIfExists(socketPath)
        } catch (_: IOException) {
        }
    }
}
