package io.prismy.core.music.ytdlp

import io.prismy.core.music.AudioQuality
import io.prismy.core.music.ExternalAudioSource
import io.prismy.core.music.ResolvedStream
import io.prismy.core.music.StreamSource
import io.prismy.core.vpn.ProxyEndpointProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Optional external extractor. Runs the system `yt-dlp` binary only when it is present; the
 * binary receives the same HTTP proxy that the rest of the session uses. No URL is logged.
 */
class YtDlpSource(
    private val binary: Path,
    private val proxyProvider: ProxyEndpointProvider,
    private val clock: Clock = Clock.systemUTC(),
    private val timeoutMs: Long = 60_000,
    private val cookieProvider: (() -> String?)? = null,
) : ExternalAudioSource {

    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream? =
        withContext(Dispatchers.IO) {
            repeat(MAX_ATTEMPTS) { attempt ->
                val stream = runProcess(videoId, quality)
                if (stream != null) return@withContext stream
                if (attempt < MAX_ATTEMPTS - 1) {
                    kotlinx.coroutines.delay(RETRY_DELAY_MS)
                }
            }
            null
        }

    private fun runProcess(videoId: String, quality: AudioQuality): ResolvedStream? {
        var cookieFile: Path? = null
        return try {
            val command = buildList {
                add(binary.toString())
                proxyProvider.currentEndpoint()?.let { endpoint ->
                    if (endpoint.httpPort > 0) {
                        add("--proxy")
                        add("http://${endpoint.host}:${endpoint.httpPort}")
                    }
                }
                cookieProvider?.invoke()?.takeIf { it.isNotBlank() }?.let { header ->
                    cookieFile = writeCookieFile(header)
                    add("--cookies")
                    add(cookieFile.toString())
                }
                addAll(
                    listOf(
                        "--no-playlist",
                        "--no-warnings",
                        "--no-progress",
                        "-f",
                        "bestaudio[ext=webm]/bestaudio",
                        "--print",
                        "%(url)s\t%(ext)s\t%(abr)s",
                        "https://www.youtube.com/watch?v=$videoId",
                    ),
                )
            }
            val process = try {
                ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .start()
            } catch (_: Exception) {
                return null
            }
            val completed = try {
                process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
            if (!completed) {
                process.destroyForcibly()
                return null
            }
            val output = process.inputStream.bufferedReader().use { it.readText() }
            if (process.exitValue() != 0) return null
            val line = output.lineSequence()
                .firstOrNull { it.startsWith("http", ignoreCase = true) }
                ?: return null
            val parts = line.split('\t')
            val url = parts.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return null
            val extension = parts.getOrNull(1).orEmpty()
            val bitrate = parts.getOrNull(2)?.toDoubleOrNull()?.toInt()
                ?.takeIf { it > 0 }
                ?: quality.targetKbps
            ResolvedStream(
                videoId = videoId,
                url = url,
                expiresAt = expiresAt(url),
                mimeType = if (extension.contains("webm", ignoreCase = true)) "audio/webm" else "audio/mp4",
                codec = null,
                bitrateKbps = bitrate,
                contentLengthBytes = null,
                itag = null,
                source = StreamSource.YTDLP,
            )
        } finally {
            cookieFile?.let { file ->
                try {
                    Files.deleteIfExists(file)
                } catch (_: Exception) {
                    // best effort; the file is owner-only and short lived
                }
            }
        }
    }

    private fun writeCookieFile(cookieHeader: String): Path {
        val file = Files.createTempFile("prismy-cookies-", ".txt")
        try {
            Files.setPosixFilePermissions(
                file,
                setOf(
                    java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                    java.nio.file.attribute.PosixFilePermission.OWNER_WRITE,
                ),
            )
        } catch (_: UnsupportedOperationException) {
            // non-POSIX filesystem: temp file location still limits access
        }
        val lines = buildList {
            add("# Netscape HTTP Cookie File")
            cookieHeader.split(';').map(String::trim).filter(String::isNotBlank).forEach { pair ->
                val separator = pair.indexOf('=')
                if (separator <= 0) return@forEach
                val name = pair.substring(0, separator)
                val value = pair.substring(separator + 1)
                add(".youtube.com\tTRUE\t/\tTRUE\t2147483647\t$name\t$value")
            }
        }
        Files.writeString(file, lines.joinToString("\n") + "\n")
        return file
    }

    private fun expiresAt(url: String): Instant {
        val expire = runCatching {
            URI(url).rawQuery?.split('&')
                ?.firstOrNull { it.startsWith("expire=") }
                ?.substringAfter('=')
                ?.toLongOrNull()
        }.getOrNull()
        return expire?.let { Instant.ofEpochSecond(it) }
            ?: clock.instant().plusSeconds(6 * 60 * 60)
    }

    companion object {
        private const val MAX_ATTEMPTS = 2
        private const val RETRY_DELAY_MS = 750L

        fun locate(
            projectRoot: Path = Path.of(System.getProperty("user.dir")),
            pathVariable: String? = System.getenv("PATH"),
        ): Path? {
            val candidates = buildList {
                System.getenv("YT_DLP")?.takeIf { it.isNotBlank() }?.let { add(Path.of(it)) }
                add(projectRoot.resolve("tools/yt-dlp/yt-dlp"))
                pathVariable.orEmpty().split(':')
                    .filter { it.isNotBlank() }
                    .forEach { dir -> add(Path.of(dir, "yt-dlp")) }
            }
            return candidates.firstOrNull { Files.isExecutable(it) }
        }
    }
}
