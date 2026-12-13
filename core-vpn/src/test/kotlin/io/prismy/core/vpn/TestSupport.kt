package io.prismy.core.vpn

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64

internal object TestResources {
    fun read(path: String): String =
        TestResources::class.java.getResourceAsStream(path)
            ?.bufferedReader()
            ?.use { it.readText() }
            ?: error("Missing test resource $path")

    fun json(path: String): JsonObject = Json.parseToJsonElement(read(path)).jsonObject

    fun decode(value: String): ByteArray = Base64.getDecoder().decode(value)

    fun text(json: JsonObject, field: String): String =
        requireNotNull(json[field]) { "Missing '$field'" }.jsonPrimitive.content
}

internal class MapKeyRing(
    private val crypt5: Map<String, ByteArray> = emptyMap(),
    private val legacy: Map<CryptVersion, ByteArray> = emptyMap(),
    private val aes: Map<String, ByteArray> = emptyMap(),
) : KeyRing {
    override fun crypt5PrivateKeyDer(marker: String): ByteArray? = crypt5[marker]

    override fun legacyRsaKeyDer(version: CryptVersion): ByteArray? = legacy[version]

    override fun aesGcmKey(keyId: String): ByteArray? = aes[keyId]
}
