package io.prismy.core.vpn.runtime

import io.prismy.core.vpn.Location
import io.prismy.core.vpn.LocationPayload
import io.prismy.core.vpn.ProxyPorts
import io.prismy.core.vpn.config.ServerSocketPortAllocator
import io.prismy.core.vpn.config.TrackBConfigNormalizer
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class XrayProcessManagerIntegrationTest {
    @TempDir
    lateinit var runtimeDirectory: Path

    private fun xrayBinary(): Path? = sequenceOf(
        "../tools/xray/xray",
        "tools/xray/xray",
        "../../tools/xray/xray",
    ).map { Path.of(it).toAbsolutePath().normalize() }
        .firstOrNull { Files.isExecutable(it) }

    private fun localProfile() = """
        {
          "remarks": "local test",
          "inbounds": [
            {"tag": "ENTRY-SOCKS", "protocol": "socks", "listen": "127.0.0.1", "port": 10811}
          ],
          "outbounds": [
            {"tag": "proxy", "protocol": "freedom", "settings": {}}
          ],
          "routing": {"rules": []}
        }
    """.trimIndent()

    @Test
    fun `starts xray with local inbounds and cleans up on stop`() = kotlinx.coroutines.test.runTest {
        val binary = xrayBinary()
        assumeTrue(binary != null, "xray binary is not available in tools/xray")
        val normalizer = TrackBConfigNormalizer()
        val ports = ServerSocketPortAllocator().allocate()
        val location = Location("loc-1", "local", LocationPayload.XrayJson(localProfile()))
        val config = normalizer.normalize(location, ports)

        val manager = DefaultXrayProcessManager(
            installation = FileSystemXrayInstallation(binary!!, binary.parent),
            runtimeDirectory = runtimeDirectory,
            installShutdownHook = false,
        )
        val endpoint = manager.start(config)

        assertTrue(manager.state.value.running)
        assertTrue(config.endpoint.entryPort != null)
        Socket().use { it.connect(InetSocketAddress(endpoint.host, endpoint.httpPort), 1_000) }
        val pid = manager.state.value.pid

        manager.stop()

        assertFalse(manager.state.value.running)
        assertFalse(ProcessHandle.of(requireNotNull(pid)).map(ProcessHandle::isAlive).orElse(false))
        val configFiles = Files.list(runtimeDirectory).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".json") }.count()
        }
        assertTrue(configFiles == 0L)
    }

    @Test
    fun `uri config without entry socks starts without waiting for entry port`() =
        kotlinx.coroutines.test.runTest {
            val binary = xrayBinary()
            assumeTrue(binary != null, "xray binary is not available in tools/xray")
            val normalizer = TrackBConfigNormalizer()
            val ports = ServerSocketPortAllocator().allocate()
            val location = Location(
                "loc-1",
                "uri",
                LocationPayload.ProxyUri(
                    "vless://00000000-0000-0000-0000-000000000000@198.51.100.10:443" +
                        "?encryption=none&security=tls&sni=server.test&type=tcp#Node",
                ),
            )
            val config = normalizer.normalize(location, ports)
            val manager = DefaultXrayProcessManager(
                installation = FileSystemXrayInstallation(binary!!, binary.parent),
                runtimeDirectory = runtimeDirectory,
                installShutdownHook = false,
            )

            manager.start(config)

            assertTrue(manager.state.value.running)
            assertTrue(config.endpoint.entryPort == null)
            manager.stop()
        }
}
