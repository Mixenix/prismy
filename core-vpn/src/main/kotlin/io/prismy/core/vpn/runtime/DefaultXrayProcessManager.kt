package io.prismy.core.vpn.runtime

import io.prismy.core.vpn.GeoAsset
import io.prismy.core.vpn.NormalizedXrayConfig
import io.prismy.core.vpn.ProxyEndpoint
import io.prismy.core.vpn.VpnError
import io.prismy.core.vpn.XrayInstallation
import io.prismy.core.vpn.XrayProcessManager
import io.prismy.core.vpn.XrayProcessState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.TimeUnit

class DefaultXrayProcessManager(
    private val installation: XrayInstallation,
    private val runtimeDirectory: Path = defaultRuntimeDirectory(),
    private val readinessTimeoutMs: Long = 5_000,
    private val stopTimeoutMs: Long = 3_000,
    private val installShutdownHook: Boolean = true,
) : XrayProcessManager, AutoCloseable {

    private val mutex = Mutex()
    private val _state = MutableStateFlow(XrayProcessState())
    override val state: StateFlow<XrayProcessState> = _state.asStateFlow()

    private var process: Process? = null
    private var configFile: Path? = null

    init {
        if (installShutdownHook) {
            try {
                Runtime.getRuntime().addShutdownHook(Thread({ stopBlocking() }, "prismy-xray-shutdown"))
            } catch (_: IllegalStateException) {
                // JVM is already shutting down
            }
        }
    }

    override suspend fun start(config: NormalizedXrayConfig): ProxyEndpoint =
        mutex.withLock {
            stopBlocking()
            startInternal(config)
        }

    override suspend fun stop() {
        mutex.withLock { stopBlocking() }
    }

    override suspend fun restart(config: NormalizedXrayConfig): ProxyEndpoint =
        mutex.withLock {
            stopBlocking()
            startInternal(config)
        }

    private suspend fun startInternal(config: NormalizedXrayConfig): ProxyEndpoint {
        if (!Files.isExecutable(installation.binary)) {
            throw VpnError.XrayBinaryNotFound(listOf(installation.binary.toString()))
        }
        requireSupportedVersion()
        if (config.requiresGeoAssets) {
            val missing = installation.missingAssets(setOf(GeoAsset.GEOIP, GeoAsset.GEOSITE))
            if (missing.isNotEmpty()) throw VpnError.MissingGeoAssets(missing)
        }
        val file = writeConfig(config.json)
        val processBuilder = ProcessBuilder(
            installation.binary.toString(),
            "run",
            "-c",
            file.toString(),
        ).apply {
            redirectOutput(ProcessBuilder.Redirect.DISCARD)
            redirectError(ProcessBuilder.Redirect.DISCARD)
            installation.assetDirectory?.let { environment()["XRAY_LOCATION_ASSET"] = it.toString() }
        }
        val started = try {
            processBuilder.start()
        } catch (error: Exception) {
            deleteConfig(file)
            throw VpnError.ProcessStartFailed("could not spawn xray", error)
        }
        process = started
        configFile = file
        try {
            waitReady(config.endpoint)
        } catch (error: Exception) {
            started.destroyForcibly()
            stopBlocking()
            throw error
        }
        _state.value = XrayProcessState(true, started.pid(), config.endpoint)
        return config.endpoint
    }

    private fun requireSupportedVersion() {
        val version = readVersion()
            ?: throw VpnError.UnsupportedXrayVersion(null)
        if (!version.isSupported) {
            throw VpnError.UnsupportedXrayVersion("${version.major}.${version.minor}.${version.patch}")
        }
    }

    private fun readVersion(): XrayVersion? = runCatching {
        val versionProcess = ProcessBuilder(installation.binary.toString(), "version")
            .redirectErrorStream(true)
            .start()
        val output = versionProcess.inputStream.bufferedReader().use { it.readText() }
        versionProcess.waitFor(5, TimeUnit.SECONDS)
        XrayVersion.parse(output)
    }.getOrNull()

    private suspend fun waitReady(endpoint: ProxyEndpoint) {
        val ports = buildList {
            add(endpoint.httpPort)
            add(endpoint.socksPort)
            endpoint.entryPort?.let(::add)
        }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(readinessTimeoutMs)
        withContext(Dispatchers.IO) {
            for (port in ports) {
                var connected = false
                while (!connected && System.nanoTime() < deadline) {
                    val current = process
                    if (current == null || !current.isAlive) {
                        throw VpnError.ProcessStartFailed("xray exited before becoming ready")
                    }
                    connected = runCatching {
                        Socket().use { socket ->
                            socket.connect(InetSocketAddress(endpoint.host, port), CONNECT_TIMEOUT_MS)
                        }
                        true
                    }.getOrDefault(false)
                }
                if (!connected) throw VpnError.PortsNotReady(port, readinessTimeoutMs)
            }
        }
    }

    private fun writeConfig(json: String): Path {
        val directory = runtimeDirectory
        Files.createDirectories(directory)
        setPermissions(
            directory,
            setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE),
        )
        val file = Files.createTempFile(directory, "xray-", ".json")
        Files.writeString(file, json)
        setPermissions(
            file,
            setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
        )
        file.toFile().deleteOnExit()
        return file
    }

    private fun stopBlocking() {
        val current = process
        process = null
        if (current != null && current.isAlive) {
            current.destroy()
            if (!current.waitFor(stopTimeoutMs, TimeUnit.MILLISECONDS)) {
                current.destroyForcibly()
                current.waitFor(1, TimeUnit.SECONDS)
            }
        }
        configFile?.let(::deleteConfig)
        configFile = null
        _state.value = XrayProcessState()
    }

    private fun deleteConfig(file: Path) {
        try {
            Files.deleteIfExists(file)
        } catch (_: Exception) {
            // the file is already unreachable; shutdown must not fail
        }
    }

    private fun setPermissions(path: Path, permissions: Set<PosixFilePermission>) {
        try {
            Files.setPosixFilePermissions(path, permissions)
        } catch (_: UnsupportedOperationException) {
            // non-POSIX filesystem; Linux deployments are POSIX, keep going
        } catch (_: java.io.IOException) {
            // best effort; the temporary file will still be deleted on stop
        }
    }

    override fun close() {
        stopBlocking()
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 250

        fun defaultRuntimeDirectory(): Path {
            val runtime = System.getenv("XDG_RUNTIME_DIR")?.takeIf { it.isNotBlank() }
            return if (runtime != null) {
                Path.of(runtime, "prismy")
            } else {
                Path.of(System.getProperty("java.io.tmpdir"), "prismy-${System.getProperty("user.name")}")
            }
        }
    }
}
