package io.prismy.cli

import io.prismy.core.audio.StreamMimeTypes
import io.prismy.core.lyrics.CascadingLyricsRepository
import io.prismy.core.lyrics.LrclibProvider
import io.prismy.core.lyrics.YouTubeMusicLyricsProvider
import io.prismy.core.lyrics.LyricsQuery
import io.prismy.core.music.AudioQuality
import io.prismy.core.music.Track
import io.prismy.core.storage.CacheEntry
import io.prismy.core.storage.CacheMigrationAction
import io.prismy.core.storage.CacheMigrationResult
import io.prismy.core.storage.CacheStats
import okhttp3.OkHttpClient
import okhttp3.Request
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant

internal suspend fun downloadCommand(arguments: List<String>, service: io.prismy.core.vpn.SubscriptionService): Int {
    val options = try {
        parseM2Options(arguments)
    } catch (error: IllegalArgumentException) {
        System.err.println(error.message)
        return 2
    }
    val videoId = options.positional.firstOrNull()
    if (videoId.isNullOrBlank() || !videoId.matches(VIDEO_ID)) {
        System.err.println("Usage: cli download <videoId> [--location <id> | --direct | --proxy <url>] [--quality <q>]")
        return 2
    }
    val paths = CliPaths.default()
    return CliStorage(paths).use { storage ->
        withRoute(service, options) { provider ->
            val account = loadAccount(paths)
            val stack = buildMusicStack(provider, io.prismy.core.music.innertube.MusicClientSettings().withOptions(options), account)
            val track = stack.api.track(videoId)
                ?: Track(videoId = videoId, title = videoId, artists = emptyList())
            val stream = stack.resolver.resolve(videoId, options.quality)
            val extension = StreamMimeTypes.extensionFor(stream.mimeType)
            val root = storage.cacheRoot()
            val temp = root.resolve("tmp").resolve("$videoId.$extension.part")
            try {
                Files.createDirectories(temp.parent)
                downloadTo(stack.httpClient, stream.url, temp)
                val size = Files.size(temp)
                val audioRelative = "audio/$videoId.$extension"
                val target = root.resolve(audioRelative)
                Files.createDirectories(target.parent)
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)

                val coverRelative = downloadCover(stack.httpClient, root, videoId, track)
                val lyricsRelative = downloadLyrics(stack.httpClient, stack.innerTubeHttp, root, videoId, track)
                storage.cache.pinOffline(
                    CacheEntry(
                        videoId = videoId,
                        audioRelativePath = audioRelative,
                        coverRelativePath = coverRelative,
                        lyricsRelativePath = lyricsRelative,
                        sizeBytes = size,
                        lastAccessedAt = Instant.now(),
                        pinnedOffline = true,
                        title = track.title,
                        artist = track.artistLine,
                        durationMs = track.durationSeconds?.let { it * 1000L },
                    ),
                )
                println("Downloaded: ${track.title} — ${track.artistLine}")
                println("  audio:  $audioRelative (${size / 1024} KiB)")
                coverRelative?.let { println("  cover:  $it") }
                lyricsRelative?.let { println("  lyrics: $it") }
                println("  cache:  ${storage.cacheRoot()}")
                0
            } catch (error: Throwable) {
                try {
                    Files.deleteIfExists(temp)
                } catch (_: Exception) {
                    // temporary file is cleaned up on the next cache-clear
                }
                System.err.println("Download failed: ${error.message ?: error::class.simpleName}")
                1
            }
        }
    }
}

private fun downloadCover(client: OkHttpClient, root: Path, videoId: String, track: Track): String? {
    val url = track.thumbnailUrl?.takeIf { it.isNotBlank() } ?: return null
    val extension = when {
        url.contains(".png", ignoreCase = true) -> "png"
        url.contains(".webp", ignoreCase = true) -> "webp"
        else -> "jpg"
    }
    val relative = "covers/$videoId.$extension"
    return try {
        val target = root.resolve(relative)
        Files.createDirectories(target.parent)
        val temp = target.resolveSibling("${target.fileName}.part")
        downloadTo(client, url, temp)
        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        relative
    } catch (_: Throwable) {
        null
    }
}

private suspend fun downloadLyrics(
    client: OkHttpClient,
    innertubeHttp: io.prismy.core.music.innertube.InnerTubeHttp,
    root: Path,
    videoId: String,
    track: Track,
): String? {
    return try {
        val repository = CascadingLyricsRepository(
            providers = listOf(
                LrclibProvider(client),
                YouTubeMusicLyricsProvider(InnerTubeLyricsTransport(innertubeHttp)),
            ),
        )
        val lyrics = repository.find(
            LyricsQuery(
                videoId = videoId,
                title = track.title,
                artist = track.artistLine,
                album = track.album,
                durationSeconds = track.durationSeconds,
            ),
        ) ?: return null
        val relative = "lyrics/$videoId.lrc"
        val target = root.resolve(relative)
        Files.createDirectories(target.parent)
        val temp = target.resolveSibling("${target.fileName}.part")
        Files.writeString(temp, renderLrc(lyrics))
        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        relative
    } catch (_: Throwable) {
        null
    }
}

private fun downloadTo(client: OkHttpClient, url: String, target: Path) {
    val request = Request.Builder().url(url).get().build()
    client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
        Files.newOutputStream(target).use { output ->
            response.body.byteStream().use { input -> input.copyTo(output, 64 * 1024) }
        }
    }
}

internal suspend fun cacheStatsCommand(): Int {
    val paths = CliPaths.default()
    return CliStorage(paths).use { storage ->
        val stats = storage.cache.stats()
        println("Cache root:  ${storage.cacheRoot()}")
        println("Entries:     ${stats.entryCount}")
        println("Auto cache:  ${formatBytes(stats.autoCacheBytes)}")
        println("Pinned:      ${formatBytes(stats.pinnedBytes)}")
        println("Total:       ${formatBytes(stats.totalBytes)}")
        stats.freeDiskBytes?.let { println("Free disk:   ${formatBytes(it)}") }
        0
    }
}

internal suspend fun cacheDirCommand(arguments: List<String>): Int {
    var mode = CacheMigrationAction.MOVE_EXISTING
    val positional = mutableListOf<String>()
    var index = 0
    while (index < arguments.size) {
        when (val argument = arguments[index]) {
            "--mode" -> {
                val value = arguments.getOrNull(++index)
                    ?: return usageCacheDir("--mode requires a value")
                mode = when (value.lowercase()) {
                    "move" -> CacheMigrationAction.MOVE_EXISTING
                    "index" -> CacheMigrationAction.INDEX_EXISTING
                    "empty" -> CacheMigrationAction.START_EMPTY
                    else -> return usageCacheDir("unknown mode: $value")
                }
            }
            else -> {
                if (argument.startsWith("--")) return usageCacheDir("unknown option: $argument")
                positional += argument
            }
        }
        index++
    }
    val target = positional.firstOrNull()?.let(Path::of)
        ?: return usageCacheDir("cache directory path is required")
    val paths = CliPaths.default()
    return CliStorage(paths).use { storage ->
        val info = storage.cacheDirectory.inspect(target)
        if (!info.writable) {
            System.err.println("Target is not writable: $target")
            return@use 1
        }
        println("Migrating ${storage.cacheRoot()} → $target (${mode.name})")
        when (val result = storage.cacheDirectory.migrateTo(target, mode)) {
            is CacheMigrationResult.Success -> {
                println("Cache root is now: ${result.root}")
                val stats = storage.cache.stats()
                println("Entries: ${stats.entryCount}, pinned: ${formatBytes(stats.pinnedBytes)}, auto: ${formatBytes(stats.autoCacheBytes)}")
                0
            }
            is CacheMigrationResult.Failure -> {
                System.err.println("Migration failed: ${result.reason}")
                println("Cache root remains: ${storage.cacheRoot()}")
                1
            }
        }
    }
}

internal suspend fun cacheClearCommand(arguments: List<String>): Int {
    val what = arguments.firstOrNull()?.lowercase()
    val paths = CliPaths.default()
    return CliStorage(paths).use { storage ->
        when (what) {
            "auto" -> {
                storage.cache.clearAutoCache()
                println("Automatic cache cleared (pinned entries kept)")
                0
            }
            "tmp", "temporary" -> {
                storage.cache.clearTemporaryFiles()
                println("Temporary files cleared")
                0
            }
            else -> {
                System.err.println("Usage: cli cache-clear <auto|tmp>")
                2
            }
        }
    }
}

private fun usageCacheDir(message: String): Int {
    System.err.println(message)
    System.err.println("Usage: cli cache-dir <path> [--mode move|index|empty]")
    return 2
}

internal fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KiB".format(bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MiB".format(bytes / (1024.0 * 1024))
    else -> "%.2f GiB".format(bytes / (1024.0 * 1024 * 1024))
}

internal val VIDEO_ID = Regex("[A-Za-z0-9_-]{6,32}")
