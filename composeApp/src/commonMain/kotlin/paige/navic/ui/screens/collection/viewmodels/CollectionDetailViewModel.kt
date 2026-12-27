package paige.navic.ui.screens.collection.viewmodels

import androidx.compose.foundation.lazy.LazyListState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import paige.navic.data.database.entities.DownloadStatus
import paige.navic.data.database.mappers.toDomainModel
import paige.navic.domain.manager.ConnectivityManager
import paige.navic.domain.manager.DownloadManager
import paige.navic.domain.manager.PreferenceManager
import paige.navic.domain.manager.SessionManager
import paige.navic.domain.models.AurralOwnershipStatus
import paige.navic.domain.models.AurralArtistOwnershipAlbumRow
import paige.navic.domain.models.DomainArtist
import paige.navic.domain.models.DomainAlbum
import paige.navic.domain.models.DomainAlbumInfo
import paige.navic.domain.models.IntegrationService
import paige.navic.domain.models.DomainSong
import paige.navic.domain.models.DomainSongCollection
import paige.navic.domain.models.PlaylistEntry
import paige.navic.domain.models.PlaylistRemoval
import paige.navic.domain.models.resolvePlaylistRemoval
import paige.navic.domain.models.aurralArtistOwnershipAlbumRows
import paige.navic.domain.repositories.AlbumRepository
import paige.navic.domain.repositories.AurralAlbumSearchItem
import paige.navic.domain.repositories.AurralAlbumTrackItem
import paige.navic.domain.repositories.AurralRepository
import paige.navic.domain.repositories.CollectionRepository
import paige.navic.domain.repositories.PlaylistRepository
import paige.navic.domain.repositories.SongRepository
import paige.navic.util.core.Logger
import paige.navic.ui.core.UiState
import paige.navic.ui.screens.collection.AurralAlbumPageState
import paige.navic.ui.screens.collection.AurralAlbumPageSource
import paige.navic.ui.screens.collection.aurralAlbumRecoveryCandidate
import paige.navic.ui.screens.collection.aurralAlbumRecoveryCandidateChoices
import paige.navic.ui.screens.collection.aurralAlbumRecoveryQueries
import paige.navic.ui.screens.collection.shouldLookupAurralAlbum
import paige.navic.ui.screens.collection.aurralAlbumRecoveryRows as buildAurralAlbumRecoveryRows
import paige.navic.ui.screens.collection.aurralAlbumPageState as buildAurralAlbumPageState
import paige.navic.ui.screens.collection.AurralAlbumRecoveryTrack
import paige.navic.ui.screens.collection.AurralAlbumRecoveryTrackRow

class CollectionDetailViewModel(
	private val collectionId: String,
	private val repository: CollectionRepository,
	private val songRepository: SongRepository,
	private val albumRepository: AlbumRepository,
	private val aurralRepository: AurralRepository,
	playlistRepository: PlaylistRepository,
	private val downloadManager: DownloadManager,
	private val sessionManager: SessionManager,
	private val preferenceManager: PreferenceManager,
	connectivityManager: ConnectivityManager
) : ViewModel() {
	private val _collectionState = MutableStateFlow<UiState<DomainSongCollection>>(UiState.Loading())
	val collectionState: StateFlow<UiState<DomainSongCollection>> = _collectionState.asStateFlow()
	@OptIn(ExperimentalCoroutinesApi::class)
	val playlistSongIds = collectionState
		.map { state -> state.data?.songs.orEmpty().map { it.id }.distinct() }
		.distinctUntilChanged()
		.flatMapLatest { playlistRepository.getPlaylistSongIdsFlow(it) }
		.stateIn(
			scope = viewModelScope,
			started = SharingStarted.Lazily,
			initialValue = emptySet()
		)

	private val _starred = MutableStateFlow(false)
	val starred = _starred.asStateFlow()

	val isOnline = connectivityManager.isOnline

	val allDownloads = downloadManager.allDownloads
		.stateIn(
			scope = viewModelScope,
			started = SharingStarted.Lazily,
			initialValue = emptyList()
		)

	@OptIn(ExperimentalCoroutinesApi::class)
	val otherAlbums = collectionState
		.map { state -> state.data as? DomainAlbum }
		.distinctUntilChanged { old, new ->
			old?.artistId == new?.artistId && old?.id == new?.id
		}
		.flatMapLatest { album ->
			if (album?.artistId == null) {
				flowOf(emptyList())
			} else {
				repository.getOtherAlbums(album.artistId, album.id)
			}
		}
		.stateIn(
			scope = viewModelScope,
			started = SharingStarted.Lazily,
			initialValue = emptyList()
		)

	private val _selectedSong = MutableStateFlow<DomainSong?>(null)
	val selectedSong: StateFlow<DomainSong?> = _selectedSong.asStateFlow()
	private val removalMutex = Mutex()
	private val _selectedPlaylistEntry = MutableStateFlow<PlaylistEntry?>(null)
	val selectedPlaylistEntry: StateFlow<PlaylistEntry?> = _selectedPlaylistEntry.asStateFlow()

	private val _albumInfoState = MutableStateFlow<UiState<DomainAlbumInfo>>(UiState.Loading())
	val albumInfoState = _albumInfoState.asStateFlow()

	private val _selectedSongIsStarred = MutableStateFlow(false)
	val selectedSongIsStarred = _selectedSongIsStarred.asStateFlow()

	private val _selectedSongRating = MutableStateFlow(0)
	val selectedSongRating = _selectedSongRating.asStateFlow()

	private val _selectedAlbum = MutableStateFlow<DomainAlbum?>(null)
	val selectedAlbum: StateFlow<DomainAlbum?> = _selectedAlbum.asStateFlow()

	private val _selectedAlbumIsStarred = MutableStateFlow(false)
	val selectedAlbumIsStarred = _selectedAlbumIsStarred.asStateFlow()

	private val _selectedAlbumRating = MutableStateFlow(0)
	val selectedAlbumRating = _selectedAlbumRating.asStateFlow()

	val aurralAlbumRequests = aurralRepository.albumRequests
	private val _aurralAlbumRequestFailures = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
	val aurralAlbumRequestFailures = _aurralAlbumRequestFailures.asSharedFlow()

	private val _aurralAlbumRecoveryMatch = MutableStateFlow<AurralAlbumSearchItem?>(null)
	val aurralAlbumRecoveryMatch = _aurralAlbumRecoveryMatch.asStateFlow()
	private val _aurralAlbumRecoveryRows = MutableStateFlow<List<AurralAlbumRecoveryTrackRow>>(emptyList())
	val aurralAlbumRecoveryRows = _aurralAlbumRecoveryRows.asStateFlow()
	private val _aurralAlbumRecoveryLoading = MutableStateFlow(false)
	val aurralAlbumRecoveryLoading = _aurralAlbumRecoveryLoading.asStateFlow()
	private val _aurralAlbumRecoveryCandidates = MutableStateFlow<List<AurralAlbumSearchItem>>(emptyList())
	val aurralAlbumRecoveryCandidates = _aurralAlbumRecoveryCandidates.asStateFlow()
	private val _aurralMoreByArtistRows = MutableStateFlow<List<AurralArtistOwnershipAlbumRow>>(emptyList())
	val aurralMoreByArtistRows = _aurralMoreByArtistRows.asStateFlow()
	private val _aurralAlbumPageState = MutableStateFlow<AurralAlbumPageState>(
		buildAurralAlbumPageState(
			aurralEnabled = preferenceManager.aurralEnabled,
			loading = false,
			match = null,
			rows = emptyList(),
			candidates = emptyList(),
			lookupFailed = false
		)
	)
	val aurralAlbumPageState: StateFlow<AurralAlbumPageState> = _aurralAlbumPageState.asStateFlow()
	private var aurralAlbumRecoveryKey: String? = null
	private val aurralAlbumRecoveryAttempt = MutableStateFlow<Any?>(null)

	private val _rating = MutableStateFlow(0)
	val rating = _rating.asStateFlow()

	val listState = LazyListState()

	private val integrationEnabledListenerRemovers = mutableListOf<() -> Unit>()

	init {
		loadLocalCollection()
		integrationEnabledListenerRemovers += preferenceManager.addIntegrationEnabledChangeListener(IntegrationService.Aurral) { enabled ->
			if (!enabled) {
				_aurralAlbumRecoveryMatch.value = null
				_aurralAlbumRecoveryRows.value = emptyList()
				_aurralAlbumRecoveryLoading.value = false
				_aurralAlbumRecoveryCandidates.value = emptyList()
				_aurralMoreByArtistRows.value = emptyList()
				updateAurralAlbumPageState()
				aurralAlbumRecoveryKey = null
				aurralAlbumRecoveryAttempt.value = null
			}
		}
		viewModelScope.launch {
			sessionManager.isLoggedIn.collect { if (it) refreshCollection(false) }
		}
		viewModelScope.launch(Dispatchers.IO) {
			aurralRepository.artistStateRevision.collect { refreshAurralAcquisitionRequests() }
		}
	}

	private fun loadLocalCollection() {
		viewModelScope.launch(Dispatchers.IO) {
			runCatching { repository.getLocalData(collectionId) }
				.onSuccess { collection ->
					_collectionState.value = UiState.Loading(collection)
				}
		}
	}

	override fun onCleared() {
		integrationEnabledListenerRemovers.forEach { removeListener -> removeListener() }
		integrationEnabledListenerRemovers.clear()
		super.onCleared()
	}

	private var refreshCollectionJob: Job? = null
	private var aurralAlbumRouteHint: AurralAlbumSearchItem? = null

	fun applyAurralAlbumRouteHint(hint: AurralAlbumSearchItem?) {
		if (hint == null) return
		val normalizedHintId = hint.id.trim()
		val currentHint = aurralAlbumRouteHint
		if (currentHint?.id?.trim() == normalizedHintId &&
			currentHint.libraryAlbumId?.trim() == hint.libraryAlbumId?.trim()
		) {
			return
		}
		aurralAlbumRouteHint = hint
		aurralAlbumRecoveryKey = null
		aurralAlbumRecoveryAttempt.value = null
		val album = _collectionState.value.data as? DomainAlbum ?: return
		viewModelScope.launch(Dispatchers.IO) {
			refreshAurralAlbumRecovery(album)
		}
	}

	fun refreshCollection(fullRefresh: Boolean) {
		refreshAurralAcquisitionRequests()
		refreshCollectionJob?.cancel()
		refreshCollectionJob = viewModelScope.launch(Dispatchers.IO) {
			var retryRecovery = fullRefresh
			repository.getCollectionFlow(fullRefresh, collectionId).collect {
				_collectionState.value = it
				if (it.data is DomainAlbum) {
					val album = it.data as DomainAlbum
					_starred.value = albumRepository.isAlbumStarred(album)
					_rating.value = albumRepository.getAlbumRating(album)
					try {
						val albumInfo = repository.getAlbumInfo(collectionId)
						_albumInfoState.value = UiState.Success(albumInfo.toDomainModel())
					} catch (e: Exception) {
						_albumInfoState.value = UiState.Error(e)
					}
					refreshAurralAlbumRecovery(album, userRefresh = retryRecovery)
					retryRecovery = false
				} else {
					_aurralAlbumRecoveryMatch.value = null
					_aurralAlbumRecoveryRows.value = emptyList()
					_aurralAlbumRecoveryLoading.value = false
					_aurralAlbumRecoveryCandidates.value = emptyList()
					_aurralMoreByArtistRows.value = emptyList()
					updateAurralAlbumPageState()
					aurralAlbumRecoveryKey = null
					aurralAlbumRecoveryAttempt.value = null
				}
			}
		}
	}

	private suspend fun refreshAurralAlbumRecovery(album: DomainAlbum, userRefresh: Boolean = false) {
		val routeHint = aurralAlbumRouteHint?.takeIf { hint ->
			val hintedLibraryAlbumId = hint.libraryAlbumId?.trim()
			hintedLibraryAlbumId == null || hintedLibraryAlbumId == album.id
		}
		val recoveryKey = buildString {
			append(album.id)
			append('|')
			append(album.name)
			append('|')
			append(album.artistName)
			append('|')
			append(album.songs.joinToString("|") { song ->
				"${song.id}:${song.title}:${song.musicBrainzId}:${song.discNumber}:${song.trackNumber}:${song.duration}"
			})
			append("|routeHint:")
			append(routeHint?.id?.trim().orEmpty())
		}
		if (!shouldLookupAurralAlbum(aurralAlbumRecoveryKey, recoveryKey, userRefresh)) return
		currentCoroutineContext().ensureActive()
		val attempt = Any()
		aurralAlbumRecoveryAttempt.value = attempt
		aurralAlbumRecoveryKey = recoveryKey
		fun isCurrent() = aurralAlbumRecoveryAttempt.value === attempt && preferenceManager.aurralEnabled
		_aurralAlbumRecoveryMatch.value = null
		_aurralAlbumRecoveryRows.value = emptyList()
		_aurralAlbumRecoveryLoading.value = false
		_aurralAlbumRecoveryCandidates.value = emptyList()
		_aurralMoreByArtistRows.value = emptyList()
		updateAurralAlbumPageState()
		if (!preferenceManager.aurralEnabled) return
		_aurralAlbumRecoveryLoading.value = true
		updateAurralAlbumPageState()
		if (routeHint != null) {
			_aurralAlbumRecoveryMatch.value = routeHint
			_aurralAlbumRecoveryCandidates.value = emptyList()
			loadAurralAlbumRecoveryTracks(album, routeHint, ::isCurrent)
			if (!isCurrent()) return
			loadAurralMoreByArtistRows(album, routeHint, ::isCurrent)
			if (!isCurrent()) return
			_aurralAlbumRecoveryLoading.value = false
			updateAurralAlbumPageState()
			return
		}
		val candidates = mutableListOf<AurralAlbumSearchItem>()
		val candidateIds = mutableSetOf<String>()
		var match: AurralAlbumSearchItem? = null
		var lookupFailed = false
		for (query in aurralAlbumRecoveryQueries(album)) {
			aurralRepository.searchAlbums(query, limit = 8)
				.onFailure { error ->
					lookupFailed = true
					Logger.w(
						"CollectionDetailViewModel",
						"Failed to resolve Aurral recovery album for ${album.name} with query $query",
						error
					)
				}
				.getOrNull()
				?.albums
				.orEmpty()
				.forEach { candidate ->
					val key = candidate.id.trim().lowercase()
					if (key.isNotEmpty() && candidateIds.add(key)) candidates += candidate
				}
			currentCoroutineContext().ensureActive()
			if (!isCurrent()) return
			match = aurralAlbumRecoveryCandidate(
				album = album,
				candidates = candidates
			)
			if (match != null) break
		}
		if (!isCurrent()) return
		_aurralAlbumRecoveryMatch.value = match
		if (match != null) {
			_aurralAlbumRecoveryCandidates.value = emptyList()
			loadAurralAlbumRecoveryTracks(album, match, ::isCurrent)
			if (!isCurrent()) return
			loadAurralMoreByArtistRows(album, match, ::isCurrent)
		} else {
			_aurralAlbumRecoveryCandidates.value = aurralAlbumRecoveryCandidateChoices(
				album = album,
				candidates = candidates
			)
				.take(5)
				.map { it.album }
		}
		if (!isCurrent()) return
		_aurralAlbumRecoveryLoading.value = false
		updateAurralAlbumPageState(lookupFailed = lookupFailed)
	}

	private suspend fun loadAurralAlbumRecoveryTracks(
		album: DomainAlbum,
		match: AurralAlbumSearchItem,
		isCurrent: () -> Boolean = { true }
	) {
		aurralRepository.getAlbumTracks(match)
			.also { currentCoroutineContext().ensureActive() }
			.onSuccess { tracks ->
				if (!isCurrent()) return
				_aurralAlbumRecoveryRows.value = buildAurralAlbumRecoveryRows(
					album = album,
					tracks = tracks.map(AurralAlbumTrackItem::toRecoveryTrack)
				)
				updateAurralAlbumPageState()
			}
			.onFailure { error ->
				if (!isCurrent()) return
				_aurralAlbumRecoveryRows.value = emptyList()
				updateAurralAlbumPageState()
				Logger.w(
					"CollectionDetailViewModel",
					"Failed to load Aurral recovery tracks for ${album.name}",
					error
				)
			}
	}

	private suspend fun loadAurralMoreByArtistRows(
		album: DomainAlbum,
		match: AurralAlbumSearchItem,
		isCurrent: () -> Boolean = { true }
	) {
		val artist = DomainArtist(
			id = match.artistMbid.takeIf { it.isNotBlank() } ?: album.artistId ?: album.artistName,
			name = match.artistName.takeIf { it.isNotBlank() } ?: album.artistName,
			musicBrainzId = match.artistMbid.takeIf { it.isNotBlank() }
		)
		aurralRepository.getArtistCoreEnrichment(artist)
			.also { currentCoroutineContext().ensureActive() }
			.onSuccess { enrichment ->
				if (!isCurrent()) return
				if (enrichment == null) {
					_aurralMoreByArtistRows.value = emptyList()
					return@onSuccess
				}
				val localAlbums = album.artistId?.let { artistId ->
					repository.getOtherAlbums(artistId, album.id).first()
				}.orEmpty()
				val rows = withContext(Dispatchers.Default) {
					val ownershipRows = aurralArtistOwnershipAlbumRows(
						enrichment = enrichment,
						localAlbums = localAlbums
					)
					(ownershipRows.ownedOrPartial + ownershipRows.missing)
						.filterNot { row ->
							row.releaseGroup?.id == match.id || row.localAlbum?.id == album.id
						}
				}
				if (isCurrent()) _aurralMoreByArtistRows.value = rows
			}
			.onFailure { error ->
				if (!isCurrent()) return
				_aurralMoreByArtistRows.value = emptyList()
				Logger.w(
					"CollectionDetailViewModel",
					"Failed to load Aurral more-by rows for ${match.artistName}",
					error
				)
			}
	}

	private fun refreshAurralAcquisitionRequests() {
		viewModelScope.launch(Dispatchers.IO) {
			aurralRepository.refreshAlbumRequests()
				.onFailure { error -> Logger.w("CollectionDetailViewModel", "Aurral acquisition queue refresh failed", error) }
		}
	}

	fun selectSong(song: DomainSong, playlistEntry: PlaylistEntry? = null) {
		_selectedPlaylistEntry.value = playlistEntry
		viewModelScope.launch(Dispatchers.IO) {
			_selectedSong.value = song
			_selectedSongIsStarred.value = songRepository.isSongStarred(song)
			_selectedSongRating.value = songRepository.getSongRating(song)
		}
	}

	fun selectAlbum(album: DomainAlbum) {
		viewModelScope.launch(Dispatchers.IO) {
			_selectedAlbum.value = album
			_selectedAlbumIsStarred.value = albumRepository.isAlbumStarred(album)
			_selectedAlbumRating.value = albumRepository.getAlbumRating(album)
		}
	}

	fun clearSelection() {
		_selectedSong.value = null
		_selectedAlbum.value = null
	}

	fun clearError() {
		_collectionState.value.data?.let {
			_collectionState.value = UiState.Success(it)
		}
	}

	fun requestAurralRecoveryAlbum() {
		val album = _aurralAlbumRecoveryMatch.value ?: return
		_aurralAlbumRecoveryMatch.value = album.copy(status = "requested")
		_aurralAlbumRecoveryRows.value = _aurralAlbumRecoveryRows.value.withAurralRecoveryRequestStatus(
			status = "requested",
				ownershipStatus = AurralOwnershipStatus.Requested
			)
		updateAurralAlbumPageState()
		viewModelScope.launch(Dispatchers.IO) {
			aurralRepository.requestAlbum(album)
				.onSuccess {
					refreshAurralAcquisitionRequests()
				}
				.onFailure { error ->
					_aurralAlbumRecoveryMatch.value = _aurralAlbumRecoveryMatch.value?.copy(status = "failed")
					_aurralAlbumRecoveryRows.value = _aurralAlbumRecoveryRows.value.withAurralRecoveryRequestStatus(
						status = "failed",
						ownershipStatus = AurralOwnershipStatus.Failed
					)
					updateAurralAlbumPageState()
					_aurralAlbumRequestFailures.emit(Unit)
					Logger.w("CollectionDetailViewModel", "Aurral album request failed", error)
				}
		}
	}

	fun selectAurralRecoveryCandidate(candidate: AurralAlbumSearchItem) {
		val album = _collectionState.value.data as? DomainAlbum ?: return
		viewModelScope.launch(Dispatchers.IO) {
			_aurralAlbumRecoveryMatch.value = candidate
			_aurralAlbumRecoveryCandidates.value = emptyList()
			_aurralAlbumRecoveryRows.value = emptyList()
			_aurralMoreByArtistRows.value = emptyList()
			_aurralAlbumRecoveryLoading.value = true
			updateAurralAlbumPageState()
			loadAurralAlbumRecoveryTracks(album, candidate)
			loadAurralMoreByArtistRows(album, candidate)
			_aurralAlbumRecoveryLoading.value = false
			updateAurralAlbumPageState()
		}
	}

	fun removeFromPlaylist() {
		val entry = _selectedPlaylistEntry.value ?: return
		viewModelScope.launch(Dispatchers.IO) {
			try {
				// One at a time: a removal shifts the positions the next one has to look up.
				val removal = removalMutex.withLock {
					sessionManager.withApi { api ->
						val target = resolvePlaylistRemoval(
							entry = entry,
							serverSongIds = api.getPlaylist(collectionId).songs.map { it.id }
						)
						if (target is PlaylistRemoval.At) {
							api.updatePlaylist(id = collectionId, songIndicesToRemove = listOf(target.index))
						}
						target
					}
				}
				if (removal == PlaylistRemoval.Ambiguous) {
					showRemovalError(
						Exception("This playlist changed on the server. Refresh it and remove the song again.")
					)
				} else {
					refreshCollection(true)
				}
			} catch (e: Exception) {
				if (e is CancellationException) throw e
				Logger.e("CollectionDetailViewModel", "Failed to remove song from playlist", e)
				showRemovalError(e)
			}
		}
		clearSelection()
	}

	private fun showRemovalError(error: Exception) {
		_collectionState.value = UiState.Error(error, _collectionState.value.data)
	}

	fun starSelectedSong() {
		viewModelScope.launch(Dispatchers.IO) {
			val selection = _selectedSong.value ?: return@launch
			runCatching {
				songRepository.starSong(selection)
				_selectedSongIsStarred.value = true
				refreshCollection(false)
			}
		}
	}

	fun unstarSelectedSong() {
		viewModelScope.launch(Dispatchers.IO) {
			val selection = _selectedSong.value ?: return@launch
			runCatching {
				songRepository.unstarSong(selection)
				_selectedSongIsStarred.value = false
				refreshCollection(false)
			}
		}
	}

	fun rateSelectedSong(rating: Int) {
		viewModelScope.launch(Dispatchers.IO) {
			val selection = _selectedSong.value ?: return@launch
			runCatching {
				songRepository.rateSong(selection, rating)
				_selectedSongRating.value = rating
			}
		}
	}

	fun rateAlbum(rating: Int) {
		viewModelScope.launch(Dispatchers.IO) {
			(_collectionState.value.data as? DomainAlbum)?.let { album ->
				albumRepository.rateAlbum(album, rating)
				_rating.value = rating
			}
		}
	}

	fun starAlbum(starred: Boolean) {
		viewModelScope.launch(Dispatchers.IO) {
			runCatching {
				val collection = _collectionState.value.data ?: return@launch
				if (collection !is DomainAlbum) return@launch
				if (starred) {
					albumRepository.starAlbum(collection)
				} else {
					albumRepository.unstarAlbum(collection)
				}
				refreshCollection(false)
			}
		}
	}

	fun rateSelectedAlbum(rating: Int) {
		viewModelScope.launch(Dispatchers.IO) {
			_selectedAlbum.value?.let { album ->
				albumRepository.rateAlbum(album, rating)
				_selectedAlbumRating.value = rating
			}
		}
	}

	fun starSelectedAlbum(starred: Boolean) {
		viewModelScope.launch(Dispatchers.IO) {
			runCatching {
				val collection = _selectedAlbum.value ?: return@launch
				if (starred) {
					albumRepository.starAlbum(collection)
				} else {
					albumRepository.unstarAlbum(collection)
				}
				_selectedAlbumIsStarred.value = starred
			}
		}
	}

	fun downloadSong(song: DomainSong) {
		downloadManager.downloadSong(song)
	}

	fun cancelDownload(songId: String) {
		downloadManager.cancelDownload(songId)
	}

	fun deleteDownload(songId: String) {
		downloadManager.deleteDownload(songId)
	}

	fun downloadAll() {
		val collection = _collectionState.value.data ?: return
		viewModelScope.launch(Dispatchers.IO) {
			downloadManager.downloadCollection(collection)
		}
	}

	fun cancelDownloadAll() {
		_collectionState.value.data?.let { downloadManager.cancelCollectionDownload(it) }
	}

	fun collectionDownloadStatus(): Flow<DownloadStatus> {
		val songs = _collectionState.value.data?.songs.orEmpty()
		return downloadManager.getCollectionDownloadStatus(songs.map { it.id })
	}

	private fun updateAurralAlbumPageState(
		lookupFailed: Boolean = _aurralAlbumPageState.value.source == AurralAlbumPageSource.AurralUnavailable
	) {
		_aurralAlbumPageState.value = buildAurralAlbumPageState(
			aurralEnabled = preferenceManager.aurralEnabled,
			loading = _aurralAlbumRecoveryLoading.value,
			match = _aurralAlbumRecoveryMatch.value,
			rows = _aurralAlbumRecoveryRows.value,
			candidates = _aurralAlbumRecoveryCandidates.value,
			lookupFailed = lookupFailed
		)
	}
}

private fun AurralAlbumTrackItem.toRecoveryTrack() = AurralAlbumRecoveryTrack(
	id = id,
	title = title,
	artistName = artistName,
	recordingMbid = recordingMbid,
	discNumber = discNumber,
	trackNumber = trackNumber,
	durationMs = durationMs,
	previewUrl = previewUrl,
	status = status,
	requested = requested
)

private fun List<AurralAlbumRecoveryTrackRow>.withAurralRecoveryRequestStatus(
	status: String,
	ownershipStatus: AurralOwnershipStatus
): List<AurralAlbumRecoveryTrackRow> =
	map { row ->
		when (row.ownershipStatus) {
			AurralOwnershipStatus.Missing,
			AurralOwnershipStatus.Failed,
			AurralOwnershipStatus.Requested,
			AurralOwnershipStatus.Processing -> row.copy(
				track = row.track.copy(
					status = status,
					requested = ownershipStatus == AurralOwnershipStatus.Requested
				),
				ownershipStatus = ownershipStatus
			)
			AurralOwnershipStatus.Owned,
			AurralOwnershipStatus.Partial -> row
		}
	}
