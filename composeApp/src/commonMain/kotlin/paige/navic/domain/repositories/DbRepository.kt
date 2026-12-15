package paige.navic.domain.repositories

import androidx.room3.concurrent.AtomicInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import navic.composeapp.generated.resources.Res
import navic.composeapp.generated.resources.info_syncing
import navic.composeapp.generated.resources.info_syncing_albums
import navic.composeapp.generated.resources.info_syncing_artists
import navic.composeapp.generated.resources.info_syncing_finished
import navic.composeapp.generated.resources.info_syncing_genres
import navic.composeapp.generated.resources.info_syncing_playlists
import navic.composeapp.generated.resources.info_syncing_radios
import navic.composeapp.generated.resources.info_syncing_saved
import org.jetbrains.compose.resources.StringResource
import paige.navic.data.database.dao.AlbumDao
import paige.navic.data.database.dao.ArtistDao
import paige.navic.data.database.dao.GenreDao
import paige.navic.data.database.dao.LyricDao
import paige.navic.data.database.dao.PlaylistDao
import paige.navic.data.database.dao.RadioDao
import paige.navic.data.database.dao.SongDao
import paige.navic.data.database.dao.SyncActionDao
import paige.navic.data.database.entities.AlbumEntity
import paige.navic.data.database.entities.PlaylistEntity
import paige.navic.data.database.entities.PlaylistSongCrossRef
import paige.navic.data.database.entities.SongEntity
import paige.navic.data.database.mappers.toDomainModel
import paige.navic.data.database.mappers.toEntity
import paige.navic.domain.manager.SessionManager
import paige.navic.domain.models.DomainArtist
import paige.navic.domain.models.libraryAlbumChangedFields
import paige.navic.domain.models.libraryAlbumNeedsFetch
import paige.navic.domain.models.librarySyncDeletionPlan
import paige.navic.domain.models.withRetainedPlaylistSongs
import paige.navic.util.core.Logger
import kotlin.coroutines.cancellation.CancellationException
import dev.zt64.subsonic.api.model.Album as ApiAlbum
import dev.zt64.subsonic.api.model.AlbumListType as ApiAlbumListType

internal data class AlbumSyncSongArtistOverrides(
	val artistId: String?,
	val artistName: String?
)

internal fun albumSyncSongArtistOverrides(
	songArtistId: String?,
	songArtistName: String?,
	albumArtistId: String?,
	albumArtistName: String
): AlbumSyncSongArtistOverrides {
	val hasSongArtist = !songArtistId.isNullOrBlank() || !songArtistName.isNullOrBlank()
	return if (hasSongArtist) {
		AlbumSyncSongArtistOverrides(artistId = null, artistName = null)
	} else {
		AlbumSyncSongArtistOverrides(artistId = albumArtistId, artistName = albumArtistName)
	}
}

// Bound remote fan-out below database write batches so one sync cannot saturate I/O.
private const val LIBRARY_SYNC_NETWORK_CONCURRENCY = 8
private const val LIBRARY_DB_WRITE_BATCH_SIZE = 500
private const val LIBRARY_SONG_ACCUMULATION_LIMIT = 1_500

internal suspend fun <T> runLibraryAlbumSyncWorkers(
	summaries: Iterable<T>,
	processSummary: suspend (T) -> Unit
) {
	val summaryChannel = Channel<T>(capacity = LIBRARY_SYNC_NETWORK_CONCURRENCY)

	coroutineScope {
		launch {
			try {
				for (summary in summaries) {
					summaryChannel.send(summary)
				}
			} finally {
				summaryChannel.close()
			}
		}

		repeat(LIBRARY_SYNC_NETWORK_CONCURRENCY) {
			launch {
				for (summary in summaryChannel) {
					processSummary(summary)
				}
			}
		}
	}
}

class DbRepository(
	private val albumDao: AlbumDao,
	private val playlistDao: PlaylistDao,
	private val songDao: SongDao,
	private val genreDao: GenreDao,
	private val artistDao: ArtistDao,
	private val radioDao: RadioDao,
	private val lyricDao: LyricDao,
	private val syncDao: SyncActionDao,
	private val sessionManager: SessionManager
) {
	private val concurrentRequestLimit = Semaphore(LIBRARY_SYNC_NETWORK_CONCURRENCY)

	private suspend fun <T> runDbOp(block: suspend () -> T): Result<T> =
		withContext(Dispatchers.IO) {
			try {
				Result.success(block())
			} catch (e: Exception) {
				if (e is CancellationException) throw e
				Result.failure(e)
			}
		}

	suspend fun removeEverything(): Result<Unit> = runDbOp {
		albumDao.clearAllAlbums()
		playlistDao.clearAllPlaylists()
		songDao.clearAllSongs()
		genreDao.clearAllGenres()
		artistDao.clearAllArtists()
		radioDao.clearAllRadios()
		lyricDao.clearAllLyrics()
		syncDao.clearAllActions()
		Logger.i("DbRepository", "Database wiped completely.")
	}

	suspend fun syncEverything(
		complete: Boolean = true,
		onProgress: (Float, StringResource) -> Unit = { _, _ -> }
	): Result<Unit> = runDbOp {
		val progressCallback = { progress: Float, message: StringResource ->
			Logger.i("DbRepository", "$progress $message")
			onProgress(progress, message)
		}

		progressCallback(0.0f, Res.string.info_syncing)

		progressCallback(0.01f, Res.string.info_syncing_genres)
		syncGenres().getOrThrow()

		progressCallback(0.02f, Res.string.info_syncing_radios)
		syncRadios().getOrThrow()

		progressCallback(0.04f, Res.string.info_syncing_artists)
		syncArtists().getOrThrow()

		progressCallback(0.07f, Res.string.info_syncing_playlists)
		val playlists = syncPlaylists().getOrThrow()

		syncLibrarySongs(complete) { localProgress, message ->
			val globalProgress = 0.10f + (localProgress * 0.65f)
			progressCallback(globalProgress, message)
		}.getOrThrow()

		val totalPlaylists = playlists.size
		if (totalPlaylists > 0) {
			val completedPlaylists = AtomicInt(0)

			coroutineScope {
				playlists.map { playlist ->
					async {
						concurrentRequestLimit.withPermit {
							// Settle every playlist before failing, so one bad playlist cannot
							// cancel the rest and leave them without cached songs.
							val result = syncPlaylistSongs(playlist.playlistId)
							val done = completedPlaylists.incrementAndGet()
							val globalProgress = 0.75f + (0.25f * (done.toFloat() / totalPlaylists))
							progressCallback(globalProgress, Res.string.info_syncing_playlists)
							result
						}
					}
				}.awaitAll()
					.firstNotNullOfOrNull { result -> result.exceptionOrNull() }
					?.let { error -> throw error }
			}
		}

		progressCallback(1.0f, Res.string.info_syncing_finished)
	}

	suspend fun syncLibrarySongs(
		complete: Boolean = true,
		onProgress: (Float, StringResource) -> Unit = { _, _ -> }
	): Result<Int> = runDbOp {
		val pageSize = 500
		var offset = 0
		val allAlbumSummaries = mutableListOf<ApiAlbum>()

		onProgress(0.0f, Res.string.info_syncing_albums)
		while (true) {
			val batch = sessionManager.withApi { api ->
				api.getAlbums(ApiAlbumListType.AlphabeticalByName, pageSize, offset)
			}
			if (batch.isEmpty()) break
			allAlbumSummaries.addAll(batch)
			if (batch.size < pageSize) break
			offset += pageSize
		}

		if (allAlbumSummaries.isEmpty()) return@runDbOp 0

		// #92 F7: an incremental pass only fetches albums whose list entry changed.
		val albumsToFetch = if (complete) {
			allAlbumSummaries
		} else {
			val storedAlbums = albumDao.getAllAlbumEntities().associateBy { it.albumId }
			allAlbumSummaries.filter { summary ->
				libraryAlbumNeedsFetch(
					summary.toEntity(artistIdOverride = summary.artistId, artistNameOverride = summary.artistName),
					storedAlbums[summary.id]
				)
			}.also { changed ->
				val fieldCounts = changed
					.flatMap { summary ->
						libraryAlbumChangedFields(
							summary.toEntity(artistIdOverride = summary.artistId, artistNameOverride = summary.artistName),
							storedAlbums[summary.id]
						)
					}
					.groupingBy { it }
					.eachCount()
				Logger.i("DbRepository", "Incremental sync: ${changed.size} of ${allAlbumSummaries.size} albums changed $fieldCounts")
			}
		}
		val fetchedAlbumSummaryIds = albumsToFetch.mapTo(mutableSetOf()) { it.id }
		val skippedAlbumIds = allAlbumSummaries.map { it.id }.filterNot { it in fetchedAlbumSummaryIds }
		val totalAlbums = allAlbumSummaries.size
		val albumsToFetchCount = albumsToFetch.size.coerceAtLeast(1)
		val completedAlbums = AtomicInt(0)
		var finalSongsSynced = 0

		val allValidAlbumIds = mutableSetOf<String>()
		val allValidSongIds = mutableSetOf<String>()

		onProgress(0.1f, Res.string.info_syncing_albums)

		val albumChannel = Channel<ApiAlbum>(capacity = 100)

		coroutineScope {
			launch(Dispatchers.IO) {
				try {
					runLibraryAlbumSyncWorkers(albumsToFetch) { summary ->
						concurrentRequestLimit.withPermit {
							try {
								val album = sessionManager.withApi { it.getAlbum(summary.id) }

								val done = completedAlbums.incrementAndGet()
								val fetchProgress = 0.1f + (0.8f * (done.toFloat() / albumsToFetchCount))
								onProgress(fetchProgress, Res.string.info_syncing_albums)

								albumChannel.send(album)
							} catch (e: Exception) {
								if (e is SerializationException) {
									Logger.e(
										"DbRepository",
										"could not deserialize album ${summary.id} (${summary.name}); skipping it",
										e
									)
								} else {
									throw e
								}
							}
						}
					}
				} finally {
					albumChannel.close()
				}
			}

			launch(Dispatchers.IO) {
				val albumBatch = mutableListOf<AlbumEntity>()
				val songBatch = mutableListOf<SongEntity>()
				val summariesMap = allAlbumSummaries.associateBy { it.id }

				for (album in albumChannel) {
					val summary = summariesMap[album.id]
					val albumEntity = album.toEntity(
						artistIdOverride = summary?.artistId,
						artistNameOverride = summary?.artistName
					)
					albumBatch.add(albumEntity)
					allValidAlbumIds.add(albumEntity.albumId)

					album.songs.forEach { song ->
						val artistOverrides = albumSyncSongArtistOverrides(
							songArtistId = song.artistId,
							songArtistName = song.artistName,
							albumArtistId = albumEntity.artistId,
							albumArtistName = albumEntity.artistName
						)
						val songEntity = song.toEntity(
							artistIdOverride = artistOverrides.artistId,
							artistNameOverride = artistOverrides.artistName,
							albumCoverArtId = albumEntity.coverArtId
						)
						songBatch.add(songEntity)
						allValidSongIds.add(songEntity.songId)
					}

					if (
						albumBatch.size >= LIBRARY_DB_WRITE_BATCH_SIZE ||
						songBatch.size >= LIBRARY_SONG_ACCUMULATION_LIMIT
					) {
						albumDao.insertAlbums(albumBatch)
						songDao.insertSongs(songBatch)

						finalSongsSynced += songBatch.size
						albumBatch.clear()
						songBatch.clear()
					}
				}

				if (albumBatch.isNotEmpty() || songBatch.isNotEmpty()) {
					if (albumBatch.isNotEmpty()) albumDao.insertAlbums(albumBatch)
					if (songBatch.isNotEmpty()) songDao.insertSongs(songBatch)
					finalSongsSynced += songBatch.size
				}
			}
		}

		val skippedAlbumSongIds = skippedAlbumIds.chunked(LIBRARY_DB_WRITE_BATCH_SIZE)
			.flatMap { chunk -> songDao.getSongIdsByAlbumIds(chunk) }
		val deletionPlan = librarySyncDeletionPlan(
			authoritativeAlbumIds = allAlbumSummaries.mapTo(mutableSetOf()) { it.id },
			fetchedAlbumIds = allValidAlbumIds + skippedAlbumIds,
			fetchedSongIds = allValidSongIds + skippedAlbumSongIds
		).withRetainedPlaylistSongs(
			playlistDao.getAllPlaylistSongIds().toSet()
		)
		albumDao.deleteObsoleteAlbums(deletionPlan.albumIdsToKeep)
		deletionPlan.songIdsToKeep?.let { songDao.deleteObsoleteSongs(it) }

		Logger.i(
			"DbRepository",
			"- Songs Synced: $totalAlbums albums (${albumsToFetch.size} fetched, complete=$complete), $finalSongsSynced songs"
		)

		onProgress(1.0f, Res.string.info_syncing_saved)
		finalSongsSynced
	}

	suspend fun syncPlaylists(): Result<List<PlaylistEntity>> = runDbOp {
		val remotePlaylists = sessionManager.withApi { it.getPlaylists() }
		val playlistEntities = remotePlaylists.map { it.toEntity() }
		val validPlaylistIds = playlistEntities.map { it.playlistId }.toSet()

		playlistEntities.chunked(LIBRARY_DB_WRITE_BATCH_SIZE).forEach { chunk ->
			playlistDao.insertPlaylists(chunk)
		}

		playlistDao.deleteObsoletePlaylists(validPlaylistIds)

		Logger.i("DbRepository", "- Playlists Synced: ${playlistEntities.size} playlists found")

		playlistEntities
	}

	suspend fun syncPlaylistSongs(playlistId: String): Result<Int> = runDbOp {
		val playlist = try {
			sessionManager.withApi { it.getPlaylist(playlistId) }
		} catch (e: Exception) {
			if (e is SerializationException) {
				Logger.e(
					"DbRepository",
					"could not deserialize playlist $playlistId; skipping it",
					e
				)
				return@runDbOp 0
			} else {
				throw e
			}
		}
		val albumCoverArtById = playlist.songs
			.mapNotNull { it.albumId }
			.distinct()
			.takeIf { it.isNotEmpty() }
			?.let { albumIds ->
				albumDao.getAlbumsByIds(albumIds).associate { it.album.albumId to it.album.coverArtId }
			}
			.orEmpty()
		val songEntities = playlist.songs.map { song ->
			song.toEntity(albumCoverArtId = song.albumId?.let(albumCoverArtById::get))
		}

		songEntities.chunked(LIBRARY_DB_WRITE_BATCH_SIZE).forEach { chunk ->
			songDao.insertSongs(chunk)
		}

		val crossRefs = songEntities.mapIndexed { index, it ->
			PlaylistSongCrossRef(playlistId = playlistId, songId = it.songId, position = index)
		}
		playlistDao.replacePlaylistSongs(playlistId, crossRefs)

		Logger.i("DbRepository", "- Playlist [$playlistId] synced: ${songEntities.size} songs")
		songEntities.size
	}

	suspend fun syncGenres(): Result<Unit> = runDbOp {
		val remoteGenres = sessionManager.withApi { it.getGenres() }
		val entities = remoteGenres.map { it.toEntity() }

		entities.chunked(LIBRARY_DB_WRITE_BATCH_SIZE).forEach { chunk ->
			genreDao.insertGenres(chunk)
		}
		genreDao.deleteObsoleteGenres(entities.map { it.genreName }.toSet())

		Logger.i("DbRepository", "- Genres Synced: ${entities.size} genres found")
	}

	suspend fun syncArtists(): Result<Unit> = runDbOp {
		val remoteArtistsWrapper = sessionManager.withApi { it.getArtists() }
		val flatArtists = remoteArtistsWrapper.flatMap { indexGroup ->
			indexGroup.artists
		}
		val entities = flatArtists.map { it.toEntity() }

		entities.chunked(LIBRARY_DB_WRITE_BATCH_SIZE).forEach { chunk ->
			artistDao.insertArtists(chunk)
		}
		artistDao.deleteObsoleteArtists(entities.map { it.artistId }.toSet())

		Logger.i("DbRepository", "- Artists Synced: ${entities.size} artists found")
	}

	suspend fun syncRadios(): Result<Unit> = runDbOp {
		val remoteRadios = sessionManager.withApi { it.getInternetRadioStations() }
		val entities = remoteRadios.map { it.toEntity() }

		entities.chunked(LIBRARY_DB_WRITE_BATCH_SIZE).forEach { chunk ->
			radioDao.insertRadios(chunk)
		}
		radioDao.deleteObsoleteRadios(entities.map { it.radioId }.toSet())

		Logger.i("DbRepository", "- Radios Synced: ${entities.size} stations found")
	}

	suspend fun fetchArtistMetadata(artistId: String): Result<DomainArtist> = runDbOp {
		val artistInfo = sessionManager.withApi { it.getArtistInfo(artistId) }
		val simIds = artistInfo.similarArtists.map { it.id }

		val currentEntity = artistDao.getArtistById(artistId)
			?: throw Exception("Artist not found in local DB")

		val updatedEntity = currentEntity.copy(
			biography = artistInfo.biography,
			similarArtistIds = simIds,
			lastFmUrl = artistInfo.lastFmUrl
		)

		artistDao.insertArtist(updatedEntity)

		updatedEntity.toDomainModel()
	}
}
