package io.prismy.app

import io.prismy.core.audio.EqualizerSettings
import io.prismy.core.music.AudioQuality
import io.prismy.core.storage.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class AppTheme { PLASMA_OVERDOSE, DARK, AMOLED, LIGHT }

enum class VpnRestoreMode { DIRECT, PROXIED }

data class AudioPreferences(
    val volumePercent: Int = 100,
    val speed: Double = 1.0,
    val pitch: Double = 1.0,
    val normalizationEnabled: Boolean = true,
    val equalizerEnabled: Boolean = false,
    val equalizerBands: List<Pair<Int, Float>> = emptyList(),
)

data class UiPreferences(
    val theme: AppTheme = AppTheme.PLASMA_OVERDOSE,
    val dynamicColors: Boolean = true,
    val gl: String = "US",
    val hl: String = "ru",
    val vpnRestoreMode: VpnRestoreMode = VpnRestoreMode.DIRECT,
    val lastLocationId: String? = null,
    val forceProxyAll: Boolean = true,
    val autoCacheEnabled: Boolean = true,
    val offlineMode: Boolean = false,
    val cacheLimitBytes: Long = 2L * 1024 * 1024 * 1024,
    val audioQuality: AudioQuality = AudioQuality.STANDARD,
    val audio: AudioPreferences = AudioPreferences(),
)

/** Small typed facade over SettingsStore; all values are non-secret. */
class AppPreferences(private val settings: SettingsStore) {

    suspend fun load(): UiPreferences = withContext(Dispatchers.IO) {
        UiPreferences(
            theme = read("app.theme")?.let { runCatching { AppTheme.valueOf(it) }.getOrNull() } ?: AppTheme.PLASMA_OVERDOSE,
            dynamicColors = read("app.dynamicColors")?.toBooleanStrictOrNull() ?: true,
            gl = read("music.gl") ?: "US",
            hl = read("music.hl") ?: "ru",
            vpnRestoreMode = read("vpn.restoreMode")?.let { runCatching { VpnRestoreMode.valueOf(it) }.getOrNull() }
                ?: VpnRestoreMode.DIRECT,
            lastLocationId = read("vpn.lastLocation")?.takeIf { it.isNotBlank() },
            forceProxyAll = read("vpn.forceProxyAll")?.toBooleanStrictOrNull() ?: true,
            autoCacheEnabled = read("cache.autoEnabled")?.toBooleanStrictOrNull() ?: true,
            offlineMode = read("app.offlineMode")?.toBooleanStrictOrNull() ?: false,
            cacheLimitBytes = read("cache.limitBytes")?.toLongOrNull() ?: 2L * 1024 * 1024 * 1024,
            audioQuality = read("audio.quality")?.let { runCatching { AudioQuality.valueOf(it) }.getOrNull() }
                ?: AudioQuality.STANDARD,
            audio = AudioPreferences(
                volumePercent = read("audio.volume")?.toIntOrNull()?.coerceIn(0, 100) ?: 100,
                speed = read("audio.speed")?.toDoubleOrNull()?.coerceIn(0.5, 2.0) ?: 1.0,
                pitch = read("audio.pitch")?.toDoubleOrNull()?.coerceIn(0.5, 2.0) ?: 1.0,
                normalizationEnabled = read("audio.normalization")?.toBooleanStrictOrNull() ?: true,
                equalizerEnabled = read("audio.eq.enabled")?.toBooleanStrictOrNull() ?: false,
                equalizerBands = read("audio.eq.bands")?.split(';')?.mapNotNull { entry ->
                    val parts = entry.split(':')
                    val frequency = parts.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
                    val gain = parts.getOrNull(1)?.toFloatOrNull() ?: return@mapNotNull null
                    frequency to gain.coerceIn(-12f, 12f)
                }.orEmpty(),
            ),
        )
    }

    suspend fun saveTheme(theme: AppTheme) = write("app.theme", theme.name)

    suspend fun saveDynamicColors(enabled: Boolean) = write("app.dynamicColors", enabled.toString())

    suspend fun saveRegion(gl: String, hl: String) {
        write("music.gl", gl.uppercase().take(2))
        write("music.hl", hl.lowercase().take(5))
    }

    suspend fun saveVpnRestore(mode: VpnRestoreMode, locationId: String?) {
        write("vpn.restoreMode", mode.name)
        if (locationId.isNullOrBlank()) settings.remove("vpn.lastLocation") else write("vpn.lastLocation", locationId)
    }

    suspend fun saveForceProxyAll(enabled: Boolean) = write("vpn.forceProxyAll", enabled.toString())

    suspend fun saveCacheLimit(bytes: Long) = write("cache.limitBytes", bytes.toString())

    suspend fun saveAutoCache(enabled: Boolean) = write("cache.autoEnabled", enabled.toString())

    suspend fun saveOfflineMode(enabled: Boolean) = write("app.offlineMode", enabled.toString())

    suspend fun saveAudioQuality(quality: AudioQuality) = write("audio.quality", quality.name)

    suspend fun saveAudio(settings: AudioPreferences) {
        write("audio.volume", settings.volumePercent.toString())
        write("audio.speed", settings.speed.toString())
        write("audio.pitch", settings.pitch.toString())
        write("audio.normalization", settings.normalizationEnabled.toString())
        write("audio.eq.enabled", settings.equalizerEnabled.toString())
        write(
            "audio.eq.bands",
            settings.equalizerBands.joinToString(";") { (frequency, gain) -> "$frequency:$gain" },
        )
    }

    fun equalizerSettings(preferences: AudioPreferences): EqualizerSettings {
        val defaults = EqualizerSettings.DEFAULT_BANDS
        val stored = preferences.equalizerBands.toMap()
        return EqualizerSettings(
            enabled = preferences.equalizerEnabled,
            bands = defaults.map { band -> band.copy(gainDb = stored[band.frequencyHz] ?: band.gainDb) },
        )
    }

    private suspend fun read(key: String): String? = settings.get(key)

    private suspend fun write(key: String, value: String) = settings.put(key, value)
}
