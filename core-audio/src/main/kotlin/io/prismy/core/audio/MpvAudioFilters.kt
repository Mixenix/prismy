package io.prismy.core.audio

/**
 * Builds the mpv `af` chain for the 10-band equalizer, loudness normalization and pitch shift.
 *
 * Filters are comma-separated mpv audio-filter entries. The equalizer and `loudnorm` are FFmpeg
 * filters and therefore go through the `lavfi` wrapper; rubberband is an mpv native audio filter.
 */
object MpvAudioFilters {

    fun build(
        equalizer: EqualizerSettings,
        pitch: Double = 1.0,
        normalization: Boolean = false,
    ): String {
        val filters = mutableListOf<String>()
        if (equalizer.enabled) {
            for (band in equalizer.bands) {
                if (band.gainDb == 0f) continue
                filters += "lavfi=[equalizer=f=${band.frequencyHz}:width_type=o:width=2:g=${gain(band.gainDb)}]"
            }
        }
        if (normalization) filters += "lavfi=[loudnorm]"
        if (pitch != 1.0) filters += "rubberband=pitch-scale=${pitchValue(pitch)}"
        return filters.joinToString(",")
    }

    private fun gain(value: Float): String =
        if (value % 1f == 0f) value.toInt().toString() else value.toString()

    private fun pitchValue(value: Double): String = value.toString()
}
