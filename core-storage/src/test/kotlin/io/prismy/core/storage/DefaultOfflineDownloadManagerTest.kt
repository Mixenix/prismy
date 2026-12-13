package io.prismy.core.storage

import io.prismy.core.music.Track
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.ZoneOffset
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultOfflineDownloadManagerTest {

    @TempDir
    lateinit var tempDir: Path

    private lateinit var database: Database
    private lateinit var cacheRoot: Path
    private lateinit var cache: DefaultCacheManager

    private val fixedClock: Clock = Clock.fixed(TEST_INSTANT, ZoneOffset.UTC)

    @BeforeEach
    fun setUp() {
        cacheRoot = tempDir.resolve("cache")
        database = openTestDatabase(tempDir)
        cache = DefaultCacheManager(database, { cacheRoot }, { Long.MAX_VALUE }, fixedClock)
    }

    @AfterEach
    fun tearDown() {
        database.close()
    }

    @Test
    fun `downloads run sequentially in enqueue order and report progress`() = runTest {
        val source = FakeOfflineContentSource()
        source.gate("track-a")
        source.gate("track-b")
        source.progress("track-a", 10, 50)
        val manager = newManager(source)
        val snapshots = recordSnapshots(manager)

        manager.enqueue(listOf(testTrack("track-a"), testTrack("track-b")))

        manager.awaitState("track-a", DownloadState.DOWNLOADING)
        assertEquals(listOf("track-a"), source.started.toList())
        assertEquals(
            DownloadState.QUEUED,
            manager.downloads.value.single { it.track.videoId == "track-b" }.state,
        )

        source.gate("track-a").complete(Unit)
        manager.awaitState("track-a", DownloadState.COMPLETED)
        manager.awaitState("track-b", DownloadState.DOWNLOADING)
        assertEquals(1, source.maxActive)

        source.gate("track-b").complete(Unit)
        manager.awaitAllCompleted(2)

        assertEquals(
            listOf("track-a", "track-b"),
            manager.downloads.value.map { it.track.videoId },
        )
        assertEquals(listOf("track-a", "track-b"), source.started.toList())
        assertEquals(1, source.maxActive)
        assertEquals(
            listOf(
                DownloadState.QUEUED,
                DownloadState.DOWNLOADING,
                DownloadState.COMPLETED,
            ),
            statesFor(snapshots, "track-a"),
        )
        val progress = progressFor(snapshots, "track-a")
        assertEquals(progress.sorted(), progress)
        assertEquals(100, progress.last())
        assertTrue(progress.containsAll(listOf(10, 50)))
        assertNoTemporaryFiles()
    }

    @Test
    fun `completion pins audio cover and lyrics in the cache`() = runTest {
        val source = FakeOfflineContentSource().apply {
            includeCover = true
            includeLyrics = true
        }
        val manager = newManager(source)

        manager.enqueue(listOf(testTrack("track-a")))
        manager.awaitState("track-a", DownloadState.COMPLETED)

        val entry = assertNotNull(cache.find("track-a"))
        assertTrue(entry.pinnedOffline)
        assertEquals("audio/track-a.webm", entry.audioRelativePath)
        assertEquals("covers/track-a.jpg", entry.coverRelativePath)
        assertEquals("lyrics/track-a.lrc", entry.lyricsRelativePath)
        assertEquals(FakeOfflineContentSource.AUDIO_BYTES.toLong(), entry.sizeBytes)
        assertEquals(TEST_INSTANT, entry.lastAccessedAt)
        assertEquals("Title track-a", entry.title)
        assertEquals("Artist track-a", entry.artist)
        assertEquals(180_000L, entry.durationMs)

        assertEquals(
            FakeOfflineContentSource.AUDIO_BYTES.toLong(),
            Files.size(cacheRoot.resolve("audio/track-a.webm")),
        )
        assertEquals(
            FakeOfflineContentSource.COVER_BYTES.toLong(),
            Files.size(cacheRoot.resolve("covers/track-a.jpg")),
        )
        assertEquals(source.lyricsText, Files.readString(cacheRoot.resolve("lyrics/track-a.lrc")))
        assertEquals(1, cache.stats().entryCount)
        assertEquals(FakeOfflineContentSource.AUDIO_BYTES.toLong(), cache.stats().pinnedBytes)
        assertNoTemporaryFiles()
    }

    @Test
    fun `missing cover or lyrics directories do not fail the download`() = runTest {
        Files.delete(cacheRoot.resolve("covers"))
        Files.write(cacheRoot.resolve("covers"), byteArrayOf(1))
        Files.delete(cacheRoot.resolve("lyrics"))
        Files.write(cacheRoot.resolve("lyrics"), byteArrayOf(1))
        val source = FakeOfflineContentSource().apply {
            includeCover = true
            includeLyrics = true
        }
        val manager = newManager(source)

        manager.enqueue(listOf(testTrack("track-a")))
        manager.awaitState("track-a", DownloadState.COMPLETED)

        val entry = assertNotNull(cache.find("track-a"))
        assertEquals("audio/track-a.webm", entry.audioRelativePath)
        assertNull(entry.coverRelativePath)
        assertNull(entry.lyricsRelativePath)
        assertTrue(Files.isRegularFile(cacheRoot.resolve("audio/track-a.webm")))
        assertNoTemporaryFiles()
    }

    @Test
    fun `a failed download reports a safe message and the queue continues`() = runTest {
        val source = FakeOfflineContentSource()
        source.fail(
            "track-a",
            IllegalStateException("stream failed for https://cdn.invalid/audio?token=s3cr3t"),
        )
        val manager = newManager(source)

        manager.enqueue(listOf(testTrack("track-a"), testTrack("track-b")))
        manager.awaitState("track-a", DownloadState.FAILED)
        manager.awaitState("track-b", DownloadState.COMPLETED)

        val failed = manager.downloads.value.single { it.track.videoId == "track-a" }
        val error = assertNotNull(failed.error)
        assertTrue(error.contains("Download failed"))
        assertFalse(error.contains("https://"))
        assertFalse(error.contains("cdn.invalid"))
        assertFalse(error.contains("s3cr3t"))
        assertNull(cache.find("track-a"))
        assertNotNull(cache.find("track-b"))
        assertEquals(
            listOf("track-a", "track-b"),
            manager.downloads.value.map { it.track.videoId },
        )
        assertNoTemporaryFiles()
    }

    @Test
    fun `cancelling a running download cleans it and continues with the queue`() = runTest {
        val source = FakeOfflineContentSource()
        source.gate("track-a")
        val manager = newManager(source)

        manager.enqueue(listOf(testTrack("track-a"), testTrack("track-b")))
        manager.awaitState("track-a", DownloadState.DOWNLOADING)
        assertTrue(Files.isDirectory(temporaryDirectoryFor("track-a")))

        manager.cancel("track-a")

        assertEquals(
            DownloadState.CANCELLED,
            manager.downloads.value.single { it.track.videoId == "track-a" }.state,
        )
        assertFalse(Files.exists(temporaryDirectoryFor("track-a")))
        manager.awaitState("track-b", DownloadState.COMPLETED)
        assertNull(cache.find("track-a"))
        assertNotNull(cache.find("track-b"))
        assertNoTemporaryFiles()
    }

    @Test
    fun `cancelling a queued download never starts it`() = runTest {
        val source = FakeOfflineContentSource()
        source.gate("track-a")
        val manager = newManager(source)

        manager.enqueue(listOf(testTrack("track-a"), testTrack("track-b")))
        manager.awaitState("track-a", DownloadState.DOWNLOADING)

        manager.cancel("track-b")

        assertEquals(
            DownloadState.CANCELLED,
            manager.downloads.value.single { it.track.videoId == "track-b" }.state,
        )
        source.gate("track-a").complete(Unit)
        manager.awaitState("track-a", DownloadState.COMPLETED)

        assertEquals(listOf("track-a"), source.started.toList())
        assertNull(cache.find("track-b"))
        assertNoTemporaryFiles()
    }

    @Test
    fun `enqueue deduplicates queued running and completed tracks`() = runTest {
        val source = FakeOfflineContentSource()
        source.gate("track-a")
        val manager = newManager(source)

        manager.enqueue(listOf(testTrack("track-a"), testTrack("track-a")))
        manager.awaitState("track-a", DownloadState.DOWNLOADING)
        manager.enqueue(listOf(testTrack("track-a")))
        assertEquals(1, manager.downloads.value.size)

        source.gate("track-a").complete(Unit)
        manager.awaitState("track-a", DownloadState.COMPLETED)
        manager.enqueue(listOf(testTrack("track-a")))

        assertEquals(1, manager.downloads.value.size)
        assertEquals(1, source.startedCount("track-a"))
        assertNoTemporaryFiles()
    }

    @Test
    fun `the worker stops once the queue drains`() = runTest {
        val source = FakeOfflineContentSource()
        val manager = DefaultOfflineDownloadManager(
            source = source,
            cache = cache,
            cacheRoot = { cacheRoot },
            scope = this,
            clock = fixedClock,
        )

        manager.enqueue(listOf(testTrack("track-a")))
        manager.awaitState("track-a", DownloadState.COMPLETED)

        assertEquals(1, source.startedCount("track-a"))
        assertNoTemporaryFiles()
    }

    @Test
    fun `close cancels the worker and the running download`() = runTest {
        val source = FakeOfflineContentSource()
        source.gate("track-a")
        val manager = newManager(source)

        manager.enqueue(listOf(testTrack("track-a")))
        manager.awaitState("track-a", DownloadState.DOWNLOADING)

        manager.close()
        manager.awaitState("track-a", DownloadState.CANCELLED)

        assertNull(cache.find("track-a"))
        assertNoTemporaryFiles()
    }

    @Test
    fun `album and playlist enqueue resolves tracks and deduplicates them`() = runTest {
        val source = FakeOfflineContentSource()
        source.albums["album-1"] = listOf(testTrack("track-b"), testTrack("track-c"))
        source.playlists["playlist-1"] = listOf(testTrack("track-c"), testTrack("track-d"))
        val manager = newManager(source)

        manager.enqueue(listOf(testTrack("track-a")))
        manager.enqueueAlbum("album-1")
        manager.enqueuePlaylist("playlist-1")
        manager.awaitAllCompleted(4)

        assertEquals(
            listOf("track-a", "track-b", "track-c", "track-d"),
            manager.downloads.value.map { it.track.videoId },
        )
        assertEquals(listOf("album-1"), source.albumRequests)
        assertEquals(listOf("playlist-1"), source.playlistRequests)
        for (videoId in listOf("track-a", "track-b", "track-c", "track-d")) {
            assertNotNull(cache.find(videoId))
        }
        assertNoTemporaryFiles()
    }

    @Test
    fun `re-enqueuing a failed track starts a new attempt`() = runTest {
        val source = FakeOfflineContentSource()
        source.fail("track-a", IOException("temporary source failure"))
        val manager = newManager(source)

        manager.enqueue(listOf(testTrack("track-a")))
        manager.awaitState("track-a", DownloadState.FAILED)

        source.clearFailure("track-a")
        manager.enqueue(listOf(testTrack("track-a")))
        manager.awaitState("track-a", DownloadState.COMPLETED)

        assertEquals(1, manager.downloads.value.size)
        assertEquals(2, source.startedCount("track-a"))
        assertNotNull(cache.find("track-a"))
        assertNoTemporaryFiles()
    }

    private fun TestScope.newManager(
        source: OfflineContentSource,
    ): DefaultOfflineDownloadManager = DefaultOfflineDownloadManager(
        source = source,
        cache = cache,
        cacheRoot = { cacheRoot },
        scope = backgroundScope,
        clock = fixedClock,
    )

    private fun TestScope.recordSnapshots(
        manager: DefaultOfflineDownloadManager,
    ): MutableList<List<OfflineDownload>> {
        val snapshots = Collections.synchronizedList(mutableListOf<List<OfflineDownload>>())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.downloads.collect { snapshot -> snapshots.add(snapshot) }
        }
        return snapshots
    }

    private suspend fun DefaultOfflineDownloadManager.awaitState(
        videoId: String,
        state: DownloadState,
    ) {
        downloads.first { snapshot ->
            snapshot.any { it.track.videoId == videoId && it.state == state }
        }
    }

    private suspend fun DefaultOfflineDownloadManager.awaitAllCompleted(expected: Int) {
        downloads.first { snapshot ->
            snapshot.size == expected && snapshot.all { it.state == DownloadState.COMPLETED }
        }
    }

    private fun statesFor(
        snapshots: List<List<OfflineDownload>>,
        videoId: String,
    ): List<DownloadState> = snapshots
        .mapNotNull { snapshot -> snapshot.firstOrNull { it.track.videoId == videoId }?.state }
        .distinct()

    private fun progressFor(
        snapshots: List<List<OfflineDownload>>,
        videoId: String,
    ): List<Int> = snapshots
        .mapNotNull { snapshot ->
            snapshot.firstOrNull { it.track.videoId == videoId }?.progressPercent
        }
        .distinct()

    private fun temporaryDirectoryFor(videoId: String): Path =
        cacheRoot.resolve("tmp").resolve("offline").resolve(videoId)

    private fun assertNoTemporaryFiles() {
        val leftovers = filesUnder(cacheRoot.resolve("tmp"))
        assertTrue(leftovers.isEmpty(), "temporary files left behind: $leftovers")
    }

    private fun filesUnder(directory: Path): List<Path> {
        if (!Files.exists(directory)) return emptyList()
        return Files.walk(directory).use { stream ->
            stream.filter { Files.isRegularFile(it) }.toList()
        }
    }
}

private class FakeOfflineContentSource : OfflineContentSource {

    val albums: MutableMap<String, List<Track>> = mutableMapOf()
    val playlists: MutableMap<String, List<Track>> = mutableMapOf()
    val albumRequests: MutableList<String> = mutableListOf()
    val playlistRequests: MutableList<String> = mutableListOf()
    val started: CopyOnWriteArrayList<String> = CopyOnWriteArrayList()
    val progressSteps: MutableMap<String, List<Int>> = mutableMapOf()
    val failures: MutableMap<String, Throwable> = mutableMapOf()

    private val lock = Any()
    private val gates: MutableMap<String, CompletableDeferred<Unit>> = mutableMapOf()
    private var active = 0

    var includeCover = false
    var includeLyrics = false
    var audioExtension = "webm"
    var coverExtension = "jpg"
    var lyricsText = "[00:00.00] synthetic lyric"

    @Volatile
    var maxActive = 0
        private set

    fun gate(videoId: String): CompletableDeferred<Unit> = synchronized(lock) {
        gates.getOrPut(videoId) { CompletableDeferred() }
    }

    fun progress(videoId: String, vararg steps: Int) {
        progressSteps[videoId] = steps.toList()
    }

    fun fail(videoId: String, error: Throwable) {
        failures[videoId] = error
    }

    fun clearFailure(videoId: String) {
        failures.remove(videoId)
    }

    fun startedCount(videoId: String): Int = started.count { it == videoId }

    override suspend fun albumTracks(albumId: String): List<Track> {
        albumRequests.add(albumId)
        return albums[albumId].orEmpty()
    }

    override suspend fun playlistTracks(playlistId: String): List<Track> {
        playlistRequests.add(playlistId)
        return playlists[playlistId].orEmpty()
    }

    override suspend fun download(
        track: Track,
        directory: Path,
        onProgress: (percent: Int) -> Unit,
    ): OfflineContent {
        started.add(track.videoId)
        synchronized(lock) {
            active += 1
            maxActive = maxOf(maxActive, active)
        }
        try {
            failures[track.videoId]?.let { throw it }
            for (step in progressSteps[track.videoId].orEmpty()) {
                onProgress(step)
                yield()
            }
            synchronized(lock) { gates[track.videoId] }?.await()
            Files.createDirectories(directory)
            val audio = directory.resolve("synthetic.$audioExtension")
            Files.write(audio, ByteArray(AUDIO_BYTES) { (track.videoId.length + it).toByte() })
            val cover = if (includeCover) {
                directory.resolve("synthetic-cover.$coverExtension").also {
                    Files.write(it, ByteArray(COVER_BYTES))
                }
            } else {
                null
            }
            return OfflineContent(
                audioFile = audio,
                audioExtension = audioExtension,
                coverFile = cover,
                lyricsText = lyricsText.takeIf { includeLyrics },
            )
        } finally {
            synchronized(lock) { active -= 1 }
        }
    }

    companion object {
        const val AUDIO_BYTES = 64
        const val COVER_BYTES = 16
    }
}
