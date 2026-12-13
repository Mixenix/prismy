package io.prismy.core.storage

import io.prismy.core.music.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Clock
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Sequential offline download queue backed by an [OfflineContentSource] and the pinned offline
 * area of [CacheManager].
 *
 * The injected [scope] hosts a single worker that downloads one track at a time. Every download
 * is materialised below `<cacheRoot>/tmp/offline/<videoId>/` and is moved into the pinned
 * `audio/`, `covers/` and `lyrics/` directories only after the source finished. The cache row is
 * registered after the files are in place, so a failed download never leaves a pinned entry behind.
 *
 * The caller owns [scope] and is expected to supply a supervisor-backed scope (as the composition
 * root does for background work); [close] only cancels the manager's own worker and download jobs.
 */
class DefaultOfflineDownloadManager(
    private val source: OfflineContentSource,
    private val cache: CacheManager,
    private val cacheRoot: () -> Path,
    private val scope: CoroutineScope,
    private val clock: Clock = Clock.systemUTC(),
) : OfflineDownloadManager, AutoCloseable {

    private val lock = ReentrantLock()
    private val queue = ArrayDeque<Track>()

    private val _downloads = MutableStateFlow<List<OfflineDownload>>(emptyList())
    override val downloads: StateFlow<List<OfflineDownload>> = _downloads.asStateFlow()

    private var workerJob: Job? = null
    private var active: ActiveDownload? = null
    private var closed = false

    override suspend fun enqueue(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        lock.withLock {
            if (closed) return@withLock
            val current = _downloads.value
            val seen = HashSet<String>()
            val additions = mutableListOf<Track>()
            for (track in tracks) {
                if (!seen.add(track.videoId)) continue
                val existing = current.firstOrNull { it.track.videoId == track.videoId }
                when (existing?.state) {
                    DownloadState.QUEUED,
                    DownloadState.DOWNLOADING,
                    DownloadState.COMPLETED,
                    -> continue
                    null,
                    DownloadState.FAILED,
                    DownloadState.CANCELLED,
                    -> additions += track
                }
            }
            if (additions.isEmpty()) return@withLock
            val retriedIds = additions.mapTo(HashSet()) { it.videoId }
            val kept = current.filterNot { entry ->
                entry.track.videoId in retriedIds &&
                    (entry.state == DownloadState.FAILED || entry.state == DownloadState.CANCELLED)
            }
            _downloads.value = kept + additions.map { OfflineDownload(track = it) }
            queue.addAll(additions)
            ensureWorkerLocked()
        }
    }

    /** Resolves every track of [albumId] through [source] and appends the new ones to the queue. */
    suspend fun enqueueAlbum(albumId: String) {
        enqueue(source.albumTracks(albumId))
    }

    /** Resolves every track of [playlistId] through [source] and appends the new ones to the queue. */
    suspend fun enqueuePlaylist(playlistId: String) {
        enqueue(source.playlistTracks(playlistId))
    }

    override suspend fun cancel(videoId: String) {
        var running: Job? = null
        var cancelled = false
        lock.withLock {
            val entry = _downloads.value.firstOrNull { it.track.videoId == videoId }
            when (entry?.state) {
                DownloadState.QUEUED -> {
                    queue.removeAll { it.videoId == videoId }
                    cancelled = true
                }
                DownloadState.DOWNLOADING -> {
                    running = active?.takeIf { it.track.videoId == videoId }?.job
                    cancelled = true
                }
                null,
                DownloadState.COMPLETED,
                DownloadState.FAILED,
                DownloadState.CANCELLED,
                -> Unit
            }
        }
        if (!cancelled) return
        running?.cancel()
        val root = rootDirectory()
        deleteTemporaryDirectory(root, videoId)
        finish(videoId, DownloadState.CANCELLED)
    }

    /** Cancels the worker and every download it is currently running. */
    override fun close() {
        var worker: Job? = null
        var download: Job? = null
        lock.withLock {
            closed = true
            worker = workerJob
            download = active?.job
            workerJob = null
        }
        worker?.cancel()
        download?.cancel()
    }

    private suspend fun runWorker() {
        val self = currentCoroutineContext()[Job]
        while (true) {
            val claimed = lock.withLock {
                val next = claimNext()
                if (next == null && workerJob === self) workerJob = null
                next
            } ?: break
            try {
                claimed.job.join()
            } finally {
                lock.withLock {
                    if (active?.job === claimed.job) active = null
                }
            }
        }
    }

    private fun ensureWorkerLocked() {
        if (closed) return
        val current = workerJob
        if (current == null || current.isCompleted) {
            workerJob = scope.launch { runWorker() }
        }
    }

    private fun claimNext(): ActiveDownload? {
        while (true) {
            val next = queue.removeFirstOrNull() ?: return null
            val current = _downloads.value
            val index = current.indexOfFirst { it.track.videoId == next.videoId }
            if (index < 0 || current[index].state != DownloadState.QUEUED) continue
            _downloads.value = current.toMutableList().also {
                it[index] = it[index].copy(
                    state = DownloadState.DOWNLOADING,
                    progressPercent = 0,
                    error = null,
                )
            }
            val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                performDownload(next)
            }
            return ActiveDownload(next, job).also { active = it }
        }
    }

    private suspend fun performDownload(track: Track) {
        if (!isSafeVideoId(track.videoId)) {
            finish(track.videoId, DownloadState.FAILED, error = INVALID_TRACK_MESSAGE)
            return
        }
        val root = rootDirectory()
        val temporary = temporaryDirectory(root, track.videoId)
        var published: PublishedFiles? = null
        try {
            Files.createDirectories(temporary)
            val content = source.download(track, temporary) { percent ->
                reportProgress(track.videoId, percent)
            }
            currentCoroutineContext().ensureActive()
            published = publish(root, track, content)
            currentCoroutineContext().ensureActive()
            cache.pinOffline(published.entry)
            deleteTemporaryDirectory(root, track.videoId)
            finish(track.videoId, DownloadState.COMPLETED)
        } catch (cancelled: CancellationException) {
            discardOnCancellation(published)
            deleteTemporaryDirectory(root, track.videoId)
            finish(track.videoId, DownloadState.CANCELLED)
            throw cancelled
        } catch (error: Throwable) {
            published?.let { deleteFiles(it.files) }
            deleteTemporaryDirectory(root, track.videoId)
            finish(track.videoId, DownloadState.FAILED, error = failureMessage(error))
        }
    }

    private suspend fun discardOnCancellation(published: PublishedFiles?) {
        if (published == null) return
        withContext(NonCancellable) {
            try {
                cache.unpin(published.entry.videoId)
            } catch (_: Exception) {
            }
            deleteFiles(published.files)
        }
    }

    private fun publish(root: Path, track: Track, content: OfflineContent): PublishedFiles {
        val audioRelativePath = "$AUDIO_DIRECTORY/${track.videoId}.${audioExtension(content.audioExtension)}"
        val audioTarget = resolveInside(root, audioRelativePath)
            ?: throw IOException("downloaded audio path leaves the cache directory")
        val sizeBytes = fileSize(content.audioFile)
        if (!moveFile(content.audioFile, audioTarget)) {
            throw IOException("downloaded audio could not be stored")
        }
        val files = mutableListOf(audioTarget)

        val coverRelativePath = content.coverFile?.let { cover ->
            val relative = "$COVERS_DIRECTORY/${track.videoId}.${coverExtension(cover)}"
            val target = resolveInside(root, relative) ?: return@let null
            if (moveFile(cover, target)) {
                files.add(target)
                relative
            } else {
                null
            }
        }

        val lyricsRelativePath = content.lyricsText?.takeIf { it.isNotBlank() }?.let { text ->
            val relative = "$LYRICS_DIRECTORY/${track.videoId}.lrc"
            val target = resolveInside(root, relative) ?: return@let null
            if (writeLyrics(target, text)) {
                files.add(target)
                relative
            } else {
                null
            }
        }

        val entry = CacheEntry(
            videoId = track.videoId,
            audioRelativePath = audioRelativePath,
            coverRelativePath = coverRelativePath,
            lyricsRelativePath = lyricsRelativePath,
            sizeBytes = sizeBytes,
            lastAccessedAt = clock.instant(),
            pinnedOffline = true,
            title = track.title,
            artist = track.artistLine,
            durationMs = track.durationSeconds?.let { it * 1000L },
        )
        return PublishedFiles(entry, files.toList())
    }

    private fun moveFile(source: Path, target: Path): Boolean = try {
        Files.createDirectories(target.parent)
        try {
            Files.move(
                source,
                target,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
        true
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun writeLyrics(target: Path, text: String): Boolean = try {
        writeAtomically(target, text.toByteArray())
        true
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun reportProgress(videoId: String, percent: Int) {
        val progress = percent.coerceIn(0, 100)
        lock.withLock {
            val current = _downloads.value
            val index = current.indexOfFirst { it.track.videoId == videoId }
            if (index < 0) return
            val entry = current[index]
            if (entry.state != DownloadState.DOWNLOADING || progress <= entry.progressPercent) return
            _downloads.value = current.toMutableList().also {
                it[index] = entry.copy(progressPercent = progress)
            }
        }
    }

    private fun finish(videoId: String, state: DownloadState, error: String? = null) {
        lock.withLock {
            val current = _downloads.value
            val index = current.indexOfFirst { it.track.videoId == videoId }
            if (index < 0) return
            val entry = current[index]
            val allowed = when (state) {
                DownloadState.CANCELLED ->
                    entry.state == DownloadState.QUEUED || entry.state == DownloadState.DOWNLOADING
                else -> entry.state == DownloadState.DOWNLOADING
            }
            if (!allowed) return
            val progress = when (state) {
                DownloadState.COMPLETED -> 100
                DownloadState.CANCELLED -> 0
                else -> entry.progressPercent
            }
            _downloads.value = current.toMutableList().also {
                it[index] = entry.copy(state = state, progressPercent = progress, error = error)
            }
        }
    }

    private fun rootDirectory(): Path = cacheRoot().toAbsolutePath().normalize()

    private fun temporaryDirectory(root: Path, videoId: String): Path =
        root.resolve(TEMP_DIRECTORY).resolve(OFFLINE_DIRECTORY).resolve(videoId)

    private fun deleteTemporaryDirectory(root: Path, videoId: String) {
        val directory = temporaryDirectory(root, videoId)
        deleteRecursively(directory)
        try {
            Files.deleteIfExists(directory.parent)
        } catch (_: IOException) {
        } catch (_: SecurityException) {
        }
    }

    private fun deleteRecursively(path: Path) {
        try {
            path.toFile().deleteRecursively()
        } catch (_: Exception) {
        }
    }

    private fun deleteFiles(files: List<Path>) {
        for (file in files) {
            try {
                Files.deleteIfExists(file)
            } catch (_: IOException) {
            } catch (_: SecurityException) {
            }
        }
    }

    private fun resolveInside(root: Path, relativePath: String): Path? {
        val resolved = root.resolve(relativePath).normalize()
        return resolved.takeIf { it.startsWith(root) && it != root }
    }

    private fun fileSize(path: Path): Long = try {
        Files.size(path)
    } catch (_: IOException) {
        0L
    } catch (_: SecurityException) {
        0L
    }

    private fun audioExtension(extension: String): String {
        val normalized = extension.trim().removePrefix(".").lowercase()
        return normalized.takeIf { it.matches(EXTENSION_PATTERN) } ?: DEFAULT_AUDIO_EXTENSION
    }

    private fun coverExtension(cover: Path): String {
        val extension = cover.fileName?.toString()?.substringAfterLast('.', "")?.trim()?.lowercase()
        return extension?.takeIf { it.isNotEmpty() && it.matches(EXTENSION_PATTERN) } ?: DEFAULT_COVER_EXTENSION
    }

    private fun isSafeVideoId(videoId: String): Boolean =
        videoId.isNotBlank() &&
            videoId != "." &&
            videoId != ".." &&
            videoId.none { it == '/' || it == '\\' || it == '\u0000' }

    private fun failureMessage(error: Throwable): String {
        val kind = error::class.simpleName ?: "error"
        val detail = error.message
            ?.replace(URL_PATTERN, REDACTED)
            ?.replace(SECRET_PARAMETER_PATTERN, "$1=$REDACTED")
            ?.trim()
            ?.take(MAX_ERROR_LENGTH)
            ?.takeIf { it.isNotEmpty() }
        return if (detail == null) "Download failed ($kind)" else "Download failed ($kind): $detail"
    }

    private class ActiveDownload(val track: Track, val job: Job)

    private class PublishedFiles(val entry: CacheEntry, val files: List<Path>)

    private companion object {
        const val TEMP_DIRECTORY = "tmp"
        const val OFFLINE_DIRECTORY = "offline"
        const val AUDIO_DIRECTORY = "audio"
        const val COVERS_DIRECTORY = "covers"
        const val LYRICS_DIRECTORY = "lyrics"
        const val DEFAULT_AUDIO_EXTENSION = "bin"
        const val DEFAULT_COVER_EXTENSION = "jpg"
        const val MAX_ERROR_LENGTH = 200
        const val REDACTED = "[redacted]"
        const val INVALID_TRACK_MESSAGE = "Download failed: invalid track identifier"

        val EXTENSION_PATTERN = Regex("[a-z0-9]{1,8}")
        val URL_PATTERN = Regex("[A-Za-z][A-Za-z0-9+.-]*://\\S+")
        val SECRET_PARAMETER_PATTERN =
            Regex("(?i)\\b(token|secret|key|signature|sig|password|auth)=([^\\s&,;]+)")
    }
}
