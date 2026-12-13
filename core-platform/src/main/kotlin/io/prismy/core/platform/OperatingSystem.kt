package io.prismy.core.platform

enum class OperatingSystem {
    LINUX,
    MACOS,
    WINDOWS;

    val isUnix: Boolean get() = this == LINUX || this == MACOS
    val executableSuffix: String get() = if (this == WINDOWS) ".exe" else ""

    companion object {
        fun detect(osName: String = System.getProperty("os.name").orEmpty()): OperatingSystem {
            val name = osName.lowercase()
            return when {
                name.contains("win") -> WINDOWS
                name.contains("mac") || name.contains("darwin") -> MACOS
                else -> LINUX
            }
        }

        fun current(): OperatingSystem = detect()
    }
}
