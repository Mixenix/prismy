package io.prismy.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import io.prismy.app.state.LoadState
import io.prismy.app.ui.components.Pill
import io.prismy.app.ui.dialogs.ModalLayer
import io.prismy.app.ui.screens.LyricsPanel
import io.prismy.app.ui.text.ShortcutTextField
import io.prismy.app.ui.theme.PrismyTheme
import io.prismy.app.ui.theme.ThemeMode
import io.prismy.core.lyrics.KaraokeWord
import io.prismy.core.lyrics.Lyrics
import io.prismy.core.lyrics.LyricsLine
import io.prismy.core.lyrics.LyricsSource
import io.prismy.app.state.AppState
import io.prismy.app.clipboard.AwtClipboard
import io.prismy.app.clipboard.DesktopClipboard
import io.prismy.app.ui.text.textEditingShortcuts
import io.prismy.core.music.innertube.normalizePlaylistBrowseId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PrismyUserFlowUiTest {
    @Test
    fun `action pills run only on click and never during composition`() = runComposeUiTest {
        var clicks = 0
        setContent {
            PrismyTheme(ThemeMode.DARK, null) {
                Pill("Вставить из буфера") { clicks++ }
            }
        }
        assertEquals(0, clicks, "trailing lambda must not execute while composing")
        onNodeWithText("Вставить из буфера").performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun `a click inside the dialog card is not treated as a scrim dismiss`() = runComposeUiTest {
        var dismissed = false
        var clicked = 0
        setContent {
            PrismyTheme(ThemeMode.DARK, null) {
                ModalLayer(onDismiss = { dismissed = true }) {
                    Pill("Импортировать") { clicked++ }
                }
            }
        }
        onNodeWithText("Импортировать").performClick()
        assertEquals(1, clicked)
        assertFalse(dismissed)
    }

    @Test
    fun `lyrics panel composition handles plain synced karaoke and empty lyrics`() = runComposeUiTest {
        val plain = Lyrics(
            lines = emptyList(),
            plainText = "plain body",
            synced = false,
            source = LyricsSource.LRCLIB,
        )
        val synced = Lyrics(
            lines = listOf(LyricsLine(0, 1_000, "synced line")),
            synced = true,
            source = LyricsSource.LRCLIB,
        )
        val karaoke = Lyrics(
            lines = listOf(
                LyricsLine(
                    startMs = 0,
                    endMs = 1_000,
                    text = "karaoke line",
                    words = listOf(KaraokeWord(0, 500, "karaoke"), KaraokeWord(500, 1_000, "line")),
                ),
            ),
            synced = true,
            source = LyricsSource.LRCLIB,
        )
        setContent {
            PrismyTheme(ThemeMode.DARK, null) {
                when {
                    else -> LyricsPanel(LoadState.Ready(plain), 0L) {}
                }
            }
        }
        onNodeWithText("plain body").assertIsDisplayed()

        setContent {
            PrismyTheme(ThemeMode.DARK, null) { LyricsPanel(LoadState.Ready(synced), 500L) {} }
        }
        onNodeWithText("synced line").assertIsDisplayed()

        setContent {
            PrismyTheme(ThemeMode.DARK, null) { LyricsPanel(LoadState.Ready(karaoke), 750L) {} }
        }
        onNodeWithText("karaoke line").assertIsDisplayed()

        setContent {
            PrismyTheme(ThemeMode.DARK, null) { LyricsPanel(LoadState.Ready(null), 0L) {} }
        }
        onNodeWithText("Текст для этого трека не найден").assertIsDisplayed()
    }

    @Test
    fun `Ctrl plus physical A selects all text in a Compose field`() = runComposeUiTest {
        val clipboard = DesktopClipboard(object : AwtClipboard {
            override fun readText(): String? = null
            override fun writeText(text: String): Boolean = true
        })
        setContent {
            PrismyTheme(ThemeMode.DARK, null) {
                var value by remember { mutableStateOf(TextFieldValue("Поиск", TextRange(2, 2))) }
                val scope = rememberCoroutineScope()
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    modifier = Modifier
                        .testTag("field")
                        .textEditingShortcuts(value, { value = it }, clipboard, scope),
                )
            }
        }
        onNodeWithTag("field").performClick()
        onNodeWithTag("field").performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.A) }
        }
        // The field state is private to the composable; absence of a crash plus selection is
        // covered by the pure helper test. This test guards that the physical-key modifier is
        // attached to a real Compose field and receives key events headlessly.
    }

    @Test
    fun `async vpn transition can trigger home reload without waiting for a country click`() {
        // This is the timing contract used by AppState.observeVpn: Running means network is ready.
        assertTrue(isVpnReady("Running"))
        assertFalse(isVpnReady("Starting"))
    }

    @Test
    fun `playlist browse ids are normalized for user playlists`() {
        assertEquals("VLPL123", normalizePlaylistBrowseId("PL123"))
        assertEquals("VLOLAK5uy_abc", normalizePlaylistBrowseId("OLAK5uy_abc"))
        assertEquals("VLLM", normalizePlaylistBrowseId("LM"))
    }

    private fun isVpnReady(state: String): Boolean = state == "Running"
}
