package io.prismy.core.audio

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assumptions
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class UnixSocketMpvIpcClientTest {

    private lateinit var tempDirectory: Path
    private lateinit var socketPath: Path
    private var server: MockMpvUnixSocketServer? = null
    private var client: UnixSocketMpvIpcClient? = null

    @BeforeTest
    fun setUp() {
        Assumptions.assumeTrue(supportsUnixDomainSockets(), "UNIX domain sockets are unavailable")
        tempDirectory = Files.createTempDirectory("prismy-mpv-ipc")
        socketPath = tempDirectory.resolve("mpv.sock")
    }

    @AfterTest
    fun tearDown() {
        client?.let { active -> runBlocking { runCatching { active.disconnect() } } }
        server?.close()
        tempDirectory.toFile().deleteRecursively()
    }

    private fun startServer(
        greeting: List<String> = emptyList(),
        responder: (JsonObject) -> List<String> = { emptyList() },
    ): MockMpvUnixSocketServer {
        val created = MockMpvUnixSocketServer(socketPath)
        created.greeting = greeting
        created.responder = responder
        server = created
        return created
    }

    private fun connectClient(commandTimeoutMs: Long = 2_000): UnixSocketMpvIpcClient {
        val created = UnixSocketMpvIpcClient(socketPath, commandTimeoutMs = commandTimeoutMs)
        client = created
        return created
    }

    private fun success(requestId: String, data: String): String =
        """{"request_id":$requestId,"error":"success","data":$data}"""

    @Test
    fun `connect and correlated command return the response data`() = runBlocking {
        startServer { message ->
            val requestId = (message["request_id"] as JsonPrimitive).content
            listOf(success(requestId, "42"))
        }
        val client = connectClient()

        client.connect()

        assertEquals(42L, client.command("get_property", "duration"))
    }

    @Test
    fun `command arguments are encoded as newline delimited JSON with request ids`() = runBlocking {
        val server = startServer { message ->
            val requestId = (message["request_id"] as JsonPrimitive).content
            listOf(success(requestId, "\"ok\""))
        }
        val client = connectClient()

        client.connect()
        client.command("loadfile", "http://127.0.0.1/stream/a", "replace", -1)

        server.awaitReceivedLineCount(1)
        val message = server.receivedMessages.first()
        val requestId = (message["request_id"] as JsonPrimitive).content
        assertTrue(requestId.toLong() > 0)
        assertEquals(
            """["loadfile","http://127.0.0.1/stream/a","replace",-1]""",
            message["command"].toString(),
        )
    }

    @Test
    fun `error response is rejected with the command name`() = runBlocking {
        startServer { message ->
            val requestId = (message["request_id"] as JsonPrimitive).content
            listOf("""{"request_id":$requestId,"error":"property unavailable"}""")
        }
        val client = connectClient()
        client.connect()

        val failure = assertFailsWith<AudioError.CommandRejected> {
            client.command("get_property", "duration")
        }

        assertEquals("get_property", failure.command)
        assertEquals("property unavailable", failure.reason)
    }

    @Test
    fun `out of order responses are correlated by request id`() = runBlocking {
        val waiting = mutableListOf<JsonObject>()
        startServer { message ->
            synchronized(waiting) {
                waiting += message
                if (waiting.size < 2) {
                    emptyList()
                } else {
                    val (first, second) = waiting
                    listOf(
                        success((second["request_id"] as JsonPrimitive).content, "\"second\""),
                        success((first["request_id"] as JsonPrimitive).content, "\"first\""),
                    )
                }
            }
        }
        val client = connectClient()
        client.connect()

        val first = async { client.command("get_property", "duration") }
        val second = async { client.command("get_property", "volume") }

        assertEquals("first", first.await())
        assertEquals("second", second.await())
    }

    @Test
    fun `command times out when mpv does not answer`() {
        runBlocking {
            startServer { emptyList() }
            val client = connectClient(commandTimeoutMs = 150)
            client.connect()

            assertFailsWith<AudioError.IpcConnectionFailed> {
                client.command("get_property", "duration")
            }
        }
    }

    @Test
    fun `mpv events are decoded from the socket stream`() = runBlocking {
        startServer(greeting = readResourceLines("mpv/ipc-session.jsonl"))
        val client = connectClient()
        client.connect()

        val events = withTimeout(3_000) { client.events().take(8).toList() }

        assertEquals(
            listOf(
                MpvEvent.FileLoaded(durationMs = 0),
                MpvEvent.PropertyChanged("duration", 213.44),
                MpvEvent.PropertyChanged("time-pos", 0.0),
                MpvEvent.PausedChanged(false),
                MpvEvent.PropertyChanged("eof-reached", false),
                MpvEvent.PropertyChanged("volume", 100.0),
                MpvEvent.PlaybackRestart(positionMs = 0),
                MpvEvent.EndFile(EndReason.EOF),
            ),
            events,
        )
    }

    @Test
    fun `end file error reason is mapped`() = runBlocking {
        startServer(greeting = listOf("""{"event":"end-file","reason":"error"}"""))
        val client = connectClient()
        client.connect()

        val events = withTimeout(3_000) { client.events().take(1).toList() }

        assertEquals(listOf(MpvEvent.EndFile(EndReason.ERROR)), events)
    }

    @Test
    fun `disconnect is idempotent and commands fail afterwards`() {
        runBlocking {
            startServer { message ->
                val requestId = (message["request_id"] as JsonPrimitive).content
                listOf(success(requestId, "null"))
            }
            val client = connectClient()
            client.connect()

            client.disconnect()
            client.disconnect()

            assertFailsWith<AudioError.IpcConnectionFailed> {
                client.command("get_property", "duration")
            }
        }
    }

    @Test
    fun `connect fails when the socket does not exist`() = runBlocking {
        val client = connectClient()
        socketPath.parent.toFile().deleteRecursively()

        val failure = assertFailsWith<AudioError.IpcConnectionFailed> { client.connect() }
        assertTrue(failure.reason.contains("mpv.sock"))
    }
}
