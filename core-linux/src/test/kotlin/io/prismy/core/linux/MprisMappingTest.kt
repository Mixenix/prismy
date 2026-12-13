package io.prismy.core.linux

import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.types.Variant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MprisMappingTest {

    @Test
    fun `loop status maps both directions onto repeat mode names`() {
        assertEquals(MprisLoopStatus.NONE, MprisLoopStatus.fromRepeatModeName("OFF"))
        assertEquals(MprisLoopStatus.TRACK, MprisLoopStatus.fromRepeatModeName("one"))
        assertEquals(MprisLoopStatus.PLAYLIST, MprisLoopStatus.fromRepeatModeName("All"))
        assertEquals("None", MprisLoopStatus.NONE.dbusValue)
        assertEquals("Track", MprisLoopStatus.TRACK.dbusValue)
        assertEquals("Playlist", MprisLoopStatus.PLAYLIST.dbusValue)
        assertEquals("OFF", MprisLoopStatus.NONE.repeatModeName)
        assertEquals("ONE", MprisLoopStatus.TRACK.repeatModeName)
        assertEquals("ALL", MprisLoopStatus.PLAYLIST.repeatModeName)
        assertEquals(MprisLoopStatus.TRACK, MprisLoopStatus.fromDbusValue("Track"))
        assertNull(MprisLoopStatus.fromDbusValue("Repeat"))
    }

    @Test
    fun `unknown repeat mode falls back to none`() {
        assertEquals(MprisLoopStatus.NONE, MprisLoopStatus.fromRepeatModeName("unknown"))
    }

    @Test
    fun `track id becomes a valid object path`() {
        assertEquals("/org/prismy/track/dQw4w9WgXcQ", MprisSpec.trackObjectPath("dQw4w9WgXcQ").path)
        assertEquals("/org/prismy/track/video_42", MprisSpec.trackObjectPath("video/42").path)
        assertEquals(MprisSpec.NO_TRACK_PATH, MprisSpec.trackObjectPath(null).path)
        assertEquals(MprisSpec.NO_TRACK_PATH, MprisSpec.trackObjectPath("  ").path)
        assertEquals("/custom/track_1", MprisSpec.trackObjectPath("/custom/track_1").path)
        assertEquals("/org/prismy/track/abc_def", MprisSpec.trackObjectPath("/org/prismy/track/abc-def").path)
        assertTrue(MprisSpec.isObjectPath(MprisSpec.trackObjectPath("a b").path))
        assertFalse(MprisSpec.isObjectPath("not-a-path"))
        assertFalse(MprisSpec.isObjectPath("/trailing/"))
    }

    @Test
    fun `metadata converts to the mpris variant map`() {
        val metadata = MprisMetadata(
            trackId = "dQw4w9WgXcQ",
            title = "Synthetic Track",
            artists = listOf("Artist One", "Artist Two"),
            album = "Synthetic Album",
            artUrl = "https://example.test/art.png",
            lengthMicros = 210_000_000,
        )

        val variants = MprisSpec.metadataVariants(metadata)

        assertEquals(DBusPath("/org/prismy/track/dQw4w9WgXcQ"), variants["mpris:trackid"]?.value)
        assertEquals("Synthetic Track", variants["xesam:title"]?.value)
        assertEquals(listOf("Artist One", "Artist Two"), variants["xesam:artist"]?.value)
        assertEquals("as", variants["xesam:artist"]?.sig)
        assertEquals("Synthetic Album", variants["xesam:album"]?.value)
        assertEquals("https://example.test/art.png", variants["mpris:artUrl"]?.value)
        assertEquals(210_000_000L, variants["mpris:length"]?.value)
        assertEquals("x", variants["mpris:length"]?.sig)
    }

    @Test
    fun `empty metadata only carries the no track marker`() {
        val variants = MprisSpec.metadataVariants(MprisMetadata())

        assertEquals(setOf("mpris:trackid"), variants.keys)
        assertEquals(DBusPath(MprisSpec.NO_TRACK_PATH), variants["mpris:trackid"]?.value)
    }

    @Test
    fun `metadata round trips through dbus variants`() {
        val metadata = MprisMetadata(
            trackId = "/custom/track_1",
            title = "Title",
            artists = listOf("A"),
            album = "Album",
            artUrl = "https://example.test/cover.png",
            lengthMicros = 42,
        )

        assertEquals(metadata, MprisSpec.metadataFromVariants(MprisSpec.metadataVariants(metadata)))
    }

    @Test
    fun `artist list accepts an empty array`() {
        val variants = mapOf<String, Variant<*>>(
            "xesam:artist" to Variant(emptyList<String>(), "as"),
        )

        assertEquals(emptyList(), MprisSpec.metadataFromVariants(variants).artists)
    }
}
