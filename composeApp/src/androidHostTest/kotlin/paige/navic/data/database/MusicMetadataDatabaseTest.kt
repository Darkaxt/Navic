package paige.navic.data.database

import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import paige.navic.data.database.entities.AlbumEntity
import paige.navic.data.database.entities.SongEntity
import paige.navic.domain.models.DomainExplicitStatus
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class MusicMetadataDatabaseTest {
	@Test
	fun editingStarAndRatingFromAnOldSnapshotPreservesBothFieldsAndNewMetadata() = runBlocking {
		val database = Room.inMemoryDatabaseBuilder<CacheDatabase>(RuntimeEnvironment.getApplication())
			.setDriver(AndroidSQLiteDriver()).build()
		try {
			val songs = database.songDao()
			val albums = database.albumDao()
			val starred = Instant.fromEpochMilliseconds(1_000L)
			val oldSong = SongEntity(songId = "song", title = "Old song title", artistName = "Artist",
				artistId = null, albumTitle = "Album", belongsToAlbumId = "album", parentId = null,
				comment = null, trackNumber = 1, discNumber = 1, isrc = emptyList(), year = null,
				genre = null, genres = emptyList(), moods = emptyList(), duration = 60.seconds,
				bpm = null, contributors = emptyList(), userRating = null, averageRating = null,
				bitRate = null, bitDepth = null, sampleRate = null, audioChannelCount = null, replayGain = null,
				fileSize = 100L, fileExtension = "flac", mimeType = "audio/flac", filePath = null,
				starredAt = null, coverArtId = null, musicBrainzId = null, explicitStatus = DomainExplicitStatus.Unknown)
			val oldAlbum = AlbumEntity(albumId = "album", name = "Old album title", artistName = "Artist",
				artistId = null, year = null, coverArtId = "album", genre = null, genres = emptyList(),
				songCount = 1, duration = 60.seconds, createdAt = Instant.fromEpochMilliseconds(0),
				starredAt = null, lastPlayedAt = null, userRating = null, version = null, musicBrainzId = null)
			songs.insertSong(oldSong.copy(title = "New song title"))
			albums.insertAlbum(oldAlbum.copy(name = "New album title"))

			songs.setStarredAt(oldSong, starred)
			songs.setRating(oldSong, 4)
			albums.setRating(oldAlbum, 5)
			albums.setStarredAt(oldAlbum, starred)

			assertEquals(oldSong.copy(title = "New song title", starredAt = starred, userRating = 4), songs.getSongById("song"))
			assertEquals(oldAlbum.copy(name = "New album title", starredAt = starred, userRating = 5), albums.getAlbumById("album")?.album)
		} finally {
			database.close()
		}
	}
}
