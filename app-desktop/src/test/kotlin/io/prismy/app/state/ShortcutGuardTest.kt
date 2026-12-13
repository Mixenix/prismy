package io.prismy.app.state

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShortcutGuardTest {
    @Test
    fun `shortcuts are disabled while a dialog is open`() {
        val guard = ShortcutGuard(dialogOpen = true, textInputFocused = false)
        assertFalse(guard.allowsSpacePlayPause())
        assertFalse(guard.allowsSearchFocus())
        assertFalse(guard.allowsEscapeNavigation())
    }

    @Test
    fun `shortcuts are disabled while text input is focused`() {
        val guard = ShortcutGuard(dialogOpen = false, textInputFocused = true)
        assertFalse(guard.allowsSpacePlayPause())
        assertFalse(guard.allowsSearchFocus())
        assertFalse(guard.allowsEscapeNavigation())
    }

    @Test
    fun `shortcuts work outside text input and dialogs`() {
        val guard = ShortcutGuard(dialogOpen = false, textInputFocused = false)
        assertTrue(guard.allowsSpacePlayPause())
        assertTrue(guard.allowsSearchFocus())
        assertTrue(guard.allowsEscapeNavigation())
    }
}
