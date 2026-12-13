package io.prismy.core.audio

import java.nio.file.Path

/**
 * The only contact point between `:core-audio` and the storage-owned cache (see FR-STR-5).
 *
 * [onCompleted] is invoked on the stream server download thread exactly once, after the whole
 * contiguous body has been written to [file]. Implementations own publication (for example an
 * atomic move into the audio cache directory) and must be thread-safe; a failing implementation
 * must not prevent playback, so callers guard the call.
 */
interface StreamCachePort {

    fun onCompleted(videoId: String, extension: String, sizeBytes: Long, file: Path)

    fun cachedFile(videoId: String): Path?
}

class NoOpStreamCachePort : StreamCachePort {

    override fun onCompleted(videoId: String, extension: String, sizeBytes: Long, file: Path) = Unit

    override fun cachedFile(videoId: String): Path? = null
}
