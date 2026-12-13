package io.prismy.core.music

sealed class MusicError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class NetworkFailure(val host: String, cause: Throwable? = null) :
        MusicError("Music network failure while contacting $host", cause)

    class ParsingFailed(reason: String, cause: Throwable? = null) :
        MusicError("Music response parsing failed: $reason", cause)

    class NotFound(val itemId: String) :
        MusicError("Music item is not available")

    class LoginRequired :
        MusicError("YouTube requested an authenticated session (LOGIN_REQUIRED)")

    class RegionBlocked :
        MusicError("music.youtube.com is region blocked; a fallback provider is required")

    class FeatureUnavailable(val feature: String) :
        MusicError("Music feature is not available: $feature")

    class InvalidCookies :
        MusicError("YouTube Music cookies are missing or malformed")

    class AuthenticationRequired :
        MusicError("YouTube Music account authentication is required for this action")

    class StreamResolveFailed(val videoId: String, reason: String, cause: Throwable? = null) :
        MusicError("Failed to resolve stream for this track: $reason", cause)

    class AllStreamSourcesExhausted(val videoId: String, val attempts: List<String>) :
        MusicError("Every stream resolver failed for this track (${attempts.size} attempts: ${attempts.joinToString()})")
}
