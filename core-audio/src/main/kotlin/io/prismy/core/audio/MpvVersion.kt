package io.prismy.core.audio

import java.util.Locale

data class MpvVersion(
    val major: Int,
    val minor: Int,
    val patch: Int = 0,
) : Comparable<MpvVersion> {

    /**
     * mpv 0.38 inserted an insertion-index argument into `loadfile`, moving the per-file
     * options string from the third argument to the fourth one.
     */
    val usesLoadfileIndexArgument: Boolean get() = this >= MPV_0_38

    override fun compareTo(other: MpvVersion): Int =
        compareValuesBy(this, other, MpvVersion::major, MpvVersion::minor, MpvVersion::patch)

    companion object {
        val MPV_0_38 = MpvVersion(major = 0, minor = 38, patch = 0)

        private val PATTERN = Regex("""mpv\s+v?(\d+)\.(\d+)(?:\.(\d+))?""", RegexOption.IGNORE_CASE)

        fun parse(output: String): MpvVersion? {
            val match = PATTERN.find(output) ?: return null
            return MpvVersion(
                major = match.groupValues[1].toInt(),
                minor = match.groupValues[2].toInt(),
                patch = match.groupValues[3].toIntOrNull() ?: 0,
            )
        }
    }
}

object MpvLoadfile {

    const val FLAG_REPLACE = "replace"

    const val OPTIONS_INDEX_SLOT = -1

    fun command(
        version: MpvVersion,
        url: String,
        startAtMs: Long = 0,
        flags: String = FLAG_REPLACE,
    ): List<Any> {
        val options = startOptions(startAtMs)
        return buildList {
            add("loadfile")
            add(url)
            add(flags)
            if (options != null) {
                if (version.usesLoadfileIndexArgument) add(OPTIONS_INDEX_SLOT)
                add(options)
            }
        }
    }

    fun startOptions(startAtMs: Long): String? {
        if (startAtMs <= 0) return null
        return "start=${seconds(startAtMs)}"
    }

    fun seconds(milliseconds: Long): String {
        if (milliseconds % 1_000L == 0L) return (milliseconds / 1_000L).toString()
        return String.format(Locale.ROOT, "%.3f", milliseconds / 1_000.0).trimEnd('0').trimEnd('.')
    }
}
