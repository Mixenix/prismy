package io.prismy.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap

/**
 * Pure-JVM cover palette: quantizes sampled pixels into coarse RGB buckets, ignores
 * near-black/near-white/transparent pixels and ranks buckets by saturation × population.
 */
object PaletteExtractor {
    fun extract(image: ImageBitmap): ArtPalette = extract(image, samplesPerAxis = 48)

    fun extract(image: ImageBitmap, samplesPerAxis: Int): ArtPalette {
        if (image.width <= 0 || image.height <= 0) return ArtPalette()
        val pixels = image.toPixelMap()
        val buckets = HashMap<Int, Bucket>()
        val stepX = (image.width / samplesPerAxis.coerceAtLeast(8)).coerceAtLeast(1)
        val stepY = (image.height / samplesPerAxis.coerceAtLeast(8)).coerceAtLeast(1)
        var x = 0
        while (x < image.width) {
            var y = 0
            while (y < image.height) {
                val color = pixels[x, y]
                val alpha = color.alpha
                if (alpha < 0.6f) {
                    y += stepY
                    continue
                }
                val r = (color.red * 255).toInt().coerceIn(0, 255)
                val g = (color.green * 255).toInt().coerceIn(0, 255)
                val b = (color.blue * 255).toInt().coerceIn(0, 255)
                val max = maxOf(r, g, b)
                val min = minOf(r, g, b)
                val lightness = (max + min) / 510f
                val saturation = if (max == 0) 0f else (max - min).toFloat() / max
                if (lightness < 0.07f || lightness > 0.95f || saturation < 0.08f) {
                    y += stepY
                    continue
                }
                val key = (r / 32 shl 10) or (g / 32 shl 5) or (b / 32)
                val bucket = buckets.getOrPut(key) { Bucket(0, 0, 0, 0) }
                buckets[key] = bucket.copy(
                    red = bucket.red + r,
                    green = bucket.green + g,
                    blue = bucket.blue + b,
                    count = bucket.count + 1,
                    score = bucket.score + saturation * 0.6f + 0.4f,
                )
                y += stepY
            }
            x += stepX
        }
        val ranked = buckets.values
            .map { bucket ->
                val count = bucket.count.coerceAtLeast(1)
                Ranked(
                    color = Color(bucket.red / count, bucket.green / count, bucket.blue / count),
                    score = bucket.score / count * count.coerceAtMost(64),
                )
            }
            .sortedByDescending { it.score }
        val distinct = mutableListOf<Color>()
        for (candidate in ranked) {
            if (distinct.none { distance(it, candidate.color) < 0.18f }) distinct += candidate.color
            if (distinct.size == 3) break
        }
        while (distinct.size < 3) {
            distinct += when (distinct.size) {
                0 -> Color(0xFFF5F5F7)
                1 -> Color(0xFFA1A1AA)
                else -> Color(0xFFFF4E45)
            }
        }
        return ArtPalette(distinct[0], distinct[1], distinct[2])
    }

    private fun distance(a: Color, b: Color): Float {
        val dr = a.red - b.red
        val dg = a.green - b.green
        val db = a.blue - b.blue
        return kotlin.math.sqrt(dr * dr + dg * dg + db * db) / 1.732f
    }

    private data class Bucket(
        val red: Int,
        val green: Int,
        val blue: Int,
        val count: Int,
        val score: Float = 0f,
    )

    private data class Ranked(val color: Color, val score: Float)
}
