package io.prismy.app.state

import io.prismy.core.music.HomeSection
import io.prismy.core.vpn.Location
import io.prismy.core.vpn.LocationPayload
import io.prismy.core.vpn.VpnState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class VpnStartupReloadTest {
    @Test
    fun `home reloads when a delayed VpnController reaches Running`() = runTest {
        val vpn = MutableStateFlow<VpnState>(VpnState.Stopped)
        val home = MutableStateFlow<LoadState<List<HomeSection>>>(LoadState.Loading)
        var reloads = 0
        val job = launch {
            vpn.collect { state ->
                if (state is VpnState.Running && shouldReloadAfterVpn(home.value, LibraryUi())) {
                    reloads++
                    home.value = LoadState.Ready(emptyList())
                }
            }
        }
        delay(100)
        val location = Location("loc", "Node", LocationPayload.ProxyUri("vless://example@example.test:443"))
        vpn.value = VpnState.Running(location, io.prismy.core.vpn.ProxyEndpoint("127.0.0.1", 1080, 8080, null), false)
        advanceUntilIdle()
        assertEquals(1, reloads)
        assertTrue(home.value is LoadState.Ready)
        job.cancel()
    }
}
