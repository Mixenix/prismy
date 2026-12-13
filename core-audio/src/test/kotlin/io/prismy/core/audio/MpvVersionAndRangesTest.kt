package io.prismy.core.audio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MpvVersionTest {

    @Test
    fun `parses release version from mpv version output`() {
        val version = MpvVersion.parse(readResource("mpv/version-0.38.0.txt"))

        assertEquals(MpvVersion(0, 38, 0), version)
        assertTrue(version!!.usesLoadfileIndexArgument)
    }

    @Test
    fun `parses pre 0_38 version without the loadfile index argument`() {
        val version = MpvVersion.parse(readResource("mpv/version-0.37.0.txt"))

        assertEquals(MpvVersion(0, 37, 0), version)
        assertFalse(version!!.usesLoadfileIndexArgument)
    }

    @Test
    fun `later releases keep the new loadfile signature`() {
        val version = MpvVersion.parse("mpv v0.42.0 Copyright © 2000-2026 mpv/MPlayer/mplayer2 projects")

        assertEquals(MpvVersion(0, 42, 0), version)
        assertTrue(version!!.usesLoadfileIndexArgument)
    }

    @Test
    fun `unparsable output yields null`() {
        assertNull(MpvVersion.parse("not an mpv build"))
    }

    @Test
    fun `version ordering compares major minor and patch`() {
        assertTrue(MpvVersion(0, 37, 1) < MpvVersion(0, 38, 0))
        assertTrue(MpvVersion(1, 0, 0) > MpvVersion(0, 99, 99))
        assertEquals(0, MpvVersion(0, 38, 0).compareTo(MpvVersion(0, 38, 0)))
    }

    @Test
    fun `loadfile without start position is version independent`() {
        val url = "http://127.0.0.1:4321/stream/abc?ext=webm"

        assertEquals(
            listOf("loadfile", url, "replace"),
            MpvLoadfile.command(MpvVersion(0, 37, 0), url),
        )
        assertEquals(
            listOf("loadfile", url, "replace"),
            MpvLoadfile.command(MpvVersion(0, 38, 0), url),
        )
    }

    @Test
    fun `loadfile passes options as third argument before mpv 0_38`() {
        val url = "http://127.0.0.1:4321/stream/abc?ext=webm"

        assertEquals(
            listOf("loadfile", url, "replace", "start=5"),
            MpvLoadfile.command(MpvVersion(0, 37, 0), url, startAtMs = 5_000),
        )
    }

    @Test
    fun `loadfile passes index and options after mpv 0_38`() {
        val url = "http://127.0.0.1:4321/stream/abc?ext=webm"

        assertEquals(
            listOf("loadfile", url, "replace", -1, "start=5"),
            MpvLoadfile.command(MpvVersion(0, 38, 0), url, startAtMs = 5_000),
        )
    }

    @Test
    fun `start option keeps millisecond precision without trailing zeros`() {
        assertEquals("start=1.5", MpvLoadfile.startOptions(1_500))
        assertEquals("start=1.234", MpvLoadfile.startOptions(1_234))
        assertEquals("start=61", MpvLoadfile.startOptions(61_000))
        assertNull(MpvLoadfile.startOptions(0))
        assertNull(MpvLoadfile.startOptions(-5))
    }
}

class MpvAudioFiltersTest {

    @Test
    fun `flat disabled chain is empty`() {
        assertEquals("", MpvAudioFilters.build(EqualizerSettings()))
    }

    @Test
    fun `equalizer emits one lavfi entry per non zero band`() {
        val settings = EqualizerSettings(
            enabled = true,
            bands = listOf(
                EqBand(1_000, 3f),
                EqBand(2_000, -2.5f),
                EqBand(4_000, 0f),
            ),
        )

        assertEquals(
            "lavfi=[equalizer=f=1000:width_type=o:width=2:g=3]," +
                "lavfi=[equalizer=f=2000:width_type=o:width=2:g=-2.5]",
            MpvAudioFilters.build(settings),
        )
    }

    @Test
    fun `normalization and pitch append in chain order`() {
        val settings = EqualizerSettings(
            enabled = true,
            bands = listOf(EqBand(125, 4f)),
        )

        assertEquals(
            "lavfi=[equalizer=f=125:width_type=o:width=2:g=4],lavfi=[loudnorm],rubberband=pitch-scale=1.05",
            MpvAudioFilters.build(settings, pitch = 1.05, normalization = true),
        )
    }

    @Test
    fun `normalization alone uses lavfi wrapper`() {
        assertEquals("lavfi=[loudnorm]", MpvAudioFilters.build(EqualizerSettings(), normalization = true))
    }
}

class StreamMimeTypesTest {

    @Test
    fun `audio mime types map to cache file extensions`() {
        assertEquals("webm", StreamMimeTypes.extensionFor("audio/webm"))
        assertEquals("webm", StreamMimeTypes.extensionFor("audio/webm; codecs=opus"))
        assertEquals("m4a", StreamMimeTypes.extensionFor("audio/mp4"))
        assertEquals("mp3", StreamMimeTypes.extensionFor("audio/mpeg"))
        assertEquals("ogg", StreamMimeTypes.extensionFor("application/ogg"))
        assertEquals("mp4", StreamMimeTypes.extensionFor("video/mp4"))
    }

    @Test
    fun `unknown mime type falls back to a sanitized hint`() {
        assertEquals("webm", StreamMimeTypes.extensionFor(null, fallback = "WEBM"))
        assertEquals("bin", StreamMimeTypes.extensionFor("application/x-unknown", fallback = "??"))
        assertEquals("bin", StreamMimeTypes.extensionFor(null))
    }
}

class HttpRangesTest {

    @Test
    fun `parses closed open and suffix ranges`() {
        assertEquals(RequestedRange(100, 199, null), HttpRanges.parse("bytes=100-199"))
        assertEquals(RequestedRange(100, null, null), HttpRanges.parse("bytes=100-"))
        assertEquals(RequestedRange(null, null, 500), HttpRanges.parse("bytes=-500"))
        assertEquals(RequestedRange(0, null, null), HttpRanges.parse("Bytes=0-"))
    }

    @Test
    fun `ignores invalid or multi range headers`() {
        assertNull(HttpRanges.parse(null))
        assertNull(HttpRanges.parse("items=0-1"))
        assertNull(HttpRanges.parse("bytes=0-1,4-5"))
        assertNull(HttpRanges.parse("bytes=abc-"))
        assertNull(HttpRanges.parse("bytes=10-5"))
        assertNull(HttpRanges.parse("bytes=-0"))
    }

    @Test
    fun `resolves ranges against a known total length`() {
        assertEquals(ResolvedRange(0, 999), HttpRanges.parse("bytes=0-")!!.resolve(1_000))
        assertEquals(ResolvedRange(900, 999), HttpRanges.parse("bytes=900-5000")!!.resolve(1_000))
        assertEquals(ResolvedRange(900, 999), HttpRanges.parse("bytes=-100")!!.resolve(1_000))
        assertNull(HttpRanges.parse("bytes=1000-")!!.resolve(1_000))
    }

    @Test
    fun `closed ranges resolve without a total length`() {
        assertEquals(ResolvedRange(10, 20), HttpRanges.parse("bytes=10-20")!!.resolve(null))
        assertNull(HttpRanges.parse("bytes=10-")!!.resolve(null))
        assertNull(HttpRanges.parse("bytes=-10")!!.resolve(null))
    }
}
