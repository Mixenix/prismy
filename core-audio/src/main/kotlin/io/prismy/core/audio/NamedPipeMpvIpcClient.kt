package io.prismy.core.audio

import io.prismy.core.platform.OperatingSystem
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
import java.io.RandomAccessFile
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred

/**
 * mpv JSON IPC over a Windows named pipe (`\\.\pipe\prismy-mpv-<id>`). The transport is a
 * RandomAccessFile opened for read/write; mpv may create the pipe a few milliseconds after
 * the process starts, so connect retries until [connectTimeoutMs].
 */
class NamedPipeMpvIpcClient(
    private val pipePath: Path,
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
    private var file: RandomAccessFile? = null
    private var readerJob: Job? = null
    @Volatile private var closed = false
    private val _events = MutableSharedFlow<MpvEvent>(16, 64, BufferOverflow.DROP_OLDEST)
    override fun events(): Flow<MpvEvent> = _events.asSharedFlow()

    override suspend fun connect() {
        lifecycle.withLock {
            if (closed) throw AudioError.IpcConnectionFailed("client is closed")
            if (file != null) return
            withContext(dispatcher) {
                val deadline = System.nanoTime() + connectTimeoutMs * 1_000_000
                var last: Exception? = null
                while (System.nanoTime() < deadline) {
                    try {
                        file = RandomAccessFile(pipePath.toString(), "rw")
                        break
                    } catch (failure: Exception) {
                        last = failure
                        Thread.sleep(10)
                    }
                }
                if (file == null) throw AudioError.IpcConnectionFailed("cannot open named pipe ${pipePath.fileName}", last)
            }
            readerJob = scope.launch { readLoop() }
        }
    }

    override suspend fun disconnect() {
        lifecycle.withLock {
            if (closed) return
            closed = true
            closeFile()
            readerJob?.cancelAndJoin()
            readerJob = null
            failPending("client disconnected")
        }
        scope.cancel()
    }

    override suspend fun command(vararg arguments: Any): Any? {
        if (arguments.isEmpty()) throw AudioError.CommandRejected("", "command must not be empty")
        if (closed) throw AudioError.IpcConnectionFailed("client is closed")
        if (file == null) throw AudioError.IpcConnectionFailed("not connected to mpv")
        val requestId = nextRequestId.incrementAndGet()
        val pendingResponse = Pending(arguments.first().toString(), CompletableDeferred())
        pending[requestId] = pendingResponse
        val payload = JsonObject(
            mapOf("command" to JsonArray(arguments.map(::encodeArgument)), "request_id" to JsonPrimitive(requestId)),
        )
        try {
            synchronized(writeLock) {
                file?.write((payload.toString() + "\n").toByteArray(Charsets.UTF_8))
            }
        } catch (failure: Exception) {
            pending.remove(requestId)
            throw AudioError.IpcConnectionFailed("failed to write mpv command", failure)
        }
        return try {
            decodeElement(withTimeout(commandTimeoutMs) { pendingResponse.response.await() })
        } catch (_: TimeoutCancellationException) {
            pending.remove(requestId)
            throw AudioError.IpcConnectionFailed("mpv did not answer within ${commandTimeoutMs}ms")
        }
    }

    private suspend fun readLoop() {
        try {
            while (currentCoroutineContext().isActive) {
                val line = file?.readLine() ?: break
                if (line.isNotBlank()) handleLine(line)
            }
        } catch (_: Exception) {
        } finally {
            failPending("mpv IPC connection closed")
            closeFile()
        }
    }

    private fun handleLine(line: String) {
        val message = runCatching { json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return
        val eventName = (message["event"] as? JsonPrimitive)?.contentOrNull
        if (eventName != null) emitEvent(eventName, message)
        val requestId = (message["request_id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: return
        val pendingMessage = pending.remove(requestId) ?: return
        if ((message["error"] as? JsonPrimitive)?.contentOrNull == "success") {
            pendingMessage.response.complete(message["data"])
        } else {
            pendingMessage.response.completeExceptionally(
                AudioError.CommandRejected(pendingMessage.command, (message["error"] as? JsonPrimitive)?.contentOrNull ?: "unknown"),
            )
        }
    }

    private fun emitEvent(name: String, message: JsonObject) {
        val event = when (name) {
            "file-loaded" -> MpvEvent.FileLoaded(secondsToMillis((message["duration"] as? JsonPrimitive)?.doubleOrNull))
            "end-file" -> MpvEvent.EndFile(endReason((message["reason"] as? JsonPrimitive)?.contentOrNull))
            "property-change" -> {
                val property = (message["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val value = decodeElement(message["data"])
                if (property == "pause" && value is Boolean) MpvEvent.PausedChanged(value)
                else MpvEvent.PropertyChanged(property, value)
            }
            "playback-restart" -> MpvEvent.PlaybackRestart(secondsToMillis((message["position"] as? JsonPrimitive)?.doubleOrNull))
            "pause" -> MpvEvent.PausedChanged(true)
            "unpause" -> MpvEvent.PausedChanged(false)
            "error" -> MpvEvent.ErrorMessage((message["error"] as? JsonPrimitive)?.contentOrNull ?: "mpv error")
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
        else -> throw IllegalArgumentException("unsupported mpv IPC argument type")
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

    private fun secondsToMillis(seconds: Double?): Long = if (seconds == null || seconds.isNaN()) 0L else (seconds * 1000).toLong()
    private fun endReason(reason: String?): EndReason = when (reason?.lowercase()) {
        "eof" -> EndReason.EOF
        "stop" -> EndReason.STOP
        "error" -> EndReason.ERROR
        "quit" -> EndReason.QUIT
        "redirect" -> EndReason.REDIRECT
        else -> EndReason.UNKNOWN
    }

    private fun failPending(reason: String) {
        pending.keys.toList().forEach { id ->
            pending.remove(id)?.response?.completeExceptionally(AudioError.IpcConnectionFailed(reason))
        }
    }

    private fun closeFile() {
        synchronized(writeLock) {
            try {
                file?.close()
            } catch (_: Exception) {
            }
            file = null
        }
    }

    companion object {
        fun pipePathFor(id: String): Path = Path.of("\\\\.\\pipe\\prismy-mpv-$id")

        fun forCurrentOs(path: Path, os: OperatingSystem = OperatingSystem.current()): MpvIpcClient =
            if (os == OperatingSystem.WINDOWS) NamedPipeMpvIpcClient(path) else UnixSocketMpvIpcClient(path)
    }
}
