package io.prismy.app.ui.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class ThemeMode { PLASMA_OVERDOSE, DARK, AMOLED, LIGHT }

data class ArtPalette(
    val primary: Color = Color(0xFFF5F5F7),
    val secondary: Color = Color(0xFFA1A1AA),
    val tertiary: Color = Color(0xFFFF4E45),
)

val LocalArtPalette = staticCompositionLocalOf<ArtPalette?> { null }

@Composable
fun PrismyTheme(
    mode: ThemeMode,
    dynamicPalette: ArtPalette?,
    content: @Composable () -> Unit,
) {
    val accent = dynamicPalette
    val scheme = when (mode) {
        ThemeMode.LIGHT -> {
            val background = Color(0xFFF7F7F8)
            val primary = accent?.primary?.let {
                ColorUtils.ensureContrast(ColorUtils.boostValue(it, 0.25f), background, ColorUtils.MIN_TEXT_CONTRAST)
            } ?: Color(0xFF141419)
            val secondary = accent?.secondary?.let {
                ColorUtils.ensureContrast(ColorUtils.boostValue(it, 0.25f), background, ColorUtils.MIN_TEXT_CONTRAST)
            } ?: Color(0xFF5F5F6A)
            val tertiary = accent?.tertiary?.let {
                ColorUtils.ensureContrast(ColorUtils.boostValue(it, 0.25f), background, ColorUtils.MIN_TEXT_CONTRAST)
            } ?: Color(0xFFD93A31)
            lightColorScheme(
                primary = primary,
                onPrimary = ColorUtils.readableInk(primary),
                primaryContainer = Color(0xFFE7E7EB),
                onPrimaryContainer = Color(0xFF141419),
                secondary = secondary,
                onSecondary = ColorUtils.readableInk(secondary),
                secondaryContainer = Color(0xFFEDEDF0),
                onSecondaryContainer = Color(0xFF141419),
                tertiary = tertiary,
                onTertiary = ColorUtils.readableInk(tertiary),
                background = background,
                onBackground = Color(0xFF141419),
                surface = Color(0xFFFFFFFF),
                onSurface = Color(0xFF141419),
                surfaceVariant = Color(0xFFEDEDF0),
                onSurfaceVariant = Color(0xFF5F5F6A),
                outline = Color(0xFF8A8A94),
                outlineVariant = Color(0xFFD5D5DC),
                inverseSurface = Color(0xFF26262C),
                inverseOnSurface = Color(0xFFF5F5F7),
                error = Color(0xFFB3261E),
                onError = Color.White,
            )
        }
        ThemeMode.PLASMA_OVERDOSE -> {
            val background = Color(0xFFF7F0FF)
            val surface = Color(0xFFFFFBFD)
            val elevated = Color(0xFFF3E8FF)
            val indigo = Color(0xFF4B32A8)
            val text = Color(0xFF2E1B75)
            val muted = Color(0xFF6956A8)
            val pink = Color(0xFFF4B8E4)
            val primary = ColorUtils.ensureContrast(Color(0xFF5538C8), background, ColorUtils.MIN_TEXT_CONTRAST)
            val secondary = accent?.secondary?.let {
                ColorUtils.ensureContrast(ColorUtils.mix(muted, it, 0.25f), background, ColorUtils.MIN_TEXT_CONTRAST)
            } ?: muted
            val tertiary = accent?.tertiary?.let {
                ColorUtils.ensureContrast(ColorUtils.mix(pink, it, 0.3f), background, ColorUtils.MIN_TEXT_CONTRAST)
            } ?: pink
            lightColorScheme(
                primary = primary,
                onPrimary = Color(0xFFFFFBFD),
                primaryContainer = Color(0xFFF6D2F0),
                onPrimaryContainer = text,
                secondary = secondary,
                onSecondary = Color(0xFFFFFBFD),
                secondaryContainer = Color(0xFFDDE8FF),
                onSecondaryContainer = text,
                tertiary = tertiary,
                onTertiary = text,
                background = background,
                onBackground = text,
                surface = surface,
                onSurface = text,
                surfaceVariant = elevated,
                onSurfaceVariant = ColorUtils.ensureContrast(muted, elevated, ColorUtils.MIN_TEXT_CONTRAST),
                outline = indigo,
                outlineVariant = Color(0xFFD9C6FF),
                inverseSurface = Color(0xFF2E1B75),
                inverseOnSurface = Color(0xFFFFFBFD),
                error = Color(0xFF9B1C4A),
                onError = Color(0xFFFFFBFD),
            )
        }
        ThemeMode.DARK, ThemeMode.AMOLED -> {
            val black = mode == ThemeMode.AMOLED
            val background = if (black) Color.Black else Color(0xFF0B0B0E)
            val surface = if (black) Color(0xFF101014) else Color(0xFF141419)
            val elevated = if (black) Color(0xFF16161B) else Color(0xFF1C1C23)
            val primary = accent?.primary?.let {
                ColorUtils.ensureContrast(ColorUtils.boostValue(it, 0.78f), background, ColorUtils.MIN_TEXT_CONTRAST)
            } ?: Color(0xFFF5F5F7)
            val secondary = accent?.secondary?.let {
                ColorUtils.ensureContrast(ColorUtils.boostValue(it, 0.68f), background, ColorUtils.MIN_TEXT_CONTRAST)
            } ?: Color(0xFFA1A1AA)
            val tertiary = accent?.tertiary?.let {
                ColorUtils.ensureContrast(ColorUtils.boostValue(it, 0.58f), background, ColorUtils.MIN_TEXT_CONTRAST)
            } ?: Color(0xFFFF4E45)
            darkColorScheme(
                primary = primary,
                onPrimary = ColorUtils.readableInk(primary),
                primaryContainer = elevated,
                onPrimaryContainer = Color(0xFFF5F5F7),
                secondary = secondary,
                onSecondary = ColorUtils.readableInk(secondary),
                secondaryContainer = elevated,
                onSecondaryContainer = Color(0xFFF5F5F7),
                tertiary = tertiary,
                onTertiary = ColorUtils.readableInk(tertiary),
                background = background,
                onBackground = Color(0xFFF5F5F7),
                surface = surface,
                onSurface = Color(0xFFF5F5F7),
                surfaceVariant = elevated,
                onSurfaceVariant = Color(0xFFA1A1AA),
                outline = Color(0xFF3A3A45),
                outlineVariant = Color(0xFF2A2A35),
                inverseSurface = Color(0xFF22222B),
                inverseOnSurface = Color(0xFFF5F5F7),
                error = Color(0xFFFFB4AB),
                onError = Color(0xFF3A0907),
            )
        }
    }
    val typography = Typography(
        displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Light, fontSize = 54.sp, letterSpacing = (-1.5).sp),
        headlineLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 34.sp, letterSpacing = (-0.4).sp),
        headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 26.sp),
        headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 22.sp),
        titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 20.sp),
        titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 17.sp),
        bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 15.sp, lineHeight = 21.sp),
        bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp, lineHeight = 19.sp),
        bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 12.sp, lineHeight = 16.sp),
        labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 13.sp),
        labelMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 12.sp),
        labelSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 11.sp),
    )
    val shapes = if (mode == ThemeMode.PLASMA_OVERDOSE) {
        Shapes(
            small = RoundedCornerShape(2.dp),
            medium = RoundedCornerShape(3.dp),
            large = RoundedCornerShape(4.dp),
            extraLarge = RoundedCornerShape(6.dp),
        )
    } else {
        Shapes()
    }
    CompositionLocalProvider(
        LocalArtPalette provides dynamicPalette,
        LocalContentColor provides scheme.onBackground,
    ) {
        MaterialTheme(colorScheme = scheme, typography = typography, shapes = shapes, content = content)
    }
}

@Composable
fun PrismBackground(
    palette: ArtPalette?,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val background = MaterialTheme.colorScheme.background
    val primary = palette?.primary ?: MaterialTheme.colorScheme.primary
    val tertiary = palette?.tertiary ?: MaterialTheme.colorScheme.tertiary
    Box(
        modifier = modifier
            .fillMaxSize()
            .then(
                Modifier.fillMaxSize(),
            ),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .then(
                    Modifier,
                ),
        )
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            drawRect(background)
            drawRect(
                Brush.radialGradient(
                    colors = listOf(primary.copy(alpha = 0.16f), Color.Transparent),
                    center = androidx.compose.ui.geometry.Offset(size.width * 0.82f, size.height * 0.05f),
                    radius = size.minDimension * 0.85f,
                ),
            )
            drawRect(
                Brush.radialGradient(
                    colors = listOf(tertiary.copy(alpha = 0.08f), Color.Transparent),
                    center = androidx.compose.ui.geometry.Offset(size.width * 0.12f, size.height * 0.95f),
                    radius = size.minDimension * 0.75f,
                ),
            )
        }
        content()
    }
}
