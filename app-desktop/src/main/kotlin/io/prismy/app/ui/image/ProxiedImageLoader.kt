package io.prismy.app.ui.image

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jetbrains.skia.Image as SkiaImage
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.coroutines.resume

/**
 * Loads YouTube Music cover art for the desktop UI.
 *
 * Resolution order for one request:
 * 1. the pinned offline copy at `<cacheRoot>/covers/<videoId>.{jpg,jpeg,png,webp}` (normalized
 *    and kept inside the cache root);
 * 2. a small in-memory LRU keyed by `videoId + url` (max [MAX_MEMORY_ENTRIES]);
 * 3. HTTP through the injected [OkHttpClient] — the same shared, optionally proxied client the
 *    rest of the app uses — with `User-Agent` and `Accept: image/...` headers.
 *
 * Decoding uses Skia ([SkiaImage.makeFromEncoded]) and never touches the UI thread: disk, network
 * and decode run on [Dispatchers.IO]. Failures are reported as `null`; URLs are never logged.
 * Transient failures (I/O, 408/429/5xx) get exactly one retry after [RETRY_DELAY_MS], through the
 * injectable [sleep] hook so tests stay instant.
 */
class ProxiedImageLoader(
    private val client: OkHttpClient,
    private val cacheRoot: () -> Path,
    private val sleep: (Long) -> Unit = Thread::sleep,
) {

    private val memory = MemoryCache(MAX_MEMORY_ENTRIES)

    /**
     * Returns the cover for [videoId], or `null` when it is neither cached nor downloadable.
     * Cancellation propagates and cancels the in-flight HTTP call.
     */
    suspend fun load(videoId: String, remoteUrl: String?): ImageBitmap? {
        val id = videoId.trim()
        if (id.isEmpty() || id.length > MAX_ID_LENGTH) return null
        return try {
            withContext(Dispatchers.IO) { loadFromSources(id, remoteUrl) }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            null
        }
    }

    /** In-memory lookup only: never blocks, never performs I/O. */
    fun peek(videoId: String, remoteUrl: String?): ImageBitmap? {
        val id = videoId.trim()
        if (id.isEmpty()) return null
        return memory[cacheKey(id, remoteUrl)]
    }

    /** Drops every in-memory cover. Pinned files on disk are untouched. */
    fun clear() {
        memory.clear()
    }

    private suspend fun loadFromSources(videoId: String, remoteUrl: String?): ImageBitmap? {
        val key = cacheKey(videoId, remoteUrl)

        val cachedCover = cachedCoverFile(videoId)
        if (cachedCover != null) {
            val bytes = readBytesOrNull(cachedCover)
            if (bytes != null) {
                val bitmap = decode(bytes)
                if (bitmap != null) {
                    memory[key] = bitmap
                    return bitmap
                }
            }
        }

        memory[key]?.let { return it }

        if (remoteUrl.isNullOrBlank()) return null
        val bytes = fetchBytes(remoteUrl) ?: return null
        persistCover(videoId, bytes)
        val bitmap = decode(bytes) ?: return null
        memory[key] = bitmap
        return bitmap
    }

    // -- Local pinned cover ------------------------------------------------------------------

    private fun coversDirectory(): Path? = try {
        val root = cacheRoot().toAbsolutePath().normalize()
        val covers = root.resolve(COVERS_DIRECTORY).normalize()
        if (covers.startsWith(root)) covers else null
    } catch (_: Exception) {
        null
    }

    private fun cachedCoverFile(videoId: String): Path? {
        if (!SAFE_FILE_STEM.matches(videoId) || videoId == "." || videoId == "..") return null
        val directory = coversDirectory() ?: return null
        return COVER_EXTENSIONS
            .asSequence()
            .map { extension -> directory.resolve("$videoId.$extension") }
            .firstOrNull { candidate ->
                val normalized = candidate.normalize()
                normalized.startsWith(directory) && Files.isRegularFile(normalized)
            }
    }

    private fun readBytesOrNull(file: Path): ByteArray? = try {
        Files.readAllBytes(file).takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
        null
    }

    /**
     * Persists a proxied download next to the pinned offline covers so MPRIS can expose a local
     * file URI. The actual image type is sniffed, because YouTube URLs often have no extension.
     */
    private fun persistCover(videoId: String, bytes: ByteArray): Path? {
        if (!SAFE_FILE_STEM.matches(videoId) || videoId == "." || videoId == ".." || bytes.isEmpty()) return null
        val directory = coversDirectory() ?: return null
        return try {
            Files.createDirectories(directory)
            val target = directory.resolve("$videoId.${imageExtension(bytes)}")
            val temporary = Files.createTempFile(directory, ".$videoId-", ".tmp")
            try {
                Files.write(temporary, bytes)
                Files.move(
                    temporary,
                    target,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                Files.move(temporary, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
            target.takeIf { Files.isRegularFile(it) }
        } catch (_: Exception) {
            null
        }
    }

    private fun imageExtension(bytes: ByteArray): String = when {
        bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "jpg"
        bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() -> "png"
        bytes.size >= 12 && bytes[0] == 'R'.code.toByte() && bytes[8] == 'W'.code.toByte() -> "webp"
        else -> "jpg"
    }

    // -- Network -----------------------------------------------------------------------------

    private suspend fun fetchBytes(remoteUrl: String): ByteArray? {
        val request = try {
            Request.Builder()
                .url(remoteUrl)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "image/*")
                .get()
                .build()
        } catch (_: IllegalArgumentException) {
            return null
        }

        var attempt = 0
        while (true) {
            attempt++
            when (val outcome = execute(request)) {
                is FetchOutcome.Success -> return outcome.bytes
                FetchOutcome.Retryable -> {
                    if (attempt < MAX_ATTEMPTS) {
                        if (!pauseBeforeRetry()) return null
                    } else {
                        return null
                    }
                }
                FetchOutcome.Discard -> return null
            }
        }
    }

    private fun pauseBeforeRetry(): Boolean = try {
        sleep(RETRY_DELAY_MS)
        true
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }

    private suspend fun execute(request: Request): FetchOutcome =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resume(FetchOutcome.Retryable)
                }

                override fun onResponse(call: Call, response: Response) {
                    val outcome = response.use { result ->
                        when {
                            result.isSuccessful -> try {
                                val bytes = result.body.bytes()
                                if (bytes.isEmpty()) FetchOutcome.Discard else FetchOutcome.Success(bytes)
                            } catch (_: IOException) {
                                FetchOutcome.Retryable
                            }
                            result.code in RETRYABLE_STATUS -> FetchOutcome.Retryable
                            else -> FetchOutcome.Discard
                        }
                    }
                    if (continuation.isActive) continuation.resume(outcome)
                }
            })
        }

    private fun decode(bytes: ByteArray): ImageBitmap? = try {
        if (bytes.isEmpty()) null else SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap()
    } catch (_: Exception) {
        null
    }

    private fun cacheKey(videoId: String, remoteUrl: String?): String =
        videoId + KEY_SEPARATOR + remoteUrl.orEmpty()

    // -- In-memory LRU -----------------------------------------------------------------------

    private class MemoryCache(private val maxEntries: Int) {
        private val entries = object : LinkedHashMap<String, ImageBitmap>(maxEntries, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>): Boolean =
                size > maxEntries
        }

        @Synchronized
        operator fun get(key: String): ImageBitmap? = entries[key]

        @Synchronized
        operator fun set(key: String, value: ImageBitmap) {
            entries[key] = value
        }

        @Synchronized
        fun clear() {
            entries.clear()
        }
    }

    private sealed interface FetchOutcome {
        class Success(val bytes: ByteArray) : FetchOutcome
        data object Retryable : FetchOutcome
        data object Discard : FetchOutcome
    }

    companion object {
        /** Maximum number of decoded covers kept in memory. */
        internal const val MAX_MEMORY_ENTRIES = 80

        private const val MAX_ID_LENGTH = 128
        private const val MAX_ATTEMPTS = 2
        private const val RETRY_DELAY_MS = 250L
        private const val COVERS_DIRECTORY = "covers"
        private const val KEY_SEPARATOR = "\u0000"
        private const val USER_AGENT = "Prismy/0.1 (Compose Desktop)"

        private val COVER_EXTENSIONS = listOf("jpg", "jpeg", "png", "webp")
        private val RETRYABLE_STATUS = setOf(408, 429, 500, 502, 503, 504)
        private val SAFE_FILE_STEM = Regex("[A-Za-z0-9_-]+")
    }
}

/**
 * Loads a cover with [loader] and keeps it for the composition, keyed by `videoId` + `remoteUrl`.
 * The producer is cancelled when the key changes or the composable leaves, which cancels the HTTP
 * call. A cover already in memory is shown immediately.
 */
@Composable
fun rememberProxiedImage(
    loader: ProxiedImageLoader,
    videoId: String?,
    remoteUrl: String?,
): ImageBitmap? {
    if (videoId.isNullOrBlank()) return null
    return key(loader, videoId, remoteUrl) {
        val state = produceState<ImageBitmap?>(
            initialValue = loader.peek(videoId, remoteUrl),
            key1 = videoId,
            key2 = remoteUrl,
        ) {
            value = loader.peek(videoId, remoteUrl) ?: loader.load(videoId, remoteUrl)
        }
        state.value
    }
}

/**
 * Cover art with a rounded placeholder and a short alpha fade-in once the bitmap is ready.
 * Nothing blocks: the placeholder is drawn immediately and replaced in place.
 */
@Composable
fun CoverImage(
    loader: ProxiedImageLoader,
    videoId: String?,
    remoteUrl: String?,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(12.dp),
    placeholderColor: Color = MaterialTheme.colorScheme.surfaceVariant,
) {
    val bitmap = rememberProxiedImage(loader, videoId, remoteUrl)
    val alpha by animateFloatAsState(
        targetValue = if (bitmap != null) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "coverAlpha",
    )

    Box(modifier = modifier.clip(shape).background(placeholderColor)) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize().alpha(alpha),
            )
        }
    }
}
