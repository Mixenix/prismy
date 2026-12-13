package io.prismy.app.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
fun NowPlayingBackdrop(
    palette: ArtPalette?,
    cover: ImageBitmap?,
    modifier: Modifier = Modifier,
) {
    val primary by animateColorAsState(palette?.primary ?: MaterialTheme.colorScheme.primary)
    val secondary by animateColorAsState(palette?.secondary ?: MaterialTheme.colorScheme.secondary)
    val tertiary by animateColorAsState(palette?.tertiary ?: MaterialTheme.colorScheme.tertiary)
    val black = MaterialTheme.colorScheme.background.compositeOverBlack()
    val transition = rememberInfiniteTransition(label = "backdrop")
    val drift by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(18_000), repeatMode = androidx.compose.animation.core.RepeatMode.Reverse),
        label = "drift",
    )
    Box(modifier.fillMaxSize().background(black)) {
        if (cover != null) {
            Image(
                bitmap = cover,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(70.dp)
                    .background(Color.Black.copy(alpha = 0.2f)),
                contentScale = ContentScale.Crop,
                alpha = 0.55f,
            )
        }
        Canvas(Modifier.fillMaxSize()) {
            drawRect(
                Brush.verticalGradient(
                    colors = listOf(
                        primary.copy(alpha = 0.42f),
                        black.copy(alpha = 0.35f),
                        black.copy(alpha = 0.94f),
                    ),
                ),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(secondary.copy(alpha = 0.32f), Color.Transparent),
                ),
                radius = size.minDimension * (0.55f + drift * 0.12f),
                center = androidx.compose.ui.geometry.Offset(size.width * (0.82f - drift * 0.06f), size.height * 0.12f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(tertiary.copy(alpha = 0.22f), Color.Transparent),
                ),
                radius = size.minDimension * 0.7f,
                center = androidx.compose.ui.geometry.Offset(size.width * 0.12f, size.height * (0.7f + drift * 0.08f)),
            )
            drawRect(
                Brush.verticalGradient(
                    listOf(Color.Transparent, black.copy(alpha = 0.72f)),
                    startY = size.height * 0.55f,
                ),
            )
        }
    }
}

@Composable
fun MiniPlayerAccent(palette: ArtPalette?, modifier: Modifier = Modifier) {
    val primary by animateColorAsState(palette?.primary ?: MaterialTheme.colorScheme.primary)
    Box(
        modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(
                Brush.horizontalGradient(
                    listOf(primary.copy(alpha = 0.1f), primary, primary.copy(alpha = 0.1f)),
                ),
            ),
    )
}

private fun Color.compositeOverBlack(): Color = Color(
    red = red * alpha,
    green = green * alpha,
    blue = blue * alpha,
    alpha = 1f,
)
