package io.prismy.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

enum class PrismIcon {
    HOME, SEARCH, LIBRARY, OFFLINE, SETTINGS,
    PLAY, PAUSE, PREVIOUS, NEXT, HEART, HEART_FILLED,
    DOWNLOAD, MORE, CLOSE, REFRESH, VOLUME, QUEUE, LYRICS,
    VPN, CHEVRON_DOWN, CHEVRON_LEFT, CHECK, SHUFFLE, REPEAT,
}

@Composable
fun PrismIcon(
    icon: PrismIcon,
    modifier: Modifier = Modifier,
    tint: Color = Color.Unspecified,
    filled: Boolean = false,
) {
    Canvas(modifier = modifier) {
        val color = if (tint == Color.Unspecified) Color.White else tint
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.075f, cap = StrokeCap.Round)
        fun p(x: Float, y: Float) = Offset(w * x, h * y)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(color, p(x1, y1), p(x2, y2), strokeWidth = stroke.width, cap = StrokeCap.Round)
        fun triangle(points: List<Pair<Float, Float>>, fill: Boolean = true) {
            val path = Path().apply {
                moveTo(w * points[0].first, h * points[0].second)
                points.drop(1).forEach { lineTo(w * it.first, h * it.second) }
                close()
            }
            if (fill) drawPath(path, color) else drawPath(path, color, style = stroke)
        }
        when (icon) {
            PrismIcon.HOME -> {
                line(0.18f, 0.47f, 0.5f, 0.20f)
                line(0.5f, 0.20f, 0.82f, 0.47f)
                line(0.25f, 0.43f, 0.25f, 0.80f)
                line(0.25f, 0.80f, 0.75f, 0.80f)
                line(0.75f, 0.43f, 0.75f, 0.80f)
                line(0.42f, 0.80f, 0.42f, 0.60f)
                line(0.42f, 0.60f, 0.58f, 0.60f)
                line(0.58f, 0.60f, 0.58f, 0.80f)
            }
            PrismIcon.SEARCH -> {
                drawCircle(color, radius = w * 0.25f, center = p(0.43f, 0.42f), style = stroke)
                line(0.62f, 0.62f, 0.82f, 0.82f)
            }
            PrismIcon.LIBRARY -> {
                line(0.22f, 0.22f, 0.22f, 0.80f)
                line(0.36f, 0.18f, 0.36f, 0.80f)
                line(0.52f, 0.24f, 0.52f, 0.80f)
                line(0.68f, 0.30f, 0.78f, 0.80f)
                line(0.52f, 0.24f, 0.78f, 0.80f)
            }
            PrismIcon.OFFLINE -> {
                line(0.5f, 0.15f, 0.5f, 0.62f)
                line(0.32f, 0.45f, 0.5f, 0.63f)
                line(0.68f, 0.45f, 0.5f, 0.63f)
                line(0.20f, 0.82f, 0.80f, 0.82f)
            }
            PrismIcon.SETTINGS -> {
                drawCircle(color, radius = w * 0.24f, center = center, style = stroke)
                drawCircle(color, radius = w * 0.09f, center = center)
                repeat(8) { index ->
                    val angle = Math.toRadians(index * 45.0)
                    val start = p(0.5f + 0.29f * Math.cos(angle).toFloat(), 0.5f + 0.29f * Math.sin(angle).toFloat())
                    val end = p(0.5f + 0.40f * Math.cos(angle).toFloat(), 0.5f + 0.40f * Math.sin(angle).toFloat())
                    drawLine(color, start, end, strokeWidth = stroke.width, cap = StrokeCap.Round)
                }
            }
            PrismIcon.PLAY -> triangle(listOf(0.30f to 0.18f, 0.82f to 0.50f, 0.30f to 0.82f))
            PrismIcon.PAUSE -> {
                drawRoundRect(color, topLeft = p(0.28f, 0.20f), size = Size(w * 0.15f, h * 0.60f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.04f))
                drawRoundRect(color, topLeft = p(0.57f, 0.20f), size = Size(w * 0.15f, h * 0.60f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.04f))
            }
            PrismIcon.PREVIOUS -> {
                line(0.28f, 0.20f, 0.28f, 0.80f)
                triangle(listOf(0.72f to 0.20f, 0.72f to 0.80f, 0.36f to 0.50f))
            }
            PrismIcon.NEXT -> {
                line(0.72f, 0.20f, 0.72f, 0.80f)
                triangle(listOf(0.28f to 0.20f, 0.28f to 0.80f, 0.64f to 0.50f))
            }
            PrismIcon.HEART, PrismIcon.HEART_FILLED -> {
                val path = Path().apply {
                    moveTo(w * 0.50f, h * 0.82f)
                    cubicTo(w * 0.18f, h * 0.58f, w * 0.10f, h * 0.38f, w * 0.26f, h * 0.24f)
                    cubicTo(w * 0.38f, h * 0.14f, w * 0.47f, h * 0.22f, w * 0.50f, h * 0.30f)
                    cubicTo(w * 0.53f, h * 0.22f, w * 0.62f, h * 0.14f, w * 0.74f, h * 0.24f)
                    cubicTo(w * 0.90f, h * 0.38f, w * 0.82f, h * 0.58f, w * 0.50f, h * 0.82f)
                    close()
                }
                if (icon == PrismIcon.HEART_FILLED) drawPath(path, color) else drawPath(path, color, style = stroke)
            }
            PrismIcon.DOWNLOAD -> {
                line(0.5f, 0.16f, 0.5f, 0.62f)
                line(0.32f, 0.45f, 0.5f, 0.63f)
                line(0.68f, 0.45f, 0.5f, 0.63f)
                line(0.24f, 0.82f, 0.76f, 0.82f)
            }
            PrismIcon.MORE -> {
                listOf(0.25f, 0.5f, 0.75f).forEach { x -> drawCircle(color, radius = w * 0.055f, center = p(x, 0.5f)) }
            }
            PrismIcon.CLOSE -> {
                line(0.24f, 0.24f, 0.76f, 0.76f)
                line(0.76f, 0.24f, 0.24f, 0.76f)
            }
            PrismIcon.REFRESH -> {
                drawArc(color, startAngle = 35f, sweepAngle = 300f, useCenter = false, topLeft = p(0.18f, 0.18f), size = Size(w * 0.64f, h * 0.64f), style = stroke)
                triangle(listOf(0.72f to 0.12f, 0.86f to 0.30f, 0.66f to 0.32f))
            }
            PrismIcon.VOLUME -> {
                val path = Path().apply {
                    moveTo(w * 0.18f, h * 0.40f); lineTo(w * 0.32f, h * 0.40f)
                    lineTo(w * 0.48f, h * 0.24f); lineTo(w * 0.48f, h * 0.76f)
                    lineTo(w * 0.32f, h * 0.60f); lineTo(w * 0.18f, h * 0.60f); close()
                }
                drawPath(path, color)
                drawArc(color, startAngle = -55f, sweepAngle = 110f, useCenter = false, topLeft = p(0.44f, 0.30f), size = Size(w * 0.30f, h * 0.40f), style = stroke)
                drawArc(color, startAngle = -55f, sweepAngle = 110f, useCenter = false, topLeft = p(0.52f, 0.22f), size = Size(w * 0.28f, h * 0.56f), style = stroke)
            }
            PrismIcon.QUEUE -> {
                line(0.20f, 0.30f, 0.80f, 0.30f)
                line(0.20f, 0.50f, 0.64f, 0.50f)
                line(0.20f, 0.70f, 0.52f, 0.70f)
                triangle(listOf(0.76f to 0.56f, 0.76f to 0.84f, 0.92f to 0.70f))
            }
            PrismIcon.LYRICS -> {
                line(0.22f, 0.24f, 0.78f, 0.24f)
                line(0.22f, 0.43f, 0.62f, 0.43f)
                line(0.22f, 0.62f, 0.72f, 0.62f)
                line(0.22f, 0.80f, 0.52f, 0.80f)
            }
            PrismIcon.VPN -> {
                drawCircle(color, radius = w * 0.30f, center = center, style = stroke)
                drawOval(color, topLeft = p(0.28f, 0.16f), size = Size(w * 0.44f, h * 0.68f), style = stroke)
                line(0.20f, 0.50f, 0.80f, 0.50f)
                line(0.24f, 0.33f, 0.76f, 0.33f)
                line(0.24f, 0.67f, 0.76f, 0.67f)
            }
            PrismIcon.CHEVRON_DOWN -> {
                line(0.25f, 0.38f, 0.5f, 0.63f)
                line(0.5f, 0.63f, 0.75f, 0.38f)
            }
            PrismIcon.CHEVRON_LEFT -> {
                line(0.62f, 0.25f, 0.37f, 0.5f)
                line(0.37f, 0.5f, 0.62f, 0.75f)
            }
            PrismIcon.CHECK -> {
                line(0.2f, 0.52f, 0.42f, 0.74f)
                line(0.42f, 0.74f, 0.8f, 0.28f)
            }
            PrismIcon.SHUFFLE -> {
                line(0.18f, 0.30f, 0.36f, 0.30f)
                line(0.36f, 0.30f, 0.64f, 0.70f)
                line(0.64f, 0.70f, 0.82f, 0.70f)
                line(0.18f, 0.70f, 0.34f, 0.70f)
                line(0.34f, 0.70f, 0.54f, 0.48f)
                triangle(listOf(0.78f to 0.62f, 0.90f to 0.70f, 0.78f to 0.78f))
                triangle(listOf(0.78f to 0.22f, 0.90f to 0.30f, 0.78f to 0.38f))
            }
            PrismIcon.REPEAT -> {
                drawArc(color, startAngle = 200f, sweepAngle = 250f, useCenter = false, topLeft = p(0.18f, 0.20f), size = Size(w * 0.64f, h * 0.60f), style = stroke)
                triangle(listOf(0.24f to 0.20f, 0.38f to 0.20f, 0.31f to 0.34f))
            }
        }
    }
}
