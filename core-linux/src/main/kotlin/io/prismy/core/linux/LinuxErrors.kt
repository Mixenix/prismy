package io.prismy.core.linux

sealed class LinuxIntegrationError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class DbusUnavailable(cause: Throwable? = null) :
        LinuxIntegrationError("D-Bus session bus is unavailable", cause)

    class MprisRegistrationFailed(reason: String, cause: Throwable? = null) :
        LinuxIntegrationError("MPRIS registration failed: $reason", cause)

    class DirectoryPickerUnavailable :
        LinuxIntegrationError("No native directory picker is available on this desktop")
}
