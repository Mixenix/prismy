package io.prismy.app.ui.screens

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import io.prismy.core.lyrics.Lyrics

/**
 * Text-unit arithmetic must never touch an unspecified TextUnit: Material3 Typography styles
 * can omit lineHeight, and `TextUnit.Unspecified * 1.6f` throws IllegalArgumentException.
 */
internal fun plainLyricsLineHeight(style: TextStyle): TextUnit =
    if (style.lineHeight.isSpecified) style.lineHeight * 1.6f else 28.sp

internal fun plainLyricsText(lyrics: Lyrics?): String {
    if (lyrics == null) return "Текст для этого трека не найден"
    return lyrics.plainText?.takeIf { it.isNotBlank() }
        ?: lyrics.lines.joinToString("\n") { it.text }.takeIf { it.isNotBlank() }
        ?: "Текст для этого трека не найден"
}
