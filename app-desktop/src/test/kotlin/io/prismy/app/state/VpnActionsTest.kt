package io.prismy.app.state

import io.prismy.core.vpn.Location
import io.prismy.core.vpn.LocationPing
import io.prismy.core.vpn.Subscription
import io.prismy.core.vpn.VpnController
import io.prismy.core.vpn.VpnState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VpnActionsTest {
    private class FakeVpn : VpnController {
        val calls = mutableListOf<String>()
        private val mutableState = MutableStateFlow<VpnState>(VpnState.Stopped)
        override val state: StateFlow<VpnState> = mutableState.asStateFlow()
        override val locations: StateFlow<List<Location>> = MutableStateFlow<List<Location>>(emptyList()).asStateFlow()
        override val subscription: StateFlow<Subscription?> = MutableStateFlow<Subscription?>(null).asStateFlow()

        override suspend fun importLink(rawInput: String): Subscription = error("unused")
        override suspend fun refreshSubscription(): Subscription = error("unused")
        override suspend fun connect(locationId: String) {
            calls += "connect:$locationId"
            mutableState.value = VpnState.Direct
        }

        override suspend fun useDirectMode() {
            calls += "direct"
            mutableState.value = VpnState.Direct
        }

        override suspend fun disconnect() {
            calls += "disconnect"
        }

        override suspend fun pingLocations(): List<LocationPing> = emptyList()
    }

    @Test
    fun `selecting a location and direct mode reach the VPN controller`() = runTest {
        val vpn = FakeVpn()
        assertTrue(VpnActions.select(vpn, "loc-1").isSuccess)
        assertTrue(VpnActions.direct(vpn).isSuccess)
        assertEquals(listOf("connect:loc-1", "direct"), vpn.calls)
        assertEquals(VpnState.Direct, vpn.state.value)
    }

    @Test
    fun `connect failures are returned without crashing`() = runTest {
        val vpn = object : VpnController by FakeVpn() {
            override suspend fun connect(locationId: String) = error("boom")
        }

        val result = VpnActions.select(vpn, "missing")
        assertTrue(result.isFailure)
        assertEquals("boom", result.exceptionOrNull()?.message)
    }
}
