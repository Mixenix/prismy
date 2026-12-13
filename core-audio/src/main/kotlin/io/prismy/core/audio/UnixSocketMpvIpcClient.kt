package io.prismy.core.audio

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.io.BufferedWriter
import java.io.IOException
import java.io.OutputStreamWriter
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred

/**
 * mpv JSON IPC over a UNIX domain socket. One request/response pair per `request_id`,
 * newline-delimited JSON, and a hot event stream decoded into [MpvEvent]s.
 */
class UnixSocketMpvIpcClient(
    private val socketPath: Path,
    private val connectTimeoutMs: Long = 2_000,
    private val commandTimeoutMs: Long = 2_000,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : MpvIpcClient {

    private class Pending(val command: String, val response: CompletableDeferred<JsonElement?>)

    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lifecycle = Mutex()
    private val writeLock = Any()
    private val nextRequestId = AtomicLong(0)
    private val pending = ConcurrentHashMap<Long, Pending>()

    private var channel: SocketChannel? = null
    private var writer: BufferedWriter? = null
    private var readerJob: Job? = null

    @Volatile
    private var closed = false

    private val _events = MutableSharedFlow<MpvEvent>(
        replay = EVENT_REPLAY,
        extraBufferCapacity = EVENT_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    override fun events(): Flow<MpvEvent> = _events.asSharedFlow()

    override suspend fun connect() {
        lifecycle.withLock {
            if (closed) throw AudioError.IpcConnectionFailed("client is closed")
            if (channel?.isOpen == true) return
            withContext(dispatcher) {
                val address = UnixDomainSocketAddress.of(socketPath)
                val opened = try {
                    SocketChannel.open(StandardProtocolFamily.UNIX).apply {
                        connectWithinDeadline(address)
                    }
                } catch (failure: IOException) {
                    throw AudioError.IpcConnectionFailed("cannot open ${socketPath.fileName}", failure)
                } catch (failure: UnsupportedOperationException) {
                    throw AudioError.IpcConnectionFailed("UNIX domain sockets are not supported", failure)
                }
                channel = opened
                writer = OutputStreamWriter(Channels.newOutputStream(opened), StandardCharsets.UTF_8).buffered()
            }
            readerJob = scope.launch { readLoop() }
        }
    }

    override suspend fun disconnect() {
        lifecycle.withLock {
            if (closed) return
            closed = true
            closeTransport()
            readerJob?.cancelAndJoin()
            readerJob = null
            failPending("client disconnected")
        }
        scope.cancel()
    }

    override suspend fun command(vararg arguments: Any): Any? {
        if (arguments.isEmpty()) throw AudioError.CommandRejected("", "command must not be empty")
        if (closed) throw AudioError.IpcConnectionFailed("client is closed")
        val currentChannel = channel
        if (currentChannel == null || !currentChannel.isOpen) {
            throw AudioError.IpcConnectionFailed("not connected to mpv")
        }
        val commandName = arguments.first().toString()
        val requestId = nextRequestId.incrementAndGet()
        val pendingResponse = Pending(commandName, CompletableDeferred())
        pending[requestId] = pendingResponse
        val payload = JsonObject(
            mapOf(
                "command" to JsonArray(arguments.map(::encodeArgument)),
                "request_id" to JsonPrimitive(requestId),
            ),
        )
        try {
            synchronized(writeLock) {
                val sink = writer ?: throw IOException("connection closed")
                sink.write(payload.toString())
                sink.newLine()
                sink.flush()
            }
        } catch (failure: IOException) {
            pending.remove(requestId)
            throw AudioError.IpcConnectionFailed("failed to write '$commandName' command", failure)
        }
        return try {
            val response = withTimeout(commandTimeoutMs) { pendingResponse.response.await() }
            decodeElement(response)
        } catch (_: TimeoutCancellationException) {
            pending.remove(requestId)
            throw AudioError.IpcConnectionFailed(
                "mpv did not answer '$commandName' within ${commandTimeoutMs}ms",
            )
        }
    }

    private suspend fun readLoop() {
        val reader = try {
            val current = channel ?: return
            Channels.newInputStream(current).bufferedReader(StandardCharsets.UTF_8)
        } catch (_: IOException) {
            return
        }
        try {
            while (currentCoroutineContext().isActive) {
                val line = reader.readLine() ?: break
                if (line.isNotBlank()) handleLine(line)
            }
        } catch (_: IOException) {
        } finally {
            failPending("mpv IPC connection closed")
            closeTransport()
        }
    }

    private fun handleLine(line: String) {
        val element = try {
            json.parseToJsonElement(line)
        } catch (_: Exception) {
            return
        }
        val message = element as? JsonObject ?: return
        val eventName = (message["event"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content
        if (eventName != null) emitEvent(eventName, message)
        val requestId = (message["request_id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: return
        val response = pending.remove(requestId) ?: return
        val error = (message["error"] as? JsonPrimitive)?.contentOrNull
        if (error != null && error != "success") {
            response.response.completeExceptionally(AudioError.CommandRejected(response.command, error))
        } else {
            response.response.complete(message["data"])
        }
    }

    private fun emitEvent(name: String, message: JsonObject) {
        val event = when (name) {
            "file-loaded" -> MpvEvent.FileLoaded(
                durationMs = secondsToMillis((message["duration"] as? JsonPrimitive)?.doubleOrNull),
            )
            "end-file" -> MpvEvent.EndFile(
                reason = endReason((message["reason"] as? JsonPrimitive)?.contentOrNull),
            )
            "property-change" -> {
                val property = (message["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val value = decodeElement(message["data"])
                if (property == "pause" && value is Boolean) {
                    MpvEvent.PausedChanged(value)
                } else {
                    MpvEvent.PropertyChanged(property, value)
                }
            }
            "playback-restart" -> MpvEvent.PlaybackRestart(
                positionMs = secondsToMillis((message["position"] as? JsonPrimitive)?.doubleOrNull),
            )
            "pause" -> MpvEvent.PausedChanged(true)
            "unpause" -> MpvEvent.PausedChanged(false)
            "error" -> MpvEvent.ErrorMessage(
                (message["error"] as? JsonPrimitive)?.contentOrNull ?: "mpv error",
            )
            else -> return
        }
        _events.tryEmit(event)
    }

    private fun encodeArgument(value: Any): JsonElement = when (value) {
        is JsonElement -> value
        is Boolean -> JsonPrimitive(value)
        is Int, is Long, is Short, is Byte -> JsonPrimitive((value as Number).toLong())
        is Float -> JsonPrimitive(value.toDouble())
        is Double -> JsonPrimitive(value)
        is String -> JsonPrimitive(value)
        else -> throw IllegalArgumentException(
            "unsupported mpv IPC argument type: ${value::class.simpleName}",
        )
    }

    private fun decodeElement(element: JsonElement?): Any? = when (element) {
        null, JsonNull -> null
        is JsonPrimitive -> when {
            element.isString -> element.content
            element.contentOrNull == "true" -> true
            element.contentOrNull == "false" -> false
            element.longOrNull != null -> element.longOrNull
            element.doubleOrNull != null -> element.doubleOrNull
            else -> element.content
        }
        is JsonObject -> element.mapValues { (_, value) -> decodeElement(value) }
        is JsonArray -> element.map(::decodeElement)
    }

    private fun secondsToMillis(seconds: Double?): Long =
        if (seconds == null || seconds.isNaN()) 0L else (seconds * 1_000.0).toLong()

    private fun endReason(reason: String?): EndReason = when (reason?.lowercase()) {
        "eof" -> EndReason.EOF
        "stop" -> EndReason.STOP
        "error" -> EndReason.ERROR
        "quit" -> EndReason.QUIT
        "redirect" -> EndReason.REDIRECT
        else -> EndReason.UNKNOWN
    }

    private fun failPending(reason: String) {
        val snapshot = pending.keys.toList()
        for (id in snapshot) {
            pending.remove(id)?.response?.completeExceptionally(AudioError.IpcConnectionFailed(reason))
        }
    }

    private fun closeTransport() {
        synchronized(writeLock) {
            try {
                writer?.close()
            } catch (_: IOException) {
            }
            writer = null
            try {
                channel?.close()
            } catch (_: IOException) {
            }
            channel = null
        }
    }

    private fun SocketChannel.connectWithinDeadline(address: UnixDomainSocketAddress) {
        configureBlocking(false)
        try {
            if (!connect(address)) {
                val deadline = System.nanoTime() + connectTimeoutMs * NANOS_PER_MILLI
                while (!finishConnect()) {
                    if (System.nanoTime() > deadline) {
                        throw IOException("connect timed out after ${connectTimeoutMs}ms")
                    }
                    Thread.sleep(CONNECT_POLL_MS)
                }
            }
        } finally {
            configureBlocking(true)
        }
    }

    private companion object {
        const val EVENT_REPLAY = 16
        const val EVENT_BUFFER = 64
        const val CONNECT_POLL_MS = 5L
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
