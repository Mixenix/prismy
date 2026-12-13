package io.prismy.core.linux

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.errors.PropertyReadOnly
import org.freedesktop.dbus.errors.UnknownInterface
import org.freedesktop.dbus.errors.UnknownProperty
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties.PropertiesChanged
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.Variant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultMprisServiceTest {

    private class FakeBus : MprisBus {
        override val uniqueName: String = ":1.42"
        var requestedName: String? = null
        var exportedPath: String? = null
        var exportedObject: DBusInterface? = null
        var releasedName: String? = null
        var closeCount = 0
        var failRequest = false
        val signals: MutableList<DBusSignal> = mutableListOf()

        override fun requestBusName(name: String) {
            if (failRequest) throw IllegalStateException("name already owned")
            requestedName = name
        }

        override fun exportObject(path: String, obj: DBusInterface) {
            exportedPath = path
            exportedObject = obj
        }

        override fun releaseBusName(name: String) {
            releasedName = name
        }

        override fun send(signal: DBusSignal) {
            signals += signal
        }

        override fun close() {
            closeCount++
        }

        fun changedSignals(): List<PropertiesChanged> = signals.filterIsInstance<PropertiesChanged>()
    }

    private class RecordingListener : MprisCommandListener {
        val calls: MutableList<String> = mutableListOf()

        override suspend fun onPlay() { calls += "play" }

        override suspend fun onPause() { calls += "pause" }

        override suspend fun onPlayPause() { calls += "playpause" }

        override suspend fun onStop() { calls += "stop" }

        override suspend fun onNext() { calls += "next" }

        override suspend fun onPrevious() { calls += "previous" }

        override suspend fun onSeek(offsetMicros: Long) { calls += "seek:$offsetMicros" }

        override suspend fun onSetPosition(trackId: String, positionMicros: Long) {
            calls += "position:$trackId:$positionMicros"
        }

        override suspend fun onSetVolume(volume: Double) { calls += "volume:$volume" }

        override suspend fun onSetLoop(loopStatus: MprisLoopStatus) { calls += "loop:${loopStatus.dbusValue}" }

        override suspend fun onSetShuffle(shuffle: Boolean) { calls += "shuffle:$shuffle" }
    }

    @Test
    fun `start registers the mpris name and object once`() = runTest {
        val bus = FakeBus()
        var connections = 0
        val service = DefaultMprisService(
            kotlinx.coroutines.CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            MprisBusFactory { connections++; bus },
            null,
        )

        service.start()
        service.start()

        assertEquals(1, connections)
        assertEquals(MprisSpec.BUS_NAME, bus.requestedName)
        assertEquals(MprisSpec.OBJECT_PATH, bus.exportedPath)
        assertEquals(service, bus.exportedObject)

        service.stop()
        service.stop()

        assertEquals(MprisSpec.BUS_NAME, bus.releasedName)
        assertEquals(1, bus.closeCount)
    }

    @Test
    fun `unavailable session bus maps to dbus unavailable`() = runTest {
        val service = DefaultMprisService(
            kotlinx.coroutines.CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            MprisBusFactory { throw IllegalStateException("no session bus") },
            null,
        )

        assertFailsWith<LinuxIntegrationError.DbusUnavailable> { service.start() }
        service.stop()
    }

    @Test
    fun `bus name registration failure maps to registration failure and closes the bus`() = runTest {
        val bus = FakeBus().apply { failRequest = true }
        val service = DefaultMprisService(
            kotlinx.coroutines.CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            MprisBusFactory { bus },
            null,
        )

        assertFailsWith<LinuxIntegrationError.MprisRegistrationFailed> { service.start() }

        assertEquals(1, bus.closeCount)
        assertNull(bus.exportedPath)
    }

    @Test
    fun `volume updates the state flow and emits properties changed once`() = runTest {
        val bus = FakeBus()
        val service = service(bus)
        service.start()

        service.updateVolume(0.25)
        service.updateVolume(0.25)

        assertEquals(0.25, service.state.value.volume)
        val signals = bus.changedSignals()
        assertEquals(1, signals.size)
        assertEquals(MprisSpec.PLAYER_INTERFACE, signals.single().getInterfaceName())
        assertEquals(0.25, (signals.single().getPropertiesChanged()["Volume"]?.value as Number).toDouble())
    }

    @Test
    fun `metadata update uses the explicit length and emits metadata change`() = runTest {
        val bus = FakeBus()
        val service = service(bus)
        service.start()
        val metadata = MprisMetadata(trackId = "dQw4w9WgXcQ", title = "Synthetic Track", lengthMicros = 1)

        service.updateMetadata(metadata, 210_000_000)

        assertEquals(210_000_000, service.state.value.metadata.lengthMicros)
        val changed = bus.changedSignals().single().getPropertiesChanged()
        val variants = assertIs<Map<*, *>>(changed["Metadata"]?.value)
        assertEquals("Synthetic Track", (variants["xesam:title"] as Variant<*>).value)
        assertEquals(210_000_000L, (variants["mpris:length"] as Variant<*>).value)
    }

    @Test
    fun `playback status update carries status and position changes`() = runTest {
        val bus = FakeBus()
        val service = service(bus)
        service.start()

        service.updatePlaybackStatus(MprisPlaybackStatus.PLAYING, 42_000_000)

        val changed = bus.changedSignals().single().getPropertiesChanged()
        assertEquals("Playing", changed["PlaybackStatus"]?.value)
        assertEquals(42_000_000L, changed["Position"]?.value)
        assertEquals(MprisPlaybackStatus.PLAYING, service.state.value.status)
    }

    @Test
    fun `loop shuffle rate and capability updates notify listeners through signals`() = runTest {
        val bus = FakeBus()
        val service = service(bus)
        service.start()

        service.updateLoopStatus(MprisLoopStatus.PLAYLIST)
        service.updateShuffle(true)
        service.updateRate(2.0)
        service.updateCapabilities(canGoNext = false, canGoPrevious = false)

        assertEquals(MprisLoopStatus.PLAYLIST, service.state.value.loopStatus)
        assertTrue(service.state.value.shuffle)
        assertEquals(1.0, service.state.value.rate)
        assertFalse(service.state.value.canGoNext)
        assertFalse(service.state.value.canGoPrevious)

        val changed = bus.changedSignals().flatMap { it.getPropertiesChanged().keys }
        assertTrue(changed.containsAll(listOf("LoopStatus", "Shuffle", "CanGoNext", "CanGoPrevious")))
        assertFalse(changed.contains("Rate"))
    }

    @Test
    fun `properties get and get all expose mpris values per interface`() {
        val service = notStartedService()

        assertEquals("Prismy", service.Get<Variant<*>>(MprisSpec.ROOT_INTERFACE, "Identity").value)
        assertEquals("prismy", service.Get<Variant<*>>(MprisSpec.ROOT_INTERFACE, "DesktopEntry").value)
        assertEquals(false, service.Get<Variant<*>>(MprisSpec.ROOT_INTERFACE, "CanQuit").value)
        assertEquals(
            setOf(
                "PlaybackStatus", "LoopStatus", "Rate", "Shuffle", "Metadata", "Volume", "Position",
                "MinimumRate", "MaximumRate", "CanGoNext", "CanGoPrevious", "CanPlay", "CanPause",
                "CanSeek", "CanControl",
            ),
            service.GetAll(MprisSpec.PLAYER_INTERFACE).keys,
        )
        assertEquals(emptySet(), service.GetAll("org.example.Unknown").keys)
    }

    @Test
    fun `properties set updates writable values and rejects read only or unknown ones`() = runTest {
        val bus = FakeBus()
        val service = service(bus)
        service.start()

        service.Set<Any?>(MprisSpec.PLAYER_INTERFACE, "Volume", 0.75)
        service.Set<Any?>(MprisSpec.PLAYER_INTERFACE, "LoopStatus", "Playlist")
        service.Set<Any?>(MprisSpec.PLAYER_INTERFACE, "Shuffle", true)

        assertEquals(0.75, service.state.value.volume)
        assertEquals(MprisLoopStatus.PLAYLIST, service.state.value.loopStatus)
        assertTrue(service.state.value.shuffle)

        assertFailsWith<PropertyReadOnly> {
            service.Set<Any?>(MprisSpec.ROOT_INTERFACE, "Identity", "other")
        }
        assertFailsWith<PropertyReadOnly> {
            service.Set<Any?>(MprisSpec.PLAYER_INTERFACE, "PlaybackStatus", "Playing")
        }
        assertFailsWith<UnknownProperty> {
            service.Set<Any?>(MprisSpec.PLAYER_INTERFACE, "Unknown", "x")
        }
        assertFailsWith<UnknownInterface> {
            service.Set<Any?>("org.example.Unknown", "Volume", 0.5)
        }
        assertFailsWith<UnknownProperty> {
            service.Get<Variant<*>>(MprisSpec.PLAYER_INTERFACE, "Unknown")
        }
        assertFailsWith<UnknownInterface> {
            service.Get<Variant<*>>("org.example.Unknown", "Volume")
        }
    }

    @Test
    fun `player methods dispatch commands to the listener`() = runTest {
        val bus = FakeBus()
        val listener = RecordingListener()
        val service = service(bus, listener)
        service.start()

        service.Play()
        service.Pause()
        service.PlayPause()
        service.Stop()
        service.Next()
        service.Previous()

        assertEquals(
            listOf("play", "pause", "playpause", "stop", "next", "previous"),
            listener.calls,
        )
    }

    @Test
    fun `volume and loop setters arrive as unwrapped dbus values`() = runTest {
        val bus = FakeBus()
        val listener = RecordingListener()
        val service = service(bus, listener)
        service.start()

        service.Set<Any?>(MprisSpec.PLAYER_INTERFACE, "Volume", 0.5)
        service.Set<Any?>(MprisSpec.PLAYER_INTERFACE, "LoopStatus", "Track")
        service.Set<Any?>(MprisSpec.PLAYER_INTERFACE, "Shuffle", true)

        assertEquals(listOf("volume:0.5", "loop:Track", "shuffle:true"), listener.calls)
    }

    @Test
    fun `seek updates position and emits seeked plus properties changed`() = runTest {
        val bus = FakeBus()
        val listener = RecordingListener()
        val service = service(bus, listener)
        service.start()
        service.updatePlaybackStatus(MprisPlaybackStatus.PLAYING, 0)

        service.Seek(5_000_000)

        assertEquals(5_000_000, service.state.value.positionMicros)
        assertEquals("seek:5000000", listener.calls.single())
        assertTrue(bus.signals.any { it is MprisPlayer.Seeked })
        assertTrue(bus.changedSignals().any { it.getPropertiesChanged().containsKey("Position") })
    }

    @Test
    fun `set position only applies for the current track`() = runTest {
        val bus = FakeBus()
        val listener = RecordingListener()
        val service = service(bus, listener)
        service.start()
        service.updateMetadata(MprisMetadata(trackId = "dQw4w9WgXcQ", title = "Synthetic Track"), null)

        service.SetPosition(DBusPath(MprisSpec.trackObjectPath("dQw4w9WgXcQ").path), 7_000_000)
        assertEquals(7_000_000, service.state.value.positionMicros)
        assertEquals("position:/org/prismy/track/dQw4w9WgXcQ:7000000", listener.calls.single())

        service.SetPosition(DBusPath("/org/prismy/track/other"), 9_000_000)
        assertEquals(7_000_000, service.state.value.positionMicros)
        assertEquals(1, listener.calls.size)
    }

    @Test
    fun `can control false suppresses playback commands`() = runTest {
        val bus = FakeBus()
        val listener = RecordingListener()
        val service = service(bus, listener)
        service.start()
        service.updateCapabilities(canControl = false)

        service.Play()
        service.Seek(1_000_000)

        assertEquals(emptyList(), listener.calls)
        assertEquals(0, service.state.value.positionMicros)
    }

    private suspend fun kotlinx.coroutines.test.TestScope.service(
        bus: FakeBus,
        listener: MprisCommandListener? = null,
    ): DefaultMprisService = DefaultMprisService(
        kotlinx.coroutines.CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        MprisBusFactory { bus },
        listener,
    )

    private fun notStartedService(): DefaultMprisService = DefaultMprisService(
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
        MprisBusFactory { FakeBus() },
        null,
    )
}
