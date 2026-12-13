package io.prismy.core.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DefaultVpnControllerTest {
    private val ports = ProxyPorts(18080, 18081, 18082)
    private val location = Location("loc-1", "Test", LocationPayload.ProxyUri("vless://x@198.51.100.1:443"))
    private val subscription = Subscription(
        metadata = SubscriptionMetadata(fetchedAt = java.time.Instant.EPOCH),
        locations = listOf(location),
    )

    private class FakeService(private val subscription: Subscription?) : SubscriptionService {
        private val flow = MutableStateFlow(subscription)
        override val current: StateFlow<Subscription?> = flow

        override suspend fun importLink(rawInput: String): Subscription =
            requireNotNull(subscription)

        override suspend fun refresh(): Subscription = requireNotNull(subscription)

        override suspend fun loadCached(): Subscription? = subscription
    }

    private class FakeNormalizer(private val endpoint: ProxyEndpoint) : ConfigNormalizer {
        override fun normalize(
            location: Location,
            ports: ProxyPorts,
            options: NormalizationOptions,
        ): NormalizedXrayConfig = NormalizedXrayConfig("{}", endpoint, degradedMode = false)
    }

    private class FakeAllocator(private val ports: ProxyPorts) : PortAllocator {
        override fun allocate(): ProxyPorts = ports
    }

    private class FakeXrayManager : XrayProcessManager {
        private val stateFlow = MutableStateFlow(XrayProcessState())
        override val state: StateFlow<XrayProcessState> = stateFlow

        override suspend fun start(config: NormalizedXrayConfig): ProxyEndpoint {
            stateFlow.value = XrayProcessState(true, 42, config.endpoint)
            return config.endpoint
        }

        override suspend fun stop() {
            stateFlow.value = XrayProcessState()
        }

        override suspend fun restart(config: NormalizedXrayConfig): ProxyEndpoint = start(config)
    }

    private fun controller(
        service: SubscriptionService = FakeService(subscription),
        endpoint: ProxyEndpoint = ports.toEndpoint(),
        manager: XrayProcessManager = FakeXrayManager(),
    ) = DefaultVpnController(
        subscriptionService = service,
        normalizer = FakeNormalizer(endpoint),
        portAllocator = FakeAllocator(ports),
        xrayManager = manager,
    )

    @Test
    fun `connect transitions to running and exposes the endpoint`() = runTest {
        val controller = controller()

        controller.connect("loc-1")

        assertTrue(controller.state.value is VpnState.Running)
        assertEquals(ports.toEndpoint(), controller.currentEndpoint())
        assertEquals(listOf(location), controller.locations.value)
    }

    @Test
    fun `connect with unknown location fails`() = runTest {
        val controller = controller()

        assertFailsWith<VpnError.UnknownLocation> { controller.connect("missing") }
        assertTrue(controller.state.value is VpnState.Failed)
    }

    @Test
    fun `direct mode and disconnect stop xray`() = runTest {
        val controller = controller()
        controller.connect("loc-1")

        controller.useDirectMode()
        assertEquals(VpnState.Direct, controller.state.value)
        assertNull(controller.currentEndpoint())

        controller.connect("loc-1")
        controller.disconnect()
        assertEquals(VpnState.Stopped, controller.state.value)
    }

    @Test
    fun `service failure is reported as failed state`() = runTest {
        val controller = controller(service = FakeService(null))

        assertFailsWith<SubscriptionError.NoLocations> { controller.connect("loc-1") }
        assertEquals(VpnState.Stopped, controller.state.value)
    }
}
