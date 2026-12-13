package io.prismy.core.linux

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.errors.PropertyReadOnly
import org.freedesktop.dbus.errors.UnknownInterface
import org.freedesktop.dbus.errors.UnknownProperty
import org.freedesktop.dbus.exceptions.DBusExecutionException
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.interfaces.Properties.PropertiesChanged
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.Variant

class DefaultMprisService internal constructor(
    private val scope: CoroutineScope,
    private val busFactory: MprisBusFactory,
    commandListener: MprisCommandListener?,
) : MprisService, MprisRoot, MprisPlayer, Properties {

    constructor(
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        commandListener: MprisCommandListener? = null,
    ) : this(scope, SessionMprisBusFactory, commandListener)

    @Volatile
    var commandListener: MprisCommandListener? = commandListener

    private val _state = MutableStateFlow(MprisPlaybackState())
    override val state: StateFlow<MprisPlaybackState> = _state.asStateFlow()

    private val lifecycleMutex = Mutex()
    private val stateLock = Any()
    private val signalLock = Any()

    @Volatile
    private var bus: MprisBus? = null

    override fun getObjectPath(): String = MprisSpec.OBJECT_PATH

    override fun isRemote(): Boolean = false

    override suspend fun start() {
        lifecycleMutex.withLock {
            if (bus != null) return
            val connected = withContext(Dispatchers.IO) {
                try {
                    busFactory.connect()
                } catch (failure: Exception) {
                    throw LinuxIntegrationError.DbusUnavailable(failure)
                }
            }
            try {
                withContext(Dispatchers.IO) {
                    connected.requestBusName(MprisSpec.BUS_NAME)
                    connected.exportObject(MprisSpec.OBJECT_PATH, this@DefaultMprisService)
                }
            } catch (failure: Exception) {
                withContext(Dispatchers.IO) {
                    ignoreFailure { connected.releaseBusName(MprisSpec.BUS_NAME) }
                    ignoreFailure { connected.close() }
                }
                throw LinuxIntegrationError.MprisRegistrationFailed(
                    failure.message ?: failure.javaClass.simpleName,
                    failure,
                )
            }
            bus = connected
        }
    }

    override suspend fun stop() {
        val active = lifecycleMutex.withLock {
            val current = bus
            bus = null
            current
        } ?: return
        withContext(Dispatchers.IO) {
            ignoreFailure { active.releaseBusName(MprisSpec.BUS_NAME) }
            ignoreFailure { active.close() }
        }
    }

    override suspend fun updateMetadata(metadata: MprisMetadata, lengthMicros: Long?) {
        val normalized = if (lengthMicros != null) metadata.copy(lengthMicros = lengthMicros) else metadata
        if (!mutate { it.copy(metadata = normalized) }) return
        emitPropertiesChanged(
            MprisSpec.PLAYER_INTERFACE,
            mapOf("Metadata" to Variant(MprisSpec.metadataVariants(normalized), "a{sv}")),
        )
    }

    override suspend fun updatePlaybackStatus(status: MprisPlaybackStatus, positionMicros: Long) {
        val position = positionMicros.coerceAtLeast(0)
        val previous = _state.value
        if (!mutate { it.copy(status = status, positionMicros = position) }) return
        val changed = buildMap {
            if (previous.status != status) put("PlaybackStatus", Variant(status.dbusValue))
            if (previous.positionMicros != position) put("Position", Variant(position, "x"))
        }
        emitPropertiesChanged(MprisSpec.PLAYER_INTERFACE, changed)
    }

    override suspend fun updateVolume(volume: Double) {
        applyVolume(volume, notifyListener = false)
    }

    override suspend fun updateLoopStatus(loopStatus: MprisLoopStatus) {
        if (!mutate { it.copy(loopStatus = loopStatus) }) return
        emitPropertiesChanged(MprisSpec.PLAYER_INTERFACE, mapOf("LoopStatus" to Variant(loopStatus.dbusValue)))
    }

    override suspend fun updateShuffle(shuffle: Boolean) {
        if (!mutate { it.copy(shuffle = shuffle) }) return
        emitPropertiesChanged(MprisSpec.PLAYER_INTERFACE, mapOf("Shuffle" to Variant(shuffle)))
    }

    suspend fun updateRate(rate: Double) {
        val supported = supportedRate(rate) ?: return
        if (!mutate { it.copy(rate = supported) }) return
        emitPropertiesChanged(MprisSpec.PLAYER_INTERFACE, mapOf("Rate" to Variant(supported)))
    }

    suspend fun updatePosition(positionMicros: Long) {
        val position = positionMicros.coerceAtLeast(0)
        if (!mutate { it.copy(positionMicros = position) }) return
        emitPropertiesChanged(MprisSpec.PLAYER_INTERFACE, mapOf("Position" to Variant(position, "x")))
    }

    suspend fun updateCapabilities(
        canSeek: Boolean = _state.value.canSeek,
        canPlay: Boolean = _state.value.canPlay,
        canPause: Boolean = _state.value.canPause,
        canGoNext: Boolean = _state.value.canGoNext,
        canGoPrevious: Boolean = _state.value.canGoPrevious,
        canControl: Boolean = _state.value.canControl,
    ) {
        val previous = _state.value
        val next = previous.copy(
            canSeek = canSeek,
            canPlay = canPlay,
            canPause = canPause,
            canGoNext = canGoNext,
            canGoPrevious = canGoPrevious,
            canControl = canControl,
        )
        if (next == previous) return
        synchronized(stateLock) { _state.value = next }
        val changed = buildMap {
            if (previous.canSeek != canSeek) put("CanSeek", Variant(canSeek))
            if (previous.canPlay != canPlay) put("CanPlay", Variant(canPlay))
            if (previous.canPause != canPause) put("CanPause", Variant(canPause))
            if (previous.canGoNext != canGoNext) put("CanGoNext", Variant(canGoNext))
            if (previous.canGoPrevious != canGoPrevious) put("CanGoPrevious", Variant(canGoPrevious))
            if (previous.canControl != canControl) put("CanControl", Variant(canControl))
        }
        emitPropertiesChanged(MprisSpec.PLAYER_INTERFACE, changed)
    }

    override fun Raise() = Unit

    override fun Play() {
        if (!_state.value.canControl) return
        dispatch { onPlay() }
    }

    override fun Pause() {
        if (!_state.value.canControl) return
        dispatch { onPause() }
    }

    override fun PlayPause() {
        if (!_state.value.canControl) return
        dispatch { onPlayPause() }
    }

    override fun Stop() {
        if (!_state.value.canControl) return
        dispatch { onStop() }
    }

    override fun Next() {
        if (!_state.value.canControl) return
        dispatch { onNext() }
    }

    override fun Previous() {
        if (!_state.value.canControl) return
        dispatch { onPrevious() }
    }

    override fun Seek(offsetMicros: Long) {
        val current = _state.value
        if (!current.canControl || !current.canSeek) return
        val target = (current.positionMicros + offsetMicros).coerceAtLeast(0)
        if (mutate { it.copy(positionMicros = target) }) {
            emitPropertiesChanged(MprisSpec.PLAYER_INTERFACE, mapOf("Position" to Variant(target, "x")))
            emitSeeked(target)
        }
        dispatch { onSeek(offsetMicros) }
    }

    override fun SetPosition(trackId: DBusPath, positionMicros: Long) {
        val current = _state.value
        if (!current.canControl || !current.canSeek) return
        if (trackId.path != MprisSpec.trackObjectPath(current.metadata.trackId).path) return
        val target = positionMicros.coerceAtLeast(0)
        if (mutate { it.copy(positionMicros = target) }) {
            emitPropertiesChanged(MprisSpec.PLAYER_INTERFACE, mapOf("Position" to Variant(target, "x")))
            emitSeeked(target)
        }
        dispatch { onSetPosition(trackId.path, target) }
    }

    override fun <A : Any?> Get(interfaceName: String, propertyName: String): A {
        @Suppress("UNCHECKED_CAST")
        return property(interfaceName, propertyName) as A
    }

    override fun <A : Any?> Set(interfaceName: String, propertyName: String, value: A) {
        when (interfaceName) {
            MprisSpec.ROOT_INTERFACE -> setRootProperty(propertyName)
            MprisSpec.PLAYER_INTERFACE -> setPlayerProperty(propertyName, unwrap(value))
            else -> throw UnknownInterface(interfaceName)
        }
    }

    override fun GetAll(interfaceName: String): Map<String, Variant<*>> = when (interfaceName) {
        MprisSpec.ROOT_INTERFACE -> rootProperties()
        MprisSpec.PLAYER_INTERFACE -> playerProperties()
        else -> emptyMap()
    }

    private fun setRootProperty(propertyName: String) {
        if (propertyName in rootProperties()) throw PropertyReadOnly(propertyName)
        throw UnknownProperty(propertyName)
    }

    private fun setPlayerProperty(propertyName: String, value: Any?) {
        when (propertyName) {
            "Volume" -> applyVolume(asDouble(value, propertyName), notifyListener = true)
            "LoopStatus" -> {
                val loopStatus = MprisLoopStatus.fromDbusValue(value as? String ?: return)
                    ?: return
                if (mutate { it.copy(loopStatus = loopStatus) }) {
                    emitPropertiesChanged(
                        MprisSpec.PLAYER_INTERFACE,
                        mapOf("LoopStatus" to Variant(loopStatus.dbusValue)),
                    )
                }
                dispatch { onSetLoop(loopStatus) }
            }
            "Shuffle" -> {
                val shuffle = value as? Boolean ?: return
                if (mutate { it.copy(shuffle = shuffle) }) {
                    emitPropertiesChanged(MprisSpec.PLAYER_INTERFACE, mapOf("Shuffle" to Variant(shuffle)))
                }
                dispatch { onSetShuffle(shuffle) }
            }
            "Rate" -> supportedRate(asDouble(value, propertyName))?.let { rate ->
                if (mutate { it.copy(rate = rate) }) {
                    emitPropertiesChanged(MprisSpec.PLAYER_INTERFACE, mapOf("Rate" to Variant(rate)))
                }
            }
            in playerProperties() -> throw PropertyReadOnly(propertyName)
            else -> throw UnknownProperty(propertyName)
        }
    }

    private fun property(interfaceName: String, propertyName: String): Variant<*> {
        val properties = when (interfaceName) {
            MprisSpec.ROOT_INTERFACE -> rootProperties()
            MprisSpec.PLAYER_INTERFACE -> playerProperties()
            else -> throw UnknownInterface(interfaceName)
        }
        return properties[propertyName] ?: throw UnknownProperty(propertyName)
    }

    private fun rootProperties(): Map<String, Variant<*>> = linkedMapOf(
        "Identity" to Variant(MprisSpec.IDENTITY),
        "DesktopEntry" to Variant(MprisSpec.DESKTOP_ENTRY),
        "CanRaise" to Variant(false),
        "CanQuit" to Variant(false),
        "CanSetFullscreen" to Variant(false),
        "Fullscreen" to Variant(false),
        "HasTrackList" to Variant(false),
        "SupportedUriSchemes" to Variant(emptyList<String>(), "as"),
        "SupportedMimeTypes" to Variant(listOf("audio/mpeg", "audio/mp4", "audio/ogg"), "as"),
    )

    private fun playerProperties(): Map<String, Variant<*>> {
        val current = _state.value
        return linkedMapOf(
            "PlaybackStatus" to Variant(current.status.dbusValue),
            "LoopStatus" to Variant(current.loopStatus.dbusValue),
            "Rate" to Variant(current.rate),
            "Shuffle" to Variant(current.shuffle),
            "Metadata" to Variant(MprisSpec.metadataVariants(current.metadata), "a{sv}"),
            "Volume" to Variant(current.volume),
            "Position" to Variant(current.positionMicros, "x"),
            "MinimumRate" to Variant(MprisSpec.MINIMUM_RATE),
            "MaximumRate" to Variant(MprisSpec.MAXIMUM_RATE),
            "CanGoNext" to Variant(current.canGoNext),
            "CanGoPrevious" to Variant(current.canGoPrevious),
            "CanPlay" to Variant(current.canPlay),
            "CanPause" to Variant(current.canPause),
            "CanSeek" to Variant(current.canSeek),
            "CanControl" to Variant(current.canControl),
        )
    }

    private fun applyVolume(volume: Double, notifyListener: Boolean): Boolean {
        if (!volume.isFinite()) return false
        val clamped = volume.coerceIn(0.0, 1.0)
        if (!mutate { it.copy(volume = clamped) }) return false
        emitPropertiesChanged(MprisSpec.PLAYER_INTERFACE, mapOf("Volume" to Variant(clamped)))
        if (notifyListener) dispatch { onSetVolume(clamped) }
        return true
    }

    private fun supportedRate(rate: Double): Double? =
        rate.takeIf { it.isFinite() && it in MprisSpec.MINIMUM_RATE..MprisSpec.MAXIMUM_RATE }

    private fun asDouble(value: Any?, propertyName: String): Double =
        (value as? Number)?.toDouble()
            ?: throw DBusExecutionException("$propertyName must be a double")

    private fun unwrap(value: Any?): Any? = (value as? Variant<*>)?.value ?: value

    private fun mutate(transform: (MprisPlaybackState) -> MprisPlaybackState): Boolean {
        synchronized(stateLock) {
            val current = _state.value
            val next = transform(current)
            if (next == current) return false
            _state.value = next
            return true
        }
    }

    private fun dispatch(command: suspend MprisCommandListener.() -> Unit) {
        val listener = commandListener ?: return
        scope.launch {
            try {
                listener.command()
            } catch (_: Exception) {
            }
        }
    }

    private fun emitPropertiesChanged(
        interfaceName: String,
        changed: Map<String, Variant<*>>,
        invalidated: List<String> = emptyList(),
    ) {
        if (changed.isEmpty() && invalidated.isEmpty()) return
        val active = bus ?: return
        ignoreFailure {
            synchronized(signalLock) {
                active.send(
                    PropertiesChanged(MprisSpec.OBJECT_PATH, interfaceName, changed, invalidated),
                )
            }
        }
    }

    private fun emitSeeked(positionMicros: Long) {
        val active = bus ?: return
        ignoreFailure {
            synchronized(signalLock) {
                active.send(MprisPlayer.Seeked(MprisSpec.OBJECT_PATH, positionMicros))
            }
        }
    }
}

private inline fun ignoreFailure(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
    }
}

internal interface MprisBus {
    val uniqueName: String?

    fun requestBusName(name: String)

    fun exportObject(path: String, obj: DBusInterface)

    fun releaseBusName(name: String)

    fun send(signal: DBusSignal)

    fun close()
}

internal fun interface MprisBusFactory {
    fun connect(): MprisBus
}

private object SessionMprisBusFactory : MprisBusFactory {
    override fun connect(): MprisBus = DbusMprisBus(
        DBusConnectionBuilder.forSessionBus().withShared(false).build(),
    )
}

private class DbusMprisBus(private val connection: DBusConnection) : MprisBus {
    override val uniqueName: String? get() = connection.uniqueName

    override fun requestBusName(name: String) = connection.requestBusName(name)

    override fun exportObject(path: String, obj: DBusInterface) = connection.exportObject(path, obj)

    override fun releaseBusName(name: String) = connection.releaseBusName(name)

    override fun send(signal: DBusSignal) = connection.sendMessage(signal)

    override fun close() = connection.disconnect()
}
