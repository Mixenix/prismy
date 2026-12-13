package io.prismy.core.music.innertube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlaylistBrowseTest {
    @Test
    fun `playlist ids are normalized to the VL browse prefix exactly once`() {
        assertEquals("VLPLabc", normalizePlaylistBrowseId("PLabc"))
        assertEquals("VLPLabc", normalizePlaylistBrowseId("VLPLabc"))
        assertEquals("VLOLAK5uy_abc", normalizePlaylistBrowseId("OLAK5uy_abc"))
        assertEquals("VLLM", normalizePlaylistBrowseId("LM"))
        assertEquals("VLRDCLAKabc", normalizePlaylistBrowseId("RDCLAKabc"))
        assertEquals("MPREb_abc", normalizePlaylistBrowseId("MPREb_abc"))
        assertEquals("FEmusic_liked_playlists", normalizePlaylistBrowseId("FEmusic_liked_playlists"))
    }

    @Test
    fun `twoColumn playlist page yields its header title and shelf tracks`() {
        val root = Json.parseToJsonElement(
            """
            {
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "secondaryContents": {
                    "sectionListRenderer": {
                      "contents": [
                        { "musicPlaylistShelfRenderer": { "contents": [
                          { "musicResponsiveListItemRenderer": {
                              "playlistItemData": { "videoId": "video123" },
                              "flexColumns": [
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Playlist song" }] } } },
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Artist • 3:12" }] } } }
                              ]
                          } }
                        ] } }
                      ]
                    }
                  }
                }
              },
              "header": { "musicDetailHeaderRenderer": { "title": { "runs": [{ "text": "My playlist" }] } } }
            }
            """.trimIndent(),
        ) as JsonObject

        assertEquals("My playlist", InnerTubeParsing.parseHeaderTitle(root))
        val tracks = InnerTubeParsing.parseSearchTracks(root)
        assertEquals(1, tracks.size)
        assertEquals("video123", tracks.single().videoId)
        assertTrue(tracks.single().title.contains("Playlist"))
    }
}
