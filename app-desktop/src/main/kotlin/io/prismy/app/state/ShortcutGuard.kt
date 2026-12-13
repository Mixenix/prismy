package io.prismy.app.state

/**
 * Window-level shortcuts must never compete with text editing or with a native dialog.
 * Editing keys (Backspace/Delete/arrows/Shift+arrows/Space/Ctrl+A/C/V/X) are always left to
 * the focused Compose text field; this guard only governs our own Space/Ctrl+K/Esc handling.
 */
data class ShortcutGuard(
    val dialogOpen: Boolean,
    val textInputFocused: Boolean,
) {
    val allowsWindowShortcuts: Boolean
        get() = !dialogOpen && !textInputFocused

    fun allowsSpacePlayPause(): Boolean = allowsWindowShortcuts

    fun allowsSearchFocus(): Boolean = allowsWindowShortcuts

    fun allowsEscapeNavigation(): Boolean = allowsWindowShortcuts
}
