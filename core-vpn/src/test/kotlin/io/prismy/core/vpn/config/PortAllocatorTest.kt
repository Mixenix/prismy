package io.prismy.core.vpn.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PortAllocatorTest {
    @Test
    fun `allocates three distinct free loopback ports`() {
        val ports = ServerSocketPortAllocator().allocate()
        val values = listOf(ports.socks, ports.http, ports.entry)

        assertEquals(3, values.toSet().size)
        assertTrue(values.all { it in 1024..65535 })
    }
}
