package io.prismy.core.vpn.runtime

data class XrayVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
) {
    val isSupported: Boolean get() = major >= MIN_SUPPORTED_MAJOR

    companion object {
        const val MIN_SUPPORTED_MAJOR = 26
        private val pattern = Regex("""(?i)\bXray\s+v?(\d+)\.(\d+)\.(\d+)""")

        fun parse(output: String): XrayVersion? {
            val match = pattern.find(output) ?: return null
            val (major, minor, patch) = match.destructured
            return XrayVersion(
                major = major.toIntOrNull() ?: return null,
                minor = minor.toIntOrNull() ?: return null,
                patch = patch.toIntOrNull() ?: return null,
            )
        }
    }
}
