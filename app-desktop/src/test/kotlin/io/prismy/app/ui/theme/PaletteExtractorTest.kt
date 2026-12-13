package io.prismy.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Color as SkiaColor
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertTrue

class PaletteExtractorTest {
    private fun bitmap(color: Int, transparent: Boolean = false) =
        Surface.makeRasterN32Premul(32, 32).also { surface ->
            val paint = Paint().apply { this.color = if (transparent) SkiaColor.TRANSPARENT else color }
            surface.canvas.drawPaint(paint)
        }.makeImageSnapshot().toComposeImageBitmap()

    @Test
    fun `extracts a saturated dominant color`() {
        val palette = PaletteExtractor.extract(bitmap(SkiaColor.makeRGB(210, 40, 60)))
        assertTrue(palette.primary.red > palette.primary.green)
        assertTrue(palette.primary.red > palette.primary.blue)
    }

    @Test
    fun `transparent image falls back to a valid palette`() {
        val palette = PaletteExtractor.extract(bitmap(SkiaColor.TRANSPARENT, transparent = true))
        assertTrue(palette.primary.alpha > 0f)
        assertTrue(palette.secondary.alpha > 0f)
        assertTrue(palette.tertiary.alpha > 0f)
    }

    @Test
    fun `different images produce different accents`() {
        val red = PaletteExtractor.extract(bitmap(SkiaColor.makeRGB(200, 20, 40)))
        val blue = PaletteExtractor.extract(bitmap(SkiaColor.makeRGB(20, 60, 210)))
        assertTrue(red.primary != blue.primary)
    }
}
