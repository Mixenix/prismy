package io.prismy.core.linux

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.Variant
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals

class MprisLiveSessionBusTest {

    @Test
    fun `service answers properties and commands on the session bus`() = runBlocking {
        assumeTrue(sessionBusConfigured(), "no D-Bus session bus configured")

        val service = DefaultMprisService()
        try {
            try {
                service.start()
            } catch (failure: LinuxIntegrationError.DbusUnavailable) {
                assumeTrue(false, "session bus unavailable: ${failure.message}")
            } catch (failure: LinuxIntegrationError.MprisRegistrationFailed) {
                assumeTrue(false, "mpris name is not registrable: ${failure.message}")
            }

            service.updateMetadata(
                MprisMetadata(
                    trackId = "dQw4w9WgXcQ",
                    title = "Synthetic Track",
                    artists = listOf("Artist One"),
                    lengthMicros = 120_000_000,
                ),
                null,
            )
            service.updatePlaybackStatus(MprisPlaybackStatus.PAUSED, 12_000_000)
            service.updateVolume(0.5)

            val client = DBusConnectionBuilder.forSessionBus().withShared(false).build()
            try {
                val properties = client.getRemoteObject(
                    MprisSpec.BUS_NAME,
                    MprisSpec.OBJECT_PATH,
                    Properties::class.java,
                )
                assertEquals(0.5, (unwrap(properties.Get<Any?>(MprisSpec.PLAYER_INTERFACE, "Volume")) as Number).toDouble(), 1e-9)

                val all = properties.GetAll(MprisSpec.PLAYER_INTERFACE)
                assertEquals("Paused", unwrap(all["PlaybackStatus"]))
                val metadata = unwrap(all["Metadata"]) as Map<*, *>
                assertEquals("Synthetic Track", unwrap(metadata["xesam:title"]))

                properties.Set<Any?>(MprisSpec.PLAYER_INTERFACE, "Volume", Variant(0.25))
            } finally {
                client.disconnect()
            }
            assertEquals(0.25, service.state.value.volume, 1e-9)

            val played = CompletableDeferred<String>()
            service.commandListener = object : MprisCommandListener {
                override suspend fun onPlay() {
                    played.complete("play")
                }
            }
            val commandClient = DBusConnectionBuilder.forSessionBus().withShared(false).build()
            try {
                val player = commandClient.getRemoteObject(
                    MprisSpec.BUS_NAME,
                    MprisSpec.OBJECT_PATH,
                    RemotePlayer::class.java,
                )
                player.Play()
            } finally {
                commandClient.disconnect()
            }
            assertEquals("play", withTimeout(5_000) { played.await() })
        } finally {
            service.stop()
        }
    }

    private fun unwrap(value: Any?): Any? = if (value is Variant<*>) value.value else value

    @DBusInterfaceName(MprisSpec.PLAYER_INTERFACE)
    private interface RemotePlayer : DBusInterface {
        fun Play()
    }
}
