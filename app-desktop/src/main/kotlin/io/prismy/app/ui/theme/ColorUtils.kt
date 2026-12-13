package io.prismy.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure color arithmetic used by the theme, the backdrop and the palette extractor.
 *
 * Deliberately free of composition and Android classes: every function is safe to call from any
 * thread (including `Dispatchers.Default`) and from plain JUnit tests. Colors are opaque only
 * during theme construction; [mix] and [withAlpha] preserve alpha when it makes sense.
 */
object ColorUtils {

    /** WCAG 2.1 AA ratio for normal-size text. */
    const val MIN_TEXT_CONTRAST = 4.5f

    /** WCAG 2.1 AA ratio for large text and non-text UI boundaries. */
    const val MIN_LARGE_CONTRAST = 3.0f

    private val InkDark = Color(0xFF0A0A0F)
    private val InkLight = Color(0xFFFFFFFF)

    /** WCAG 2.1 relative luminance of [color] (0 = black, 1 = white). Alpha is ignored. */
    fun relativeLuminance(color: Color): Float = color.luminance()

    /** WCAG 2.1 contrast ratio between two colors, in `1..21`. Symmetric; alpha is ignored. */
    fun contrastRatio(foreground: Color, background: Color): Float {
        val first = relativeLuminance(foreground)
        val second = relativeLuminance(background)
        val lighter = max(first, second)
        val darker = min(first, second)
        return (lighter + 0.05f) / (darker + 0.05f)
    }

    /** `true` when [color] is dark enough that light ink reads better on it. */
    fun isDark(color: Color): Boolean = relativeLuminance(color) < 0.45f

    /** Near-black or pure white: the readable ink for [background] (never a mid grey). */
    fun readableInk(background: Color): Color =
        if (contrastRatio(InkDark, background) >= contrastRatio(InkLight, background)) InkDark else InkLight

    /** Linear blend: `0` returns [color], `1` returns [other]. */
    fun mix(color: Color, other: Color, fraction: Float): Color {
        val t = fraction.coerceIn(0f, 1f)
        return Color(
            red = color.red + (other.red - color.red) * t,
            green = color.green + (other.green - color.green) * t,
            blue = color.blue + (other.blue - color.blue) * t,
            alpha = color.alpha + (other.alpha - color.alpha) * t,
        )
    }

    /** [color] with its alpha replaced by [alpha] (clamped to `0..1`). */
    fun withAlpha(color: Color, alpha: Float): Color = color.copy(alpha = alpha.coerceIn(0f, 1f))

    /**
     * Nudges [color] toward white (dark backgrounds) or black (light backgrounds) until
     * [contrastRatio] against [background] reaches [minRatio]. The smallest sufficient blend is
     * returned, so accent hues survive adaptation. Already-legible colors are returned unchanged.
     */
    fun ensureContrast(
        color: Color,
        background: Color,
        minRatio: Float = MIN_TEXT_CONTRAST,
    ): Color {
        if (contrastRatio(color, background) >= minRatio) return color
        val target = if (isDark(background)) InkLight else InkDark
        var low = 0f
        var high = 1f
        var best = target
        repeat(SEARCH_STEPS) {
            val mid = (low + high) / 2f
            val candidate = mix(color, target, mid)
            if (contrastRatio(candidate, background) >= minRatio) {
                best = candidate
                high = mid
            } else {
                low = mid
            }
        }
        return best
    }

    /** Brightens dark chromatic colors just enough to be usable as an accent (`value >= minValue`). */
    fun boostValue(color: Color, minValue: Float): Color {
        val current = value(color)
        if (current <= 0.0001f || current >= minValue) return color
        val scale = minValue / current
        return Color(
            red = (color.red * scale).coerceIn(0f, 1f),
            green = (color.green * scale).coerceIn(0f, 1f),
            blue = (color.blue * scale).coerceIn(0f, 1f),
            alpha = color.alpha,
        )
    }

    /** Hue in degrees (`0..360`); grey colors report hue `0`. */
    fun hue(color: Color): Float {
        val red = color.red
        val green = color.green
        val blue = color.blue
        val maxChannel = max(red, max(green, blue))
        val minChannel = min(red, min(green, blue))
        val delta = maxChannel - minChannel
        if (delta <= EPSILON) return 0f
        val raw = when (maxChannel) {
            red -> 60f * (((green - blue) / delta).mod(6f))
            green -> 60f * ((blue - red) / delta + 2f)
            else -> 60f * ((red - green) / delta + 4f)
        }
        return (raw + 360f) % 360f
    }

    /** HSV saturation (`0..1`). */
    fun saturation(color: Color): Float {
        val maxChannel = max(color.red, max(color.green, color.blue))
        if (maxChannel <= EPSILON) return 0f
        val minChannel = min(color.red, min(color.green, color.blue))
        return (maxChannel - minChannel) / maxChannel
    }

    /** HSV value / brightness (`0..1`). */
    fun value(color: Color): Float = max(color.red, max(color.green, color.blue))

    /** Shortest angular distance between two hues, in degrees (`0..180`). */
    fun hueDistance(first: Float, second: Float): Float {
        val delta = abs(first - second) % 360f
        return if (delta > 180f) 360f - delta else delta
    }

    /** Rotates [color]'s hue by [degrees], keeping HSV saturation/value and alpha. */
    fun rotateHue(color: Color, degrees: Float): Color =
        fromHsv(hue(color) + degrees, saturation(color), value(color), color.alpha)

    /** Builds an sRGB [Color] from HSV components. Hue is wrapped; the rest is clamped. */
    fun fromHsv(hue: Float, saturation: Float, value: Float, alpha: Float = 1f): Color {
        val wrappedHue = ((hue % 360f) + 360f) % 360f
        val sat = saturation.coerceIn(0f, 1f)
        val bright = value.coerceIn(0f, 1f)
        val chroma = bright * sat
        val secondary = chroma * (1f - abs((wrappedHue / 60f).mod(2f) - 1f))
        val offset = bright - chroma
        val (red, green, blue) = when ((wrappedHue / 60f).toInt()) {
            0 -> Triple(chroma, secondary, 0f)
            1 -> Triple(secondary, chroma, 0f)
            2 -> Triple(0f, chroma, secondary)
            3 -> Triple(0f, secondary, chroma)
            4 -> Triple(secondary, 0f, chroma)
            else -> Triple(chroma, 0f, secondary)
        }
        return Color(red + offset, green + offset, blue + offset, alpha)
    }

    private const val EPSILON = 1e-6f
    private const val SEARCH_STEPS = 20
}
