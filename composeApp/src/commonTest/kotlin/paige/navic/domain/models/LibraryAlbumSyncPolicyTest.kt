package paige.navic.domain.models

import paige.navic.data.database.entities.AlbumEntity
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

// #92 F7: the hourly library sync re-fetched every album; it now fetches only changed ones.
class LibraryAlbumSyncPolicyTest {
	private val stored = AlbumEntity(
		albumId = "album-a",
		name = "Album",
		artistName = "Artist",
		artistId = "artist-a",
		year = 2001,
		coverArtId = "al-a",
		genre = "Rock",
		genres = listOf("Rock"),
		songCount = 10,
		duration = 42.minutes,
		createdAt = Instant.fromEpochMilliseconds(1_000L),
		starredAt = null,
		lastPlayedAt = null,
		playCount = 3,
		userRating = null,
		version = null,
		musicBrainzId = null
	)

	@Test
	fun anUnchangedAlbumIsNotFetchedAgain() {
		assertFalse(libraryAlbumNeedsFetch(stored.copy(), stored))
	}

	@Test
	fun serverNanosecondTimestampsMatchTheMillisecondStoredRow() {
		// Navidrome sends e.g. 2026-07-09T22:48:55.506772941Z; Room keeps milliseconds.
		val summary = stored.copy(
			createdAt = Instant.parse("2026-07-09T22:48:55.506772941Z"),
			lastPlayedAt = Instant.parse("2026-12-14T05:45:04.98823574Z"),
			genres = listOf("Rock", "Pop")
		)
		val row = summary.copy(
			createdAt = Instant.fromEpochMilliseconds(summary.createdAt.toEpochMilliseconds()),
			lastPlayedAt = Instant.fromEpochMilliseconds(summary.lastPlayedAt!!.toEpochMilliseconds())
		)
		assertFalse(libraryAlbumNeedsFetch(summary, row))
		assertTrue(libraryAlbumNeedsFetch(summary, row.copy(createdAt = Instant.fromEpochMilliseconds(5_000L))))
	}

	@Test
	fun fieldsTheAlbumListOmitsDoNotForceAFetch() {
		// getAlbums entries carry no userRating/version; the stored detail row has 0 and "".
		val row = stored.copy(userRating = 0, version = "", musicBrainzId = "")
		assertFalse(libraryAlbumNeedsFetch(row.copy(userRating = null, version = null, musicBrainzId = null), row))
		assertTrue(libraryAlbumNeedsFetch(row.copy(userRating = 4), row))
	}

	@Test
	fun newAndChangedAlbumsAreFetched() {
		assertTrue(libraryAlbumNeedsFetch(stored, null))
		assertTrue(libraryAlbumNeedsFetch(stored.copy(songCount = 11), stored))
		assertTrue(libraryAlbumNeedsFetch(stored.copy(playCount = 4), stored))
		assertTrue(libraryAlbumNeedsFetch(stored.copy(starredAt = Instant.fromEpochMilliseconds(2_000L)), stored))
		assertTrue(libraryAlbumNeedsFetch(stored.copy(coverArtId = "al-a-2"), stored))
		kotlin.test.assertEquals(listOf("songCount", "playCount"), libraryAlbumChangedFields(stored.copy(songCount = 11, playCount = 4), stored))
		kotlin.test.assertEquals(listOf("new"), libraryAlbumChangedFields(stored, null))
	}

	@Test
	fun skippedAlbumsKeepTheirSongsAndADailyCompletePassStillRuns() {
		val repository = source("domain/repositories/DbRepository.kt")
		assertContains(repository, "fetchedAlbumIds = allValidAlbumIds + skippedAlbumIds")
		assertContains(repository, "fetchedSongIds = allValidSongIds + skippedAlbumSongIds")
		assertContains(repository, "runLibraryAlbumSyncWorkers(albumsToFetch)")
		val sync = source("domain/manager/SyncManager.kt")
		assertContains(sync, "private val completeLibrarySyncThreshold = 24.hours")
		assertContains(sync, "val complete = forceFull || currentTime -")
		assertContains(sync, "if (complete) preferenceManager.lastCompleteLibrarySyncTime =")
	}

	private fun source(path: String): String =
		listOf(
			File("src/commonMain/kotlin/paige/navic/$path"),
			File("composeApp/src/commonMain/kotlin/paige/navic/$path")
		).firstOrNull { it.isFile }?.readText() ?: error("Could not locate $path")
}
