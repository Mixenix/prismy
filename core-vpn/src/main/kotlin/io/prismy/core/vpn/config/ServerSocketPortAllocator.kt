package io.prismy.core.vpn.config

import io.prismy.core.vpn.PortAllocator
import io.prismy.core.vpn.ProxyPorts
import java.net.InetAddress
import java.net.ServerSocket

/**
 * Binds all three sockets at the same time, reads the ephemeral ports and only then closes
 * the sockets, so the three ports are guaranteed to be distinct and free at allocation time.
 */
class ServerSocketPortAllocator : PortAllocator {

    override fun allocate(): ProxyPorts {
        val sockets = mutableListOf<ServerSocket>()
        try {
            repeat(PORT_COUNT) {
                sockets += ServerSocket(0, 0, InetAddress.getLoopbackAddress())
            }
            return ProxyPorts(
                socks = sockets[0].localPort,
                http = sockets[1].localPort,
                entry = sockets[2].localPort,
            )
        } finally {
            sockets.forEach { socket ->
                try {
                    socket.close()
                } catch (_: Exception) {
                    // best effort: the port is about to be reused by xray
                }
            }
        }
    }

    private companion object {
        const val PORT_COUNT = 3
    }
}
