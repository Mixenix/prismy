package io.prismy.core.audio

sealed class AudioError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class MpvBinaryNotFound(val searchedPaths: List<String>) :
        AudioError("mpv binary not found; searched ${searchedPaths.size} paths")

    class IpcConnectionFailed(val reason: String, cause: Throwable? = null) :
        AudioError("mpv IPC connection failed: $reason", cause)

    class CommandRejected(val command: String, val reason: String) :
        AudioError("mpv rejected command '$command': $reason")

    class StreamStartFailed(val videoId: String, cause: Throwable? = null) :
        AudioError("Local stream could not be started", cause)

    class StreamRecoveryFailed(val videoId: String) :
        AudioError("Stream recovery failed after repeated upstream errors")

    class PlayerCrashed(val exitCode: Int?) :
        AudioError("mpv process exited unexpectedly (exitCode=${exitCode ?: "unknown"})")
}
