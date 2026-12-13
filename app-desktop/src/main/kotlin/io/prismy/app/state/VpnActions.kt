package io.prismy.app.state

import io.prismy.core.vpn.VpnController

/** Small suspend seam used by the UI state holder; keeps connect/direct decisions testable. */
object VpnActions {
    suspend fun select(controller: VpnController, locationId: String): Result<Unit> =
        runCatching { controller.connect(locationId) }

    suspend fun direct(controller: VpnController): Result<Unit> =
        runCatching { controller.useDirectMode() }
}
