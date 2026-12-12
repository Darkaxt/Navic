package paige.navic.domain.repositories

import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import paige.navic.data.database.dao.AlbumDao
import paige.navic.domain.manager.AccountDownloadRegistry
import paige.navic.data.database.dao.SongDao
import paige.navic.data.database.entities.SyncActionType
import paige.navic.data.database.mappers.toDomainModel
import paige.navic.data.database.mappers.toEntity
import paige.navic.domain.manager.ConnectivityManager
import paige.navic.domain.manager.DownloadManager
import paige.navic.domain.manager.PreferenceManager
import paige.navic.domain.manager.SyncManager
import paige.navic.domain.models.DomainArtist
import paige.navic.domain.models.DomainSong
import paige.navic.domain.models.DomainSongListType
import paige.navic.domain.models.shouldAutoDownloadStarredSong
import paige.navic.ui.core.UiState
import paige.navic.util.core.sortedByListType
import kotlin.time.Clock
import kotlin.time.Instant

class SongRepository(
	private val songDao: SongDao,
	private val albumDao: AlbumDao,
	private val downloadDao: AccountDownloadRegistry,
	private val dbRepository: DbRepository,
	private val syncManager: SyncManager,
	private val preferenceManager: PreferenceManager,
	private val connectivityManager: ConnectivityManager,
	private val downloadManager: DownloadManager
) {
	suspend fun getAllSongs(): List<DomainSong> {
		return songDao.getAllSongs().map { it.toDomainModel() }
	}

	suspend fun getSongsByArtistCredit(artist: DomainArtist): List<DomainSong> {
		val artistId = artist.id.trim().takeIf { it.isNotEmpty() }
		val artistName = artist.name.trim().takeIf { it.isNotEmpty() }
		return songDao.getSongsByArtistCreditCandidates(
			artistId = artistId,
			artistName = artistName,
			contributorArtistIdPattern = artistCreditContributorLikePattern(artistId),
			contributorMusicBrainzIdPattern = artistCreditContributorLikePattern(artist.musicBrainzId),
			contributorArtistNamePattern = artistCreditContributorLikePattern(artistName)
		).map { it.toDomainModel() }
	}

	private suspend fun getLocalData(
		listType: DomainSongListType,
		reversed: Boolean,
		artistId: String? = null
	): ImmutableList<DomainSong> {
		val owner = downloadDao.ownerId.value
		if (listType == DomainSongListType.QuickPicks && !preferenceManager.quickPicksEnabled) {
			return persistentListOf()
		}

		val songs = songDao
			.getAllSongs()
			.map { it.toDomainModel() }
		val filtered = if (artistId != null) {
			songs.filter { it.artistId == artistId }
		} else {
			songs
		}.toImmutableList().sortedByListType(
			listType,
			downloads = downloadDao.getAllDownloadsList().filter(downloadDao::owns),
			albumCreatedAt = albumCreatedAt(listType),
			quickPicksEnabled = preferenceManager.quickPicksEnabled,
			quickPicksLimit = preferenceManager.quickPicksLimit,
			quickPicksMinDurationSeconds = preferenceManager.quickPicksMinDurationSeconds
		)

		if (listType == DomainSongListType.Downloaded &&
			(owner == null || downloadDao.ownerId.value != owner)
		) return persistentListOf()
		return if (reversed) {
			filtered.reversed().toImmutableList()
		} else {
			filtered
		}
	}

	private suspend fun refreshLocalData(
		listType: DomainSongListType,
		reversed: Boolean,
		artistId: String? = null
	): ImmutableList<DomainSong> {
		if (listType == DomainSongListType.QuickPicks && !preferenceManager.quickPicksEnabled) {
			return persistentListOf()
		}

		dbRepository.syncLibrarySongs().getOrThrow()
		return getLocalData(listType, reversed, artistId)
	}

	fun getSongsFlow(
		fullRefresh: Boolean,
		listType: DomainSongListType,
		reversed: Boolean,
		artistId: String? = null
	): Flow<UiState<ImmutableList<DomainSong>>> = flow {
		val localData = getLocalData(listType, reversed, artistId)
		if (fullRefresh) {
			emit(UiState.Loading(data = localData))
			try {
				emit(UiState.Success(data = refreshLocalData(listType, reversed, artistId)))
			} catch (error: Exception) {
				emit(UiState.Error(error = error, data = localData))
			}
		} else {
			emit(UiState.Success(data = localData))
		}
	}.flowOn(Dispatchers.IO)

	/**
	 * Reactive song view combining songs, downloads, and lightweight album sort metadata,
	 * sorted via the same [sortedByListType] as [getLocalData]. Mapped per emission and
	 * shareable across collectors. QuickPicks prefs are re-read on each emission (fresh
	 * after any data change; note: a quickPicks-only setting change without a data change
	 * is stale until the next Room emission or pull-to-refresh).
	 */
	fun songsFlow(
		listType: DomainSongListType,
		reversed: Boolean,
		artistId: String? = null
	): Flow<ImmutableList<DomainSong>> =
		combine(
			songDao.getAllSongsFlow().map { it.map { song -> song.toDomainModel() } },
			// Only the Downloaded list reads downloads; other lists shouldn't re-sort on every progress write.
			if (listType == DomainSongListType.Downloaded) downloadDao.getAllDownloads() else flowOf(emptyList()),
			albumCreatedAtFlow(listType)
		) { songs, downloads, albumCreatedAt ->
			if (listType == DomainSongListType.QuickPicks && !preferenceManager.quickPicksEnabled) {
				emptyList()
			} else {
				val filtered = if (artistId != null) songs.filter { it.artistId == artistId } else songs
				filtered.toImmutableList().sortedByListType(
					listType,
					downloads = downloads.filter(downloadDao::owns),
					albumCreatedAt = albumCreatedAt,
					quickPicksEnabled = preferenceManager.quickPicksEnabled,
					quickPicksLimit = preferenceManager.quickPicksLimit,
					quickPicksMinDurationSeconds = preferenceManager.quickPicksMinDurationSeconds
				)
			}
		}.map { songs -> (if (reversed) songs.reversed() else songs).toImmutableList() }
			.flowOn(Dispatchers.Default)

	private suspend fun albumCreatedAt(listType: DomainSongListType): Map<String, Instant> =
		if (listType.requiresAlbumCreatedAt()) {
			albumDao.getSongSortMetadata().associate { it.albumId to it.createdAt }
		} else {
			emptyMap()
		}

	private fun albumCreatedAtFlow(listType: DomainSongListType): Flow<Map<String, Instant>> =
		if (listType.requiresAlbumCreatedAt()) {
			albumDao.observeSongSortMetadata().map { metadata ->
				metadata.associate { it.albumId to it.createdAt }
			}
		} else {
			flowOf(emptyMap())
		}

	private fun DomainSongListType.requiresAlbumCreatedAt(): Boolean =
		this == DomainSongListType.QuickPicks || this == DomainSongListType.Newest

	/** Background network sync; writes to Room, which [songsFlow] observes. */
	suspend fun syncSongs() {
		dbRepository.syncLibrarySongs().getOrThrow()
	}

	suspend fun isSongStarred(song: DomainSong) = songDao.isSongStarred(song.id)
	suspend fun getSongRating(song: DomainSong) = songDao.getSongRating(song.id) ?: 0
	suspend fun starSong(song: DomainSong) {
		val starredEntity = song.toEntity().copy(
			starredAt = Clock.System.now()
		)
		songDao.insertSong(starredEntity)
		syncManager.enqueueAction(SyncActionType.STAR, song.id)
		if (shouldAutoDownloadStarredSong(
				autoDownloadStarredSongs = preferenceManager.autoDownloadStarredSongs,
				isStarring = true,
				isOnline = connectivityManager.isOnline.value,
				isDownloaded = downloadManager.isDownloaded(song.id)
			)
		) {
			downloadManager.downloadSong(song)
		}
	}

	suspend fun unstarSong(song: DomainSong) {
		val unstarredEntity = song.toEntity().copy(
			starredAt = null
		)
		songDao.insertSong(unstarredEntity)
		syncManager.enqueueAction(SyncActionType.UNSTAR, song.id)
	}

	suspend fun rateSong(song: DomainSong, rating: Int) {
		val ratedEntity = song.toEntity().copy(
			userRating = rating
		)
		songDao.insertSong(ratedEntity)
		when (rating) {
			0 -> syncManager.enqueueAction(SyncActionType.STAR_0, song.id)
			1 -> syncManager.enqueueAction(SyncActionType.STAR_1, song.id)
			2 -> syncManager.enqueueAction(SyncActionType.STAR_2, song.id)
			3 -> syncManager.enqueueAction(SyncActionType.STAR_3, song.id)
			4 -> syncManager.enqueueAction(SyncActionType.STAR_4, song.id)
			5 -> syncManager.enqueueAction(SyncActionType.STAR_5, song.id)
		}
	}
}

internal fun artistCreditContributorLikePattern(value: String?): String? =
	value
		?.trim()
		?.takeIf { it.isNotEmpty() }
		?.replace("\\", "\\\\")
		?.replace("%", "\\%")
		?.replace("_", "\\_")
		?.let { "%$it%" }
