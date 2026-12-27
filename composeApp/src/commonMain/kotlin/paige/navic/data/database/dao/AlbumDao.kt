package paige.navic.data.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.RawQuery
import androidx.room3.RoomRawQuery
import androidx.room3.Transaction
import kotlinx.coroutines.flow.Flow
import paige.navic.data.database.entities.AlbumEntity
import paige.navic.data.database.entities.SongEntity
import paige.navic.data.database.relations.AlbumWithSongs
import paige.navic.util.core.Logger
import kotlin.time.Instant

data class AlbumArtistArtwork(
	val artistId: String?,
	val artistName: String?,
	val coverArtId: String?,
	val year: Int?,
	val name: String
)

data class AlbumGenreMetadata(
	val albumId: String,
	val genre: String?,
	val genres: List<String>,
	val coverArtId: String,
	val songCount: Int
)

data class AlbumSongSortMetadata(
	val albumId: String,
	val createdAt: Instant
)

@Dao
interface AlbumDao {
	@Query(
		"""
		SELECT albumId, genre, genres, coverArtId, songCount
		FROM AlbumEntity
		ORDER BY year DESC, name COLLATE NOCASE ASC
		"""
	)
	fun observeAlbumGenreMetadata(): Flow<List<AlbumGenreMetadata>>

	@Query("SELECT albumId, createdAt FROM AlbumEntity")
	fun observeSongSortMetadata(): Flow<List<AlbumSongSortMetadata>>

	@Query("SELECT albumId, createdAt FROM AlbumEntity")
	suspend fun getSongSortMetadata(): List<AlbumSongSortMetadata>

	@Transaction
	@Query(
		"""
		SELECT * FROM AlbumEntity
		WHERE LOWER(genre) = LOWER(:candidateTerm)
			OR genres LIKE :candidatePattern ESCAPE '\'
		ORDER BY year DESC, name COLLATE NOCASE ASC
		"""
	)
	fun getAlbumsByGenre(
		candidateTerm: String,
		candidatePattern: String
	): Flow<List<AlbumWithSongs>>

	@Transaction
	@Query("SELECT * FROM AlbumEntity ORDER BY name ASC")
	fun getAllAlbums(): Flow<List<AlbumWithSongs>>

	@Transaction
	@Query("SELECT * FROM AlbumEntity ORDER BY name ASC")
	suspend fun getAllAlbumsList(): List<AlbumWithSongs>

	@Transaction
	@RawQuery
	suspend fun getAlbumsByQuery(query: RoomRawQuery): List<AlbumWithSongs>

	@Transaction
	@RawQuery(observedEntities = [AlbumEntity::class, SongEntity::class])
	fun getAlbumsByQueryFlow(query: RoomRawQuery): Flow<List<AlbumWithSongs>>

	@Transaction
	@Query("SELECT * FROM AlbumEntity")
	suspend fun getAllAlbumEntities(): List<AlbumEntity>

	@Query("SELECT COUNT(albumId) FROM AlbumEntity")
	suspend fun getAlbumCount(): Int

	@Transaction
	@Query("SELECT * FROM AlbumEntity WHERE albumId = :albumId LIMIT 1")
	suspend fun getAlbumById(albumId: String): AlbumWithSongs?

	@Query("SELECT EXISTS(SELECT 1 FROM AlbumEntity WHERE albumId = :albumId AND starredAt IS NOT NULL)")
	suspend fun isAlbumStarred(albumId: String): Boolean

	@Query("SELECT userRating FROM AlbumEntity WHERE albumId = :albumId")
	suspend fun getAlbumRating(albumId: String): Int?

	@Transaction
	@Query("SELECT * FROM AlbumEntity WHERE artistId = :artistId ORDER BY year DESC, name COLLATE NOCASE ASC")
	fun getAlbumsByArtist(artistId: String): Flow<List<AlbumWithSongs>>

	@Transaction
	@Query("SELECT * FROM AlbumEntity WHERE artistName = :artistName ORDER BY year DESC, name COLLATE NOCASE ASC")
	fun getAlbumsByArtistName(artistName: String): Flow<List<AlbumWithSongs>>

	/** Candidates for a credited name inside combined credits; callers keep exact credit matches. */
	@Transaction
	@Query("SELECT * FROM AlbumEntity WHERE artistName LIKE '%' || :artistName || '%' ORDER BY year DESC, name COLLATE NOCASE ASC")
	fun getAlbumsByArtistNameContaining(artistName: String): Flow<List<AlbumWithSongs>>

	@Transaction
	@Query("SELECT * FROM AlbumEntity WHERE artistId = :artistId AND albumId != :albumId ORDER BY year DESC, name COLLATE NOCASE ASC")
	fun getAlbumsByArtistExcluding(artistId: String, albumId: String): Flow<List<AlbumWithSongs>>

	@Transaction
	@Query("SELECT * FROM AlbumEntity WHERE name LIKE '%' || :query || '%' COLLATE NOCASE")
	suspend fun searchAlbumsList(query: String): List<AlbumWithSongs>

	@Insert(onConflict = OnConflictStrategy.REPLACE)
	suspend fun insertAlbum(album: AlbumEntity)

	@Query("UPDATE AlbumEntity SET starredAt = :starredAt WHERE albumId = :albumId")
	suspend fun updateStarredAt(albumId: String, starredAt: Long?): Int

	@Query("UPDATE AlbumEntity SET userRating = :rating WHERE albumId = :albumId")
	suspend fun updateRating(albumId: String, rating: Int): Int

	@Transaction
	suspend fun setStarredAt(album: AlbumEntity, starredAt: Instant?) {
		if (updateStarredAt(album.albumId, starredAt?.toEpochMilliseconds()) == 0) {
			insertAlbum(album.copy(starredAt = starredAt))
		}
	}

	@Transaction
	suspend fun setRating(album: AlbumEntity, rating: Int) {
		if (updateRating(album.albumId, rating) == 0) insertAlbum(album.copy(userRating = rating))
	}

	@Insert(onConflict = OnConflictStrategy.REPLACE)
	suspend fun insertAlbums(albums: List<AlbumEntity>)

	@Insert(onConflict = OnConflictStrategy.IGNORE)
	suspend fun insertAlbumsIgnoringConflicts(albums: List<AlbumEntity>)

	@Query("DELETE FROM AlbumEntity WHERE albumId = :albumId")
	suspend fun deleteAlbum(albumId: String)

	@Query("DELETE FROM AlbumEntity")
	suspend fun clearAllAlbums()

	@Query("SELECT albumId FROM AlbumEntity")
	suspend fun getAllAlbumIds(): List<String>

	@Transaction
	@Query("SELECT * FROM AlbumEntity WHERE albumId IN (:ids)")
	suspend fun getAlbumsByIds(ids: List<String>): List<AlbumWithSongs>

	@Query(
		"""
		SELECT artistId, artistName, coverArtId, year, name
		FROM AlbumEntity
		WHERE coverArtId != ''
		ORDER BY year DESC, name COLLATE NOCASE ASC
		"""
	)
	fun observeAlbumArtistArtwork(): Flow<List<AlbumArtistArtwork>>

	@Query(
		"""
		SELECT artistId, artistName, coverArtId, year, name
		FROM AlbumEntity
		WHERE coverArtId != ''
			AND (
				artistId IN (:artistIds)
				OR LOWER(TRIM(artistName)) IN (:normalizedArtistNames)
			)
		ORDER BY year DESC, name COLLATE NOCASE ASC
		"""
	)
	fun observeAlbumArtistArtworkByIdentity(
		artistIds: List<String>,
		normalizedArtistNames: List<String>
	): Flow<List<AlbumArtistArtwork>>

	@Transaction
	suspend fun updateAllAlbums(remoteAlbums: List<AlbumEntity>) {
		val remoteIds = remoteAlbums.map { it.albumId }.toSet()
		getAllAlbumIds().forEach { localId ->
			if (localId !in remoteIds) {
				Logger.w("AlbumDao", "album $localId no longer exists remotely")
				deleteAlbum(localId)
			}
		}
		insertAlbums(remoteAlbums)
	}

	@Transaction
	suspend fun deleteObsoleteAlbums(remoteIds: Set<String>) {
		getAllAlbumIds().forEach { localId ->
			if (localId !in remoteIds) {
				Logger.w("AlbumDao", "album $localId no longer exists remotely")
				deleteAlbum(localId)
			}
		}
	}
}
