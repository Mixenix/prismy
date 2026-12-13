package io.prismy.core.music.innertube

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

data class ClientProfile(
    val name: String,
    val version: String,
    val userAgent: String,
    val fields: Map<String, JsonElement> = emptyMap(),
    val nameId: Int = 67,
)

object ClientProfiles {
    val ANDROID_VR_VERSIONS = listOf("1.60.19", "1.62.27")

    const val TV_SAMSUNG_VERSION = "5.20260707"
    const val WEB_EMBEDDED_VERSION = "2.20260708.00.00"
    const val TV_VERSION = "7.20260707.07.00"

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
        nameId = 28,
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
        nameId = 21,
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
        nameId = 5,
    )

    /** Samsung TV client from the reference app: signed-in streams without a PO token. */
    fun tvSamsung(): ClientProfile = ClientProfile(
        name = "TVHTML5",
        version = TV_SAMSUNG_VERSION,
        userAgent = "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 " +
            "(KHTML, like Gecko) Version/2.4.0 TV Safari/538.1",
        fields = mapOf(
            "deviceMake" to JsonPrimitive("Samsung"),
            "deviceModel" to JsonPrimitive("UKS9800"),
            "osName" to JsonPrimitive("Tizen"),
            "osVersion" to JsonPrimitive("2.4.0"),
        ),
        nameId = 7,
    )

    /** Embedded web player: takes cookies and needs no PO token. */
    fun webEmbedded(): ClientProfile = ClientProfile(
        name = "WEB_EMBEDDED_PLAYER",
        version = WEB_EMBEDDED_VERSION,
        userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 " +
            "(KHTML, like Gecko) Version/15.5 Safari/605.1.15,gzip(gfe)",
        nameId = 56,
    )

    fun tvOld(): ClientProfile = ClientProfile(
        name = "TVHTML5",
        version = TV_SAMSUNG_VERSION,
        userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
        nameId = 7,
    )

    fun tv(): ClientProfile = ClientProfile(
        name = "TVHTML5",
        version = TV_VERSION,
        userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/25.lts.30.1034943-gold " +
            "(unlike Gecko), Unknown_TV_Unknown_0/Unknown (Unknown, Unknown)",
        nameId = 7,
    )

    fun webRemix(): ClientProfile = ClientProfile(
        name = "WEB_REMIX",
        version = "1.20260928.13.00",
        userAgent = MusicClientSettings.DEFAULT_BROWSER_USER_AGENT,
        nameId = 67,
    )

    /** Clients for the signed-in player, in the reference order. */
    fun signedInOrder(): List<ClientProfile> = listOf(
        tvSamsung(),
        webEmbedded(),
        tvOld(),
        tv(),
        webRemix(),
    )
}
