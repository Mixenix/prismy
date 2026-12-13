package io.prismy.core.music.innertube

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

data class ClientProfile(
    val name: String,
    val version: String,
    val userAgent: String,
    val fields: Map<String, JsonElement> = emptyMap(),
)

object ClientProfiles {
    val ANDROID_VR_VERSIONS = listOf("1.60.19", "1.62.27")

    fun androidVr(version: String): ClientProfile = ClientProfile(
        name = "ANDROID_VR",
        version = version,
        userAgent = "com.google.android.apps.youtube.vr.oculus/$version " +
            "(Linux; U; Android 12; en_US; Quest 3 Build/SQ3A.220605.009.A1) gzip",
        fields = mapOf(
            "deviceMake" to JsonPrimitive("Oculus"),
            "deviceModel" to JsonPrimitive("Quest 3"),
            "androidSdkVersion" to JsonPrimitive(32),
            "osName" to JsonPrimitive("Android"),
            "osVersion" to JsonPrimitive("12"),
        ),
    )

    fun androidMusic(version: String = "7.27.52"): ClientProfile = ClientProfile(
        name = "ANDROID_MUSIC",
        version = version,
        userAgent = "com.google.android.apps.youtube.music/$version " +
            "(Linux; U; Android 14; en_US; Pixel 8 Build/AP1A.240505.004) gzip",
        fields = mapOf(
            "androidSdkVersion" to JsonPrimitive(34),
            "osName" to JsonPrimitive("Android"),
            "osVersion" to JsonPrimitive("14"),
        ),
    )

    fun ios(version: String = "19.45.4"): ClientProfile = ClientProfile(
        name = "IOS",
        version = version,
        userAgent = "com.google.ios.youtube/$version (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)",
        fields = mapOf(
            "deviceMake" to JsonPrimitive("Apple"),
            "deviceModel" to JsonPrimitive("iPhone16,2"),
            "osName" to JsonPrimitive("iPhone"),
            "osVersion" to JsonPrimitive("18.1.0.22B83"),
        ),
    )
}
