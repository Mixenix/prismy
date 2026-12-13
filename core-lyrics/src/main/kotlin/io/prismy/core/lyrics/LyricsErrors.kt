package io.prismy.core.lyrics

sealed class LyricsError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class NetworkFailure(val host: String, cause: Throwable) :
        LyricsError("Lyrics network failure while contacting $host", cause)

    class InvalidLrc(reason: String, cause: Throwable? = null) :
        LyricsError("Invalid LRC document: $reason", cause)
}
