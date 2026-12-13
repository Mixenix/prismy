package io.prismy.core.vpn

sealed class ImportError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class BlankInput : ImportError("Import input is empty")

    class UnsupportedInput(reason: String) : ImportError("Unsupported import input: $reason")

    class MalformedPayload(reason: String, cause: Throwable? = null) :
        ImportError("Malformed happ payload: $reason", cause)

    class UnsupportedCryptVersion(val version: CryptVersion) :
        ImportError("Unsupported happ crypt version: $version")

    class UnknownMarker(val marker: String) :
        ImportError("No PKCS#8 key registered for this crypt5 marker")

    class DecryptionFailed(reason: String, cause: Throwable? = null) :
        ImportError("happ decryption failed: $reason", cause)

    class DecoyDetected :
        ImportError("Subscription response is a provider decoy; the working cache is kept")
}

sealed class SubscriptionError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class NetworkFailure(val host: String, cause: Throwable) :
        SubscriptionError("Network failure while fetching subscription from $host", cause)

    class HttpStatusFailure(val statusCode: Int) :
        SubscriptionError("Subscription endpoint responded with HTTP $statusCode")

    class BodyDecryptionFailed(cause: Throwable? = null) :
        SubscriptionError("AES-GCM subscription body decryption failed", cause)

    class ParseFailed(reason: String, cause: Throwable? = null) :
        SubscriptionError("Subscription parsing failed: $reason", cause)

    class NoLocations :
        SubscriptionError("Subscription does not contain any usable locations")

    class KeyExpired :
        SubscriptionError("Subscription key is expired or revoked")
}

sealed class VpnError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class XrayBinaryNotFound(val searchedPaths: List<String>) :
        VpnError("xray binary not found; searched ${searchedPaths.size} paths")

    class MissingGeoAssets(val missing: Set<GeoAsset>) :
        VpnError("Xray geo assets are missing: ${missing.joinToString()}")

    class ProcessStartFailed(val reason: String, cause: Throwable? = null) :
        VpnError("xray process failed to start: $reason", cause)

    class UnsupportedXrayVersion(val detected: String?) :
        VpnError("xray version is not supported (need major >= 26)")

    class PortsNotReady(val port: Int?, val timeoutMs: Long) :
        VpnError("xray listeners were not ready after ${timeoutMs}ms (port=${port ?: "unknown"})")

    class NormalizationFailed(val reason: String, cause: Throwable? = null) :
        VpnError("Xray config normalization failed: $reason", cause)

    class UnknownLocation(val locationId: String) :
        VpnError("Location is not present in the current subscription")

    class StopTimedOut(val timeoutMs: Long) :
        VpnError("xray process did not stop within ${timeoutMs}ms")

    class ConfigRejected(val reason: String) :
        VpnError("xray rejected the generated config: $reason")
}
