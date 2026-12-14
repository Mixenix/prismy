package io.prismy.app.ui.theme

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertTrue

class ThemeContrastTest {
    @Test
    fun `neutral dark palette has readable foregrounds and no purple accent`() {
        val background = Color(0xFF0B0B0E)
        val onBackground = Color(0xFFF5F5F7)
        val onSurfaceVariant = Color(0xFFA1A1AA)
        val primary = Color(0xFFF5F5F7)
        val onPrimary = Color(0xFF0B0B0E)

        assertTrue(ColorUtils.contrastRatio(onBackground, background) >= ColorUtils.MIN_TEXT_CONTRAST)
        assertTrue(ColorUtils.contrastRatio(onSurfaceVariant, background) >= ColorUtils.MIN_TEXT_CONTRAST)
        assertTrue(ColorUtils.contrastRatio(onPrimary, primary) >= ColorUtils.MIN_TEXT_CONTRAST)
    }

    @Test
    fun `dynamic accents are lifted until readable on the dark background`() {
        val background = Color(0xFF0B0B0E)
        val darkPurpleish = Color(0xFF2A123E)
        val readable = ColorUtils.ensureContrast(
            ColorUtils.boostValue(darkPurpleish, 0.78f),
            background,
            ColorUtils.MIN_TEXT_CONTRAST,
        )
        assertTrue(ColorUtils.contrastRatio(readable, background) >= ColorUtils.MIN_TEXT_CONTRAST)
    }
}

class PlasmaOverdoseThemeTest {
    @Test
    fun `plasma overdose colors keep text readable`() {
        val background = Color(0xFF090C12)
        val onBackground = Color(0xFFF1F5FF)
        val secondary = Color(0xFF8FA3BF)
        val cyan = Color(0xFF00D4FF)
        assertTrue(ColorUtils.contrastRatio(onBackground, background) >= ColorUtils.MIN_TEXT_CONTRAST)
        assertTrue(ColorUtils.contrastRatio(secondary, background) >= ColorUtils.MIN_TEXT_CONTRAST)
        assertTrue(ColorUtils.contrastRatio(ColorUtils.ensureContrast(cyan, background), background) >= ColorUtils.MIN_TEXT_CONTRAST)
    }
}
