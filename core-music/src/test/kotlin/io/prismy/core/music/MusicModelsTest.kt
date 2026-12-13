package io.prismy.core.music

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ResolvedStreamTest {
    @Test
    fun `future expirations are valid`() {
        val stream = sampleStream(expiresAt = Instant.now().plusSeconds(600))

        assertFalse(stream.isExpired)
    }

    @Test
    fun `past expirations are expired`() {
        val stream = sampleStream(expiresAt = Instant.now().minusSeconds(1))

        assertTrue(stream.isExpired)
    }

    @Test
    fun `toString never prints the signed url`() {
        val stream = sampleStream(expiresAt = Instant.now().plusSeconds(600))

        assertFalse(stream.toString().contains("googlevideo"))
    }

    private fun sampleStream(expiresAt: Instant) = ResolvedStream(
        videoId = "dQw4w9WgXcQ",
        url = "https://rr1.googlevideo.com/videoplayback?signature=secret",
        expiresAt = expiresAt,
        mimeType = "audio/webm",
        codec = "opus",
        bitrateKbps = 128,
        contentLengthBytes = 3_500_000,
        itag = 251,
        source = StreamSource.INNERTUBE_ANDROID_VR,
    )
}

class TrackTest {
    @Test
    fun `artist line joins multiple artists`() {
        val track = Track(videoId = "id", title = "Song", artists = listOf("A", "B"))

        assertEquals("A, B", track.artistLine)
    }
}
