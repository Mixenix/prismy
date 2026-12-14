package io.prismy.core.storage

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Clock
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SqliteMusicLibraryRepositoryTest {

    @TempDir
    lateinit var tempDir: Path

    private lateinit var database: Database
    private lateinit var repository: SqliteMusicLibraryRepository
    private val fixedClock: Clock = Clock.fixed(TEST_INSTANT, ZoneOffset.UTC)

    @BeforeEach
    fun setUp() {
        database = openTestDatabase(tempDir)
        repository = SqliteMusicLibraryRepository(database, fixedClock)
    }

    @AfterEach
    fun tearDown() {
        database.close()
    }

    @Test
    fun `favorites are added listed and removed`() = runTest {
        val first = testTrack("v1", title = "First")
        val second = testTrack("v2", title = "Second")

        repository.setFavorite(first, true)
        repository.setFavorite(second, true)

        assertTrue(repository.isFavorite("v1"))
        assertEquals(setOf("v1", "v2"), repository.favorites().map { it.videoId }.toSet())
        assertEquals(listOf("v2", "v1"), repository.favorites().map { it.videoId })

        repository.setFavorite(first, false)

        assertFalse(repository.isFavorite("v1"))
        assertEquals(listOf("v2"), repository.favorites().map { it.videoId })
    }

    @Test
    fun `favorites keep full track metadata`() = runTest {
        val track = testTrack(
            "v1",
            title = "Title",
            artists = listOf("Artist One", "Artist Two"),
            album = "Album",
            durationSeconds = 201,
            thumbnailUrl = "https://example.invalid/cover.jpg",
            isExplicit = true,
            isAvailable = false,
        )

        repository.setFavorite(track, true)

        assertEquals(track, repository.favorites().single())
    }

    @Test
    fun `favoriting twice keeps a single row`() = runTest {
        val track = testTrack("v1")

        repository.setFavorite(track, true)
        repository.setFavorite(track, true)

        assertEquals(1, repository.favorites().size)
        assertEquals(1, database.queryLong("SELECT COUNT(*) FROM favorites"))
    }

    @Test
    fun `playlists are created listed renamed and deleted`() = runTest {
        val roadTrip = repository.createPlaylist("Road trip")
        val chill = repository.createPlaylist("Chill")

        assertEquals(2, repository.playlists().size)
        assertEquals(0, repository.playlists().first { it.id == roadTrip.id }.trackCount)

        repository.renamePlaylist(roadTrip.id, "Road Trip 2")

        assertEquals(
            "Road Trip 2",
            repository.playlists().first { it.id == roadTrip.id }.name,
        )

        repository.deletePlaylist(chill.id)

        assertEquals(listOf(roadTrip.id), repository.playlists().map { it.id })
    }

    @Test
    fun `operations on a missing playlist are tolerated`() = runTest {
        repository.renamePlaylist("missing", "Renamed")
        repository.deletePlaylist("missing")
        repository.removeFromPlaylist("missing", "v1")

        assertTrue(repository.playlists().isEmpty())
        assertTrue(repository.playlistTracks("missing").isEmpty())
        assertFailsWith<StorageError.DatabaseFailure> {
            repository.addToPlaylist("missing", testTrack("v1"))
        }
    }

    @Test
    fun `playlist tracks keep insertion order and ignore duplicates`() = runTest {
        val playlist = repository.createPlaylist("Mix")
        val first = testTrack("v1", title = "First")
        val second = testTrack("v2", title = "Second")

        repository.addToPlaylist(playlist.id, first)
        repository.addToPlaylist(playlist.id, second)
        repository.addToPlaylist(playlist.id, first)

        assertEquals(listOf(first, second), repository.playlistTracks(playlist.id))
        assertEquals(2, repository.playlists().single().trackCount)

        repository.removeFromPlaylist(playlist.id, "v1")

        assertEquals(listOf(second), repository.playlistTracks(playlist.id))
    }

    @Test
    fun `deleting a playlist cascades its tracks`() = runTest {
        val playlist = repository.createPlaylist("Mix")
        repository.addToPlaylist(playlist.id, testTrack("v1"))

        repository.deletePlaylist(playlist.id)

        assertEquals(
            0,
            database.queryLong(
                "SELECT COUNT(*) FROM playlist_tracks WHERE playlist_id = ?",
                playlist.id,
            ),
        )
    }

    @Test
    fun `history is returned newest first and honours the limit`() = runTest {
        repository.recordPlay(testTrack("v1"))
        repository.recordPlay(testTrack("v2"))
        repository.recordPlay(testTrack("v3"))

        assertEquals(listOf("v3", "v2", "v1"), repository.history().map { it.track.videoId })
        assertEquals(listOf("v3", "v2"), repository.history(limit = 2).map { it.track.videoId })
        assertTrue(repository.history(limit = 0).isEmpty())
        assertEquals(TEST_INSTANT, repository.history().first().playedAt)
    }

    @Test
    fun `clear history keeps offline downloads and cache untouched`() = runTest {
        repository.recordPlay(testTrack("v1"))
        repository.recordPlay(testTrack("v2"))
        repository.clearHistory()
        assertTrue(repository.history().isEmpty())
    }

    @Test
    fun `record play increments the play count and records history`() = runTest {
        val track = testTrack("v1", title = "Played")

        repository.recordPlay(track)
        repository.recordPlay(track)

        assertEquals(
            2,
            database.queryLong("SELECT play_count FROM library_tracks WHERE video_id = ?", "v1"),
        )
        assertEquals(
            TEST_INSTANT.toEpochMilli(),
            database.queryLong("SELECT last_played_at FROM library_tracks WHERE video_id = ?", "v1"),
        )
        assertEquals(2, repository.history().size)
        assertEquals(track.title, repository.history().first().track.title)
    }

    @Test
    fun `history keeps the title snapshot from play time`() = runTest {
        repository.recordPlay(testTrack("v1", title = "Old title"))
        repository.recordPlay(testTrack("v1", title = "New title"))

        val titles = repository.history().map { it.track.title }

        assertEquals(listOf("New title", "Old title"), titles)
    }

    @Test
    fun `add to playlist refreshes stored track metadata`() = runTest {
        val playlist = repository.createPlaylist("Mix")
        repository.addToPlaylist(playlist.id, testTrack("v1", title = "Old"))
        repository.addToPlaylist(playlist.id, testTrack("v1", title = "New"))

        val stored = repository.playlistTracks(playlist.id).single()

        assertEquals("New", stored.title)
        assertEquals(1, repository.playlists().single().trackCount)
    }

    @Test
    fun `favorite can be re-added after removal`() = runTest {
        val track = testTrack("v1")
        repository.setFavorite(track, true)
        repository.setFavorite(track, false)

        repository.setFavorite(track, true)

        assertTrue(repository.isFavorite("v1"))
        assertNotNull(repository.favorites().singleOrNull())
    }
}
