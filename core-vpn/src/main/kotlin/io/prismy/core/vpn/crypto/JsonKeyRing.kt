package io.prismy.core.vpn.crypto

import io.prismy.core.vpn.CryptVersion
import io.prismy.core.vpn.KeyRing
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64

/**
 * Keyring backed by `happ/keyring.json`. Resource/file contents are loaded lazily so that
 * startup does not pay for key material until the first Happ link is imported.
 */
class JsonKeyRing private constructor(private val root: JsonObject) : KeyRing {

    override fun crypt5PrivateKeyDer(marker: String): ByteArray? =
        root["crypt5"]?.jsonObject?.get(marker)?.jsonPrimitive?.contentOrNull?.let(::decodeBase64)

    override fun legacyRsaKeyDer(version: CryptVersion): ByteArray? =
        root["legacyRsa"]?.jsonArray?.getOrNull(version.ordinal)?.jsonPrimitive?.contentOrNull
            ?.let(::decodeBase64)

    override fun aesGcmKey(keyId: String): ByteArray? =
        root["aesGcm"]?.jsonObject?.get(keyId)?.jsonPrimitive?.contentOrNull?.let(::decodeBase64)

    private fun decodeBase64(value: String): ByteArray? =
        try {
            Base64.getDecoder().decode(value)
        } catch (_: IllegalArgumentException) {
            null
        }

    companion object {
        const val DEFAULT_RESOURCE = "/happ/keyring.json"

        private val json = Json { ignoreUnknownKeys = true }

        private val bundled: JsonKeyRing by lazy { fromResource(DEFAULT_RESOURCE) }

        fun bundled(): JsonKeyRing = bundled

        fun fromResource(path: String = DEFAULT_RESOURCE): JsonKeyRing {
            val text = JsonKeyRing::class.java.getResourceAsStream(path)
                ?.bufferedReader()
                ?.use { it.readText() }
                ?: error("Missing keyring resource $path")
            return fromJson(text)
        }

        fun fromFile(path: Path): JsonKeyRing {
            require(Files.isRegularFile(path)) { "Keyring file does not exist" }
            return fromJson(Files.readString(path))
        }

        fun fromJson(text: String): JsonKeyRing =
            JsonKeyRing(json.parseToJsonElement(text).jsonObject)
    }
}
