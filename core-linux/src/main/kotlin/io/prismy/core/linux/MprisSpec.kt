package io.prismy.core.linux

import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.types.Variant

object MprisSpec {
    const val BUS_NAME = "org.mpris.MediaPlayer2.prismy"
    const val OBJECT_PATH = "/org/mpris/MediaPlayer2"
    const val ROOT_INTERFACE = "org.mpris.MediaPlayer2"
    const val PLAYER_INTERFACE = "org.mpris.MediaPlayer2.Player"
    const val NO_TRACK_PATH = "/org/mpris/MediaPlayer2/TrackList/NoTrack"

    const val IDENTITY = "Prismy"
    const val DESKTOP_ENTRY = "prismy"
    const val MINIMUM_RATE = 1.0
    const val MAXIMUM_RATE = 1.0

    fun trackObjectPath(trackId: String?): DBusPath {
        val candidate = trackId?.trim().orEmpty()
        if (candidate.isEmpty()) return DBusPath(NO_TRACK_PATH)
        if (isObjectPath(candidate)) return DBusPath(candidate)
        if (candidate.startsWith("/")) {
            val segments = candidate.split('/').drop(1).filter { it.isNotEmpty() }
            if (segments.isNotEmpty()) {
                val sanitized = "/" + segments.joinToString("/") { it.sanitizedSegment() }
                if (isObjectPath(sanitized)) return DBusPath(sanitized)
            }
        }
        val segment = candidate.sanitizedSegment().ifEmpty { "unknown" }
        return DBusPath("/org/prismy/track/$segment")
    }

    fun isObjectPath(value: String): Boolean {
        if (!value.startsWith("/")) return false
        if (value == "/") return true
        if (value.endsWith("/")) return false
        return value.substring(1).split('/').all { segment ->
            segment.isNotEmpty() && segment.all { it.isObjectPathChar() }
        }
    }

    internal fun metadataVariants(metadata: MprisMetadata): Map<String, Variant<*>> = buildMap {
        put("mpris:trackid", Variant(trackObjectPath(metadata.trackId)))
        metadata.title?.takeIf { it.isNotEmpty() }?.let { put("xesam:title", Variant(it)) }
        if (metadata.artists.isNotEmpty()) {
            put("xesam:artist", Variant(metadata.artists.toList(), "as"))
        }
        metadata.album?.takeIf { it.isNotEmpty() }?.let { put("xesam:album", Variant(it)) }
        metadata.artUrl?.takeIf { it.isNotEmpty() }?.let { put("mpris:artUrl", Variant(it)) }
        metadata.lengthMicros?.takeIf { it >= 0 }?.let { put("mpris:length", Variant(it, "x")) }
    }

    internal fun metadataFromVariants(values: Map<String, Variant<*>>): MprisMetadata {
        fun raw(name: String): Any? = values[name]?.value

        val track = when (val value = raw("mpris:trackid")) {
            is DBusPath -> value.path
            is String -> value
            else -> null
        }
        val artists = (raw("xesam:artist") as? List<*>)
            ?.filterIsInstance<String>()
            .orEmpty()
        return MprisMetadata(
            trackId = track?.takeUnless { it == NO_TRACK_PATH },
            title = raw("xesam:title") as? String,
            artists = artists,
            album = raw("xesam:album") as? String,
            artUrl = raw("mpris:artUrl") as? String,
            lengthMicros = (raw("mpris:length") as? Number)?.toLong(),
        )
    }

    private fun Char.isObjectPathChar(): Boolean =
        this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' || this == '_'

    private fun String.sanitizedSegment(): String =
        map { if (it.isObjectPathChar()) it else '_' }.joinToString(separator = "")
}
