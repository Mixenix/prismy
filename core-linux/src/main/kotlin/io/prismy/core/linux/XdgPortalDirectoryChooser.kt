package io.prismy.core.linux

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.DBusSigHandler
import org.freedesktop.dbus.matchrules.DBusMatchRule
import org.freedesktop.dbus.matchrules.DBusMatchRuleBuilder
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.messages.constants.MessageTypes
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.types.Variant
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Duration
import kotlin.random.Random

internal class XdgPortalDirectoryChooser(
    private val timeout: Duration = DEFAULT_TIMEOUT,
    private val connectionFactory: () -> DBusConnection = {
        DBusConnectionBuilder.forSessionBus().withShared(false).build()
    },
) : PortalDirectoryChooser {

    override suspend fun pick(title: String, initialDirectory: Path?): DirectoryAttempt =
        withContext(Dispatchers.IO) {
            val connection = try {
                connectionFactory()
            } catch (_: Exception) {
                return@withContext DirectoryAttempt.Unavailable
            }
            try {
                requestDirectory(connection, title, initialDirectory)
            } catch (_: Exception) {
                DirectoryAttempt.Unavailable
            } finally {
                ignoreFailure { connection.disconnect() }
            }
        }

    private suspend fun requestDirectory(
        connection: DBusConnection,
        title: String,
        initialDirectory: Path?,
    ): DirectoryAttempt {
        val token = randomToken()
        val expectedPath = expectedRequestPath(connection.uniqueName, token)
        val response = CompletableDeferred<PortalResponse>()
        val subscriptions = mutableListOf<Pair<DBusMatchRule, DBusSigHandler<DBusSignal>>>()

        fun subscribe(path: String) {
            val rule = DBusMatchRuleBuilder.create()
                .withType(MessageTypes.SIGNAL)
                .withPath(path)
                .withInterface(PORTAL_REQUEST_INTERFACE)
                .withMember("Response")
                .build()
            val handler = DBusSigHandler<DBusSignal> { signal ->
                parseResponse(signal)?.let { response.complete(it) }
            }
            connection.addGenericSigHandler(rule, handler)
            subscriptions += rule to handler
        }

        try {
            subscribe(expectedPath)
            val fileChooser = connection.getRemoteObject(
                PORTAL_BUS_NAME,
                PORTAL_OBJECT_PATH,
                PortalFileChooserInterface::class.java,
            )
            val handlePath = fileChooser.OpenFile("", title, openFileOptions(token, initialDirectory)).path
            if (handlePath != expectedPath) subscribe(handlePath)

            val result = withTimeoutOrNull(timeout.toMillis()) { response.await() }
            if (result == null) {
                closeRequest(connection, handlePath)
                return DirectoryAttempt.Cancelled
            }
            return result.toAttempt()
        } finally {
            subscriptions.forEach { (rule, handler) ->
                ignoreFailure { connection.removeGenericSigHandler(rule, handler) }
            }
        }
    }

    private fun closeRequest(connection: DBusConnection, handlePath: String) {
        ignoreFailure {
            val request = connection.getRemoteObject(
                PORTAL_BUS_NAME,
                handlePath,
                PortalRequestInterface::class.java,
            )
            request.Close()
        }
    }

    private fun parseResponse(signal: DBusSignal): PortalResponse? {
        val parameters = try {
            signal.parameters
        } catch (_: Exception) {
            return null
        }
        val code = (parameters.getOrNull(0) as? Number)?.toInt() ?: return null
        val results = parameters.getOrNull(1) as? Map<*, *> ?: emptyMap<Any?, Any?>()
        return PortalResponse(code, results)
    }

    private fun PortalResponse.toAttempt(): DirectoryAttempt = when (code) {
        0 -> {
            val uri = rawValue(resultFor("uris")) as? List<*>
            val path = (uri?.firstOrNull() as? String)?.let(::pathFromUri)
            if (path != null) DirectoryAttempt.Picked(path) else DirectoryAttempt.Cancelled
        }
        1 -> DirectoryAttempt.Cancelled
        else -> DirectoryAttempt.Unavailable
    }

    private fun PortalResponse.resultFor(key: String): Any? =
        results.entries.firstOrNull { (name, _) -> name as? String == key }?.value

    private fun rawValue(value: Any?): Any? = (value as? Variant<*>)?.value ?: value

    private fun pathFromUri(uri: String): Path? = runCatching {
        val parsed = URI(uri)
        if (parsed.scheme != "file") null else Paths.get(parsed)
    }.getOrNull()

    private fun openFileOptions(token: String, initialDirectory: Path?): Map<String, Variant<*>> = buildMap {
        put("handle_token", Variant(token))
        put("multiple", Variant(false))
        put("directory", Variant(true))
        put("modal", Variant(true))
        put("accept_label", Variant("Select"))
        initialDirectory?.let {
            put("current_folder", Variant(it.toString().toByteArray(Charsets.UTF_8) + byteArrayOf(0), "ay"))
        }
    }

    private fun expectedRequestPath(uniqueName: String?, token: String): String {
        val sender = (uniqueName ?: "")
            .removePrefix(":")
            .map { if (it.isLetterOrDigit()) it else '_' }
            .joinToString(separator = "")
            .ifEmpty { "unknown" }
        return "$PORTAL_REQUEST_ROOT/$sender/$token"
    }

    private fun randomToken(): String = buildString {
        repeat(TOKEN_LENGTH) { append(TOKEN_ALPHABET[Random.nextInt(TOKEN_ALPHABET.length)]) }
    }

    data class PortalResponse(val code: Int, val results: Map<*, *>)

    companion object {
        const val PORTAL_BUS_NAME = "org.freedesktop.portal.Desktop"
        const val PORTAL_OBJECT_PATH = "/org/freedesktop/portal/desktop"
        const val PORTAL_REQUEST_INTERFACE = "org.freedesktop.portal.Request"
        const val PORTAL_REQUEST_ROOT = "/org/freedesktop/portal/desktop/request"

        val DEFAULT_TIMEOUT: Duration = Duration.ofMinutes(2)

        private const val TOKEN_LENGTH = 16
        private const val TOKEN_ALPHABET = "0123456789abcdef"

        fun fromEnvironment(
            environment: Map<String, String> = System.getenv(),
            timeout: Duration = DEFAULT_TIMEOUT,
        ): XdgPortalDirectoryChooser? =
            if (sessionBusConfigured(environment)) XdgPortalDirectoryChooser(timeout) else null
    }
}

private inline fun ignoreFailure(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
    }
}

@DBusInterfaceName("org.freedesktop.portal.FileChooser")
internal interface PortalFileChooserInterface : DBusInterface {
    fun OpenFile(parentWindow: String, title: String, options: Map<String, Variant<*>>): DBusPath
}

@DBusInterfaceName("org.freedesktop.portal.Request")
internal interface PortalRequestInterface : DBusInterface {
    fun Close()
}

internal fun sessionBusConfigured(environment: Map<String, String> = System.getenv()): Boolean {
    environment["DBUS_SESSION_BUS_ADDRESS"]?.isNotBlank()?.let { if (it) return true }
    val runtimeDirectory = environment["XDG_RUNTIME_DIR"] ?: return false
    return Files.exists(Path.of(runtimeDirectory, "bus"))
}
