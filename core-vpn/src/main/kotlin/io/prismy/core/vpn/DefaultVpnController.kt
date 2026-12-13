package io.prismy.core.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DefaultVpnController(
    private val subscriptionService: SubscriptionService,
    private val normalizer: ConfigNormalizer,
    private val portAllocator: PortAllocator,
    private val xrayManager: XrayProcessManager,
    private val pinger: LocationPinger? = null,
    @Volatile var options: NormalizationOptions = NormalizationOptions(),
) : VpnController, ProxyEndpointProvider {

    private val mutex = Mutex()
    private val _state = MutableStateFlow<VpnState>(VpnState.Stopped)
    private val _subscription = MutableStateFlow<Subscription?>(null)
    private val _locations = MutableStateFlow<List<Location>>(emptyList())

    override val state: StateFlow<VpnState> = _state.asStateFlow()
    override val locations: StateFlow<List<Location>> = _locations.asStateFlow()
    override val subscription: StateFlow<Subscription?> = _subscription.asStateFlow()

    override fun currentEndpoint(): ProxyEndpoint? =
        (_state.value as? VpnState.Running)?.endpoint

    override suspend fun importLink(rawInput: String): Subscription {
        val subscription = subscriptionService.importLink(rawInput)
        publish(subscription)
        return subscription
    }

    override suspend fun refreshSubscription(): Subscription {
        val subscription = subscriptionService.refresh()
        publish(subscription)
        return subscription
    }

    override suspend fun connect(locationId: String) {
        mutex.withLock {
            val subscription = subscriptionService.current.value
                ?: subscriptionService.loadCached()
                ?: throw SubscriptionError.NoLocations()
            publish(subscription)
            val location = subscription.locations.firstOrNull { it.id == locationId }
            if (location == null) {
                val error = VpnError.UnknownLocation(locationId)
                _state.value = VpnState.Failed(null, error)
                throw error
            }

            _state.value = VpnState.Starting(location)
            try {
                val ports = portAllocator.allocate()
                val config = normalizer.normalize(location, ports, options)
                val endpoint = xrayManager.start(config)
                _state.value = VpnState.Running(location, endpoint, config.degradedMode)
            } catch (error: Exception) {
                val vpnError = error as? VpnError
                    ?: VpnError.ProcessStartFailed(error.message ?: "connect failed", error)
                _state.value = VpnState.Failed(location, vpnError)
                throw vpnError
            }
        }
    }

    override suspend fun useDirectMode() {
        mutex.withLock {
            xrayManager.stop()
            _state.value = VpnState.Direct
        }
    }

    override suspend fun disconnect() {
        mutex.withLock {
            try {
                xrayManager.stop()
            } catch (_: Exception) {
                // xray may already be gone; disconnect must stay idempotent
            }
            _state.value = VpnState.Stopped
        }
    }

    override suspend fun pingLocations(): List<LocationPing> {
        val current = _locations.value
        return if (current.isEmpty()) emptyList() else pinger?.ping(current) ?: emptyList()
    }

    private fun publish(subscription: Subscription) {
        _subscription.value = subscription
        _locations.value = subscription.locations
    }
}
