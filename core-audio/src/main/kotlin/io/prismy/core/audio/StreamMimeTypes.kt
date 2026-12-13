package io.prismy.core.audio

object StreamMimeTypes {

    fun extensionFor(mimeType: String?, fallback: String = "bin"): String {
        val base = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        val resolved = when (base) {
            "audio/webm", "video/webm" -> "webm"
            "audio/mp4", "audio/x-m4a" -> "m4a"
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/ogg", "application/ogg" -> "ogg"
            "audio/opus" -> "opus"
            "audio/flac", "audio/x-flac" -> "flac"
            "audio/wav", "audio/x-wav" -> "wav"
            "video/mp4" -> "mp4"
            else -> null
        }
        if (resolved != null) return resolved
        val sanitized = fallback.lowercase().filter { it.isLetterOrDigit() }
        return sanitized.ifBlank { "bin" }
    }
}
