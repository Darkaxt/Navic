package paige.navic.shared

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import paige.navic.domain.interactors.DefaultPlaybackQueueStateReducer
import paige.navic.domain.manager.PlaybackAccountBoundary
import paige.navic.domain.models.DomainSong
import paige.navic.ui.core.PlayerUiState

/**
 * Adds songs to the shown queue and to the player as one edit. At startup the player may not be
 * connected yet, or not hold the saved queue; adding before that would lose either. Confined to the
 * application thread.
 */
internal class AndroidPlaybackQueueEditor(
	private val scope: CoroutineScope,
	private val connectedController: StateFlow<Player?>,
	private val connectionFailed: StateFlow<Boolean>,
	private val state: MutableStateFlow<PlayerUiState>,
	private val accountBoundary: PlaybackAccountBoundary?,
	private val awaitInitialState: suspend () -> Unit,
	private val synchronizer: AndroidPlaybackStateSynchronizer,
	/** Takes the shown index from a player that already holds a queue. */
	private val refreshState: () -> Unit,
	private val restoreQueue: (PlayerUiState) -> Unit,
	private val onAppended: () -> Unit,
	private val mediaItemForSong: (DomainSong) -> MediaItem,
	private val mappingDispatcher: CoroutineDispatcher = Dispatchers.Default
) {
	private val editing = Mutex()
	private var queueGeneration = 0L
	private var pendingClear: PlaybackAccountBoundary.Lease? = null

	/** The queue was cleared or replaced: edits still waiting were meant for the old one. */
	fun onQueueReplaced() {
		queueGeneration++
	}

	/** The user cleared the queue; a player that isn't connected yet is cleared as soon as it is. */
	fun onQueueCleared() {
		onQueueReplaced()
		if (connectedController.value == null) pendingClear = accountBoundary?.capture()
	}

	/** Call before the new controller is shown to anything that reads or changes its queue. */
	fun onConnected(player: Player) {
		if (pendingClear?.let { accountBoundary?.isCurrent(it) } == true) player.clearMediaItems()
		pendingClear = null
	}

	fun enqueue(songs: List<DomainSong>, next: Boolean, notify: () -> Unit) {
		val account = accountBoundary?.capture()
		val generation = queueGeneration
		fun isCurrent() = generation == queueGeneration &&
			account?.ownerId != null && accountBoundary?.isCurrent(account) == true
		scope.launch {
			// One at a time, in the order they were asked for.
			editing.withLock {
				val items = withContext(mappingDispatcher) { songs.map(mediaItemForSong) }
				awaitInitialState()
				combine(connectedController, connectionFailed) { player, failed -> player != null || failed }.first { it }
				if (!isCurrent()) return@launch
				synchronizer.awaitQueue { state.value }
				if (!isCurrent()) return@launch
				val player = connectedController.value
				val playerHasQueue = player != null && player.mediaItemCount > 0
				if (playerHasQueue) refreshState()
				val queueMissingInPlayer = !playerHasQueue && state.value.queue.isNotEmpty()
				if (!queueMissingInPlayer) {
					if (next) player?.addMediaItems(state.value.currentIndex + 1, items) else player?.addMediaItems(items)
				}
				state.update {
					if (next) DefaultPlaybackQueueStateReducer.insertNext(it, songs)
					else DefaultPlaybackQueueStateReducer.append(it, songs)
				}
				if (queueMissingInPlayer) restoreQueue(state.value)
				if (!next) onAppended()
				notify()
			}
		}
	}
}
