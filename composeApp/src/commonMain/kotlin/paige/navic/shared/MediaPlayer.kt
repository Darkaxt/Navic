package paige.navic.shared

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import paige.navic.domain.manager.PreferenceManager
import paige.navic.domain.manager.PlaybackAccountBoundary
import paige.navic.domain.models.DomainRadio
import paige.navic.domain.models.DomainSong
import paige.navic.domain.models.DomainSongCollection
import paige.navic.domain.models.PlaybackOrigin
import paige.navic.domain.models.QueueSelectionOrigin
import paige.navic.domain.models.collectionPlaybackOrder
import paige.navic.domain.repositories.PlayerStateRepository
import paige.navic.domain.manager.ConnectivityManager
import paige.navic.domain.manager.DownloadManager
import paige.navic.ui.core.PlayerUiState
import paige.navic.ui.core.durablePlayerStateKey
import paige.navic.ui.core.forPlaybackOwner
import paige.navic.ui.core.restoredPlayerStateForPreferences
import paige.navic.util.core.Logger
import kotlin.time.Duration.Companion.seconds

abstract class MediaPlayerViewModel(
	private val stateRepository: PlayerStateRepository,
	protected val connectivityManager: ConnectivityManager,
	protected val downloadManager: DownloadManager,
	private val preferenceManager: PreferenceManager,
	protected val playbackAccountBoundary: PlaybackAccountBoundary? = null
) : ViewModel() {

	@Suppress("PropertyName")
	protected val _uiState = MutableStateFlow(PlayerUiState(playbackOwnerId = playbackAccountBoundary?.capture()?.ownerId))
	val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()
	val playbackStartFeedback = PlaybackStartFeedback()
	private var initialStateRestoreInvalidated = false
	private var initialRestorePlaybackSuppressed = false
	private val initialStateRestoreCompleted = CompletableDeferred<Unit>()

	protected suspend fun awaitInitialStateRestore() = initialStateRestoreCompleted.await()
	protected fun suppressInitialRestorePlayback() {
		initialRestorePlaybackSuppressed = true
	}
	private val unregisterPlaybackAccount = playbackAccountBoundary?.register { nextOwner ->
		cancelPendingInitialRestore()
		playbackStartFeedback.cancel()
		onPlaybackAccountRevoked()
		_uiState.value = PlayerUiState(playbackOwnerId = nextOwner, isPaused = true)
	}

	protected open fun onPlaybackAccountRevoked() {}

	protected fun cancelPendingInitialRestore() {
		initialStateRestoreInvalidated = true
		initialStateRestoreCompleted.complete(Unit)
	}

	override fun onCleared() {
		unregisterPlaybackAccount?.invoke()
		super.onCleared()
	}

	// Narrow views of uiState so always-on chrome (mini player, bottom bar) can subscribe to
	// only the slice they render and avoid recomposing on every playback-position tick.
	val currentSongFlow: Flow<DomainSong?> = uiState.map { it.currentSong }.distinctUntilChanged()
	val isPausedFlow: Flow<Boolean> = uiState.map { it.isPaused }.distinctUntilChanged()
	val progressFlow: Flow<Float> = uiState.map { it.progress }.distinctUntilChanged()
	val isLoadingFlow: Flow<Boolean> = uiState.map { it.isLoading }.distinctUntilChanged()
	val playbackDownloadProgressFlow: Flow<Float?> =
		uiState.map { it.playbackDownloadProgress }.distinctUntilChanged()

	private val _seekEvents = MutableSharedFlow<Float>(extraBufferCapacity = 1)
	val seekEvents: SharedFlow<Float> = _seekEvents.asSharedFlow()

	protected fun publishSeekEvent(normalized: Float) {
		_seekEvents.tryEmit(normalized.coerceIn(0f, 1f))
	}

	protected fun isAvailable(songId: String): Boolean {
		val isOnline = connectivityManager.isOnline.value
		val isDownloaded = downloadManager.getDownloadedFilePath(songId) != null
		return isOnline || isDownloaded || isCachedForPlayback(songId)
	}

	/** True when the platform can play the song completely from its streaming cache, without the server. */
	protected open fun isCachedForPlayback(songId: String): Boolean = false

	init {
		viewModelScope.launch {
			try {
				restoreState()
			} finally {
				initialStateRestoreCompleted.complete(Unit)
			}
			observeAndSaveState()
		}
	}

	abstract fun addToQueueSingle(song: DomainSong, notify: Boolean = true)
	abstract fun addToQueue(collection: DomainSongCollection, notify: Boolean = true)
	abstract fun addToQueue(songs: List<DomainSong>, notify: Boolean = true)
	abstract fun removeFromQueue(index: Int)
	abstract fun moveQueueItem(fromIndex: Int, toIndex: Int)
	abstract fun applyDiscoverQueueFilter(onComplete: (removedCount: Int) -> Unit = {})
	abstract fun clearQueue()
	abstract fun setPlaybackOrigin(origin: PlaybackOrigin?)
	abstract fun selectQueueItem(index: Int, playWhenReady: Boolean, origin: QueueSelectionOrigin)
	abstract fun playCollection(collection: DomainSongCollection, startSong: DomainSong)
	abstract fun playNextSingle(song: DomainSong)
	abstract fun playNext(collection: DomainSongCollection)
	abstract fun startSongRadio(song: DomainSong)
	abstract fun playRadio(radio: DomainRadio)
	abstract fun pause()
	open fun cancelPlaybackStart() { playbackStartFeedback.cancel() }
	abstract fun resume()
	abstract fun seek(normalized: Float)
	abstract fun next()
	abstract fun previous()
	abstract fun toggleShuffle()
	abstract fun toggleRepeat()
	abstract fun shufflePlay(collection: DomainSongCollection)
	open fun playAll(songs: List<DomainSong>, forceShuffle: Boolean = false) {
		if (songs.isEmpty()) return
		val shuffleEnabled = forceShuffle || uiState.value.isShuffleEnabled
		val playbackOrder = collectionPlaybackOrder(songs, shuffleEnabled)
		clearQueue()
		addToQueue(playbackOrder, notify = false)
		if (forceShuffle && !uiState.value.isShuffleEnabled) toggleShuffle()
		playAt(0)
	}
	abstract fun setPlaybackSpeed(value: Float)
	abstract fun setPlaybackPitch(value: Float)
	abstract fun openSystemEqualizer(): Boolean
	abstract fun refreshAudioEffects()
	abstract fun refreshPlaybackVolume()
	open fun setNowPlayingVideoClipAudioActive(active: Boolean) {}

	fun playAt(index: Int) {
		selectQueueItem(
			index = index,
			playWhenReady = true,
			origin = QueueSelectionOrigin.DirectPlay
		)
	}

	fun playNow(song: DomainSong) {
		clearQueue()
		addToQueueSingle(song, notify = false)
		playAt(0)
	}

	fun playNow(collection: DomainSongCollection, startIndex: Int = 0) {
		clearQueue()
		addToQueue(collection, notify = false)
		playAt(startIndex)
	}

	fun playNow(songs: List<DomainSong>, startIndex: Int = 0) {
		clearQueue()
		addToQueue(songs, notify = false)
		playAt(startIndex)
	}

	fun togglePlay() {
		if (!_uiState.value.isPaused) {
			pause()
		} else {
			resume()
		}
	}

	abstract fun syncPlayerWithState(state: PlayerUiState)

	private suspend fun restoreState() {
		if (initialStateRestoreInvalidated) return
		val account = playbackAccountBoundary?.capture()
		if (account != null && account.ownerId == null) return
		val savedJson = stateRepository.loadStateForUi()
		if (initialStateRestoreInvalidated) return
		if (!savedJson.isNullOrBlank()) {
			try {
				val decodedState = Json.decodeFromString<PlayerUiState>(savedJson)
				if (account != null && playbackAccountBoundary?.isCurrent(account) != true) return
				val restoredState = if (account == null) decodedState else
					decodedState.forPlaybackOwner(account.ownerId, playbackAccountBoundary?.legacyOwnerId) ?: return
				val stateToApply = restoredPlayerStateForPreferences(
					restoredState = restoredState,
					persistentQueue = preferenceManager.persistentQueue,
					resumePlaybackOnStartup = preferenceManager.resumePlaybackOnStartup
				)?.let { if (initialRestorePlaybackSuppressed) it.copy(isPaused = true) else it } ?: return

				_uiState.value = stateToApply

				syncPlayerWithState(stateToApply)

			} catch (e: Exception) {
				Logger.e("MediaPlayerViewModel", "Failed to restore state!", e)
				if (!initialStateRestoreInvalidated &&
					(account == null || playbackAccountBoundary?.isCurrent(account) == true)) {
					_uiState.value = PlayerUiState(playbackOwnerId = account?.ownerId, isPaused = true)
				}
			}
		}
	}

	@OptIn(FlowPreview::class)
	private fun observeAndSaveState() {
		viewModelScope.launch {
			val structuralSnapshots = _uiState.distinctUntilChangedBy {
				it.durablePlayerStateKey()
			}
			val progressSnapshots = _uiState.sample(5.seconds)

			merge(structuralSnapshots, progressSnapshots).collect(::persistState)
		}
	}

	private suspend fun persistState(state: PlayerUiState) {
		try {
			if (playbackAccountBoundary != null &&
				state.playbackOwnerId != playbackAccountBoundary.capture().ownerId) return
			if (!preferenceManager.persistentQueue) {
				stateRepository.clearState()
				return
			}

			// The whole queue is encoded every 5 s while playing: keep it off the main thread.
			val jsonString = withContext(Dispatchers.Default) { Json.encodeToString(state) }
			stateRepository.saveState(jsonString)
		} catch (e: Exception) {
			Logger.e("MediaPlayerViewModel", "Failed to save state!", e)
		}
	}
}
