package io.prismy.core.linux

import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.TypeRef
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.DBusProperties
import org.freedesktop.dbus.annotations.DBusProperty
import org.freedesktop.dbus.annotations.DBusProperty.Access
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.Variant

interface DbusStringListType : TypeRef<List<String>>

interface DbusVariantMapType : TypeRef<Map<String, Variant<*>>>

@DBusInterfaceName(MprisSpec.ROOT_INTERFACE)
@DBusProperties(
    value = [
        DBusProperty(name = "Identity", type = String::class, access = Access.READ),
        DBusProperty(name = "DesktopEntry", type = String::class, access = Access.READ),
        DBusProperty(name = "CanRaise", type = Boolean::class, access = Access.READ),
        DBusProperty(name = "CanQuit", type = Boolean::class, access = Access.READ),
        DBusProperty(name = "CanSetFullscreen", type = Boolean::class, access = Access.READ),
        DBusProperty(name = "Fullscreen", type = Boolean::class, access = Access.READ),
        DBusProperty(name = "HasTrackList", type = Boolean::class, access = Access.READ),
        DBusProperty(name = "SupportedUriSchemes", type = DbusStringListType::class, access = Access.READ),
        DBusProperty(name = "SupportedMimeTypes", type = DbusStringListType::class, access = Access.READ),
    ],
)
interface MprisRoot : DBusInterface {
    fun Raise()
}

@DBusInterfaceName(MprisSpec.PLAYER_INTERFACE)
@DBusProperties(
    value = [
        DBusProperty(name = "PlaybackStatus", type = String::class, access = Access.READ),
        DBusProperty(name = "LoopStatus", type = String::class, access = Access.READ_WRITE),
        DBusProperty(name = "Rate", type = Double::class, access = Access.READ_WRITE),
        DBusProperty(name = "Shuffle", type = Boolean::class, access = Access.READ_WRITE),
        DBusProperty(name = "Metadata", type = DbusVariantMapType::class, access = Access.READ),
        DBusProperty(name = "Volume", type = Double::class, access = Access.READ_WRITE),
        DBusProperty(name = "Position", type = Long::class, access = Access.READ),
        DBusProperty(name = "MinimumRate", type = Double::class, access = Access.READ),
        DBusProperty(name = "MaximumRate", type = Double::class, access = Access.READ),
        DBusProperty(name = "CanGoNext", type = Boolean::class, access = Access.READ),
        DBusProperty(name = "CanGoPrevious", type = Boolean::class, access = Access.READ),
        DBusProperty(name = "CanPlay", type = Boolean::class, access = Access.READ),
        DBusProperty(name = "CanPause", type = Boolean::class, access = Access.READ),
        DBusProperty(name = "CanSeek", type = Boolean::class, access = Access.READ),
        DBusProperty(name = "CanControl", type = Boolean::class, access = Access.READ),
    ],
)
interface MprisPlayer : DBusInterface {
    fun Next()

    fun Previous()

    fun Pause()

    fun PlayPause()

    fun Stop()

    fun Play()

    fun Seek(offsetMicros: Long)

    fun SetPosition(trackId: DBusPath, positionMicros: Long)

    class Seeked(path: String, positionMicros: Long) : DBusSignal(path, positionMicros)
}
