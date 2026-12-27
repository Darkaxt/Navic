package paige.navic.domain.manager

import dev.zt64.subsonic.api.model.SubsonicException
import io.ktor.client.plugins.ResponseException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import navic.composeapp.generated.resources.Res
import navic.composeapp.generated.resources.info_status_idle
import org.jetbrains.compose.resources.StringResource
import paige.navic.data.database.dao.AlbumDao
import paige.navic.data.database.dao.SyncActionDao
import paige.navic.data.database.entities.SyncActionEntity
import paige.navic.data.database.entities.SyncActionType
import paige.navic.domain.repositories.DbRepository
import paige.navic.domain.models.afterSyncFailure
import paige.navic.domain.models.classifySyncFailure
import paige.navic.domain.models.processOrderedSyncActions
import paige.navic.util.core.Logger
import paige.navic.util.core.redactLoggedNetworkUrls
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

data class SyncState(
	val isSyncing: Boolean = false,
	val progress: Float = 0f,
	val message: StringResource = Res.string.info_status_idle,
	val deadLetterCount: Int = 0
)

@OptIn(ExperimentalCoroutinesApi::class)
class SyncManager(
	private val repository: DbRepository,
	private val syncDao: SyncActionDao,
	private val albumDao: AlbumDao,
	private val connectivityManager: ConnectivityManager,
	private val sessionManager: SessionManager,
	private val preferenceManager: PreferenceManager,
	private val sessionLifetime: AuthenticatedSessionLifetime
) {
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
	private var syncJob: Job? = null
	private var retryWakeJob: Job? = null
	private val syncWakeups = Channel<Unit>(capacity = 1)
	private val requestMutex = Mutex()
	private val enqueueMutex = Mutex()
	private var fullSyncRequested = false
	private val pendingSyncWaiters = mutableListOf<CompletableDeferred<Result<Unit>>>()

	private val fullSyncThreshold = 1.hours
	private val completeLibrarySyncThreshold = 24.hours

	val syncState: StateFlow<SyncState>
		field = MutableStateFlow(SyncState())

	init {
		sessionLifetime.repeatInSession {
			launch {
				for (ignored in syncWakeups) {
					val (forceFull, waiters) = requestMutex.withLock {
						val request = fullSyncRequested to pendingSyncWaiters.toList()
						fullSyncRequested = false
						pendingSyncWaiters.clear()
						request
					}
					val result = try {
						runSyncCycle(forceFull)
					} catch (error: CancellationException) {
						throw error
					} catch (error: Throwable) {
						Logger.e("SyncManager", "Sync cycle failed; actor remains available.", error)
						Result.failure(error)
					}
					waiters.forEach { it.complete(result) }
				}
			}
			launch {
				connectivityManager.isOnline.collect { isOnline ->
					if (isOnline) requestSync()
				}
			}
			awaitCancellation()
		}
		scope.launch {
			sessionManager.ownerId.flatMapLatest { ownerId ->
				ownerId?.let(syncDao::observeDeadLetterCount) ?: flowOf(0)
			}.collect { count ->
				syncState.update { it.copy(deadLetterCount = count) }
			}
		}
	}

	fun startPeriodicSync() {
		Logger.i("SyncManager", "Starting periodic sync cicle.")
		if (syncJob?.isActive == true) return

		scope.launch {
			if (sessionLifetime.currentScope() != null && (albumDao.getAlbumCount() == 0
				|| preferenceManager.lastFullSyncTime <= 0L
				)
			) {
				Logger.i("SyncManager", "Syncing now because we haven't synced before")
				requestSync(forceFull = true)
			}
		}

		syncJob = scope.launch {
			while (isActive) {
				if (sessionLifetime.currentScope() != null) requestSync()
				delay(15.minutes)
			}
		}
	}

	fun triggerManualSync() {
		requestSync(forceFull = true)
	}

	suspend fun syncNow(): Result<Unit> {
		val completion = CompletableDeferred<Result<Unit>>()
		requestSync(forceFull = true, completion = completion)
		return completion.await()
	}

	fun stopPeriodicSync() {
		syncJob?.cancel()
		syncState.value = SyncState(isSyncing = false)
	}

	/**
	 * Binds the change to the signed-in account at the call, so call it before any slow local write.
	 * Writes outlive the session and keep their order: sign-out cannot lose or swap one.
	 */
	fun enqueueAction(actionType: SyncActionType, itemId: String) {
		val action = SyncActionEntity(
			actionType = actionType,
			itemId = itemId,
			createdAtEpochMs = Clock.System.now().toEpochMilliseconds(),
			ownerId = sessionManager.ownerId.value ?: return
		)
		scope.launch(start = CoroutineStart.UNDISPATCHED) {
			enqueueMutex.withLock { syncDao.enqueue(action) }
			requestSync()
		}
	}

	/** Wait for the account-scoped outbox write before reporting a queued deletion. */
	suspend fun queuePlaylistDeletion(playlistId: String) {
		val owner = sessionManager.ownerId.value ?: error("Sign in before deleting a playlist")
		val action = SyncActionEntity(
			actionType = SyncActionType.DELETE_PLAYLIST,
			itemId = playlistId,
			createdAtEpochMs = Clock.System.now().toEpochMilliseconds(),
			ownerId = owner
		)
		enqueueMutex.withLock { syncDao.enqueue(action) }
		requestSync()
	}

	private fun requestSync(
		forceFull: Boolean = false,
		completion: CompletableDeferred<Result<Unit>>? = null
	) {
		scope.launch {
			requestMutex.withLock {
				fullSyncRequested = fullSyncRequested || forceFull
				completion?.let(pendingSyncWaiters::add)
			}
			syncWakeups.trySend(Unit)
		}
	}

	private suspend fun runSyncCycle(forceFull: Boolean): Result<Unit> {
		processDueQueueActions()
		scheduleNextRetryWakeup()

		val currentTime = Clock.System.now()
		var cycleResult = Result.success(Unit)
		if (forceFull || currentTime - Instant.fromEpochMilliseconds(preferenceManager.lastFullSyncTime) > fullSyncThreshold) {
				Logger.i("SyncManager", "Starting full library pull...")

				syncState.update {
					it.copy(isSyncing = true)
				}

				try {
					// #92 F7: the hourly pass fetches only changed albums; a forced sync or one a day
					// after the last complete pass fetches every album again.
					val complete = forceFull || currentTime -
						Instant.fromEpochMilliseconds(preferenceManager.lastCompleteLibrarySyncTime) > completeLibrarySyncThreshold
					val result = repository.syncEverything(complete) { progress, message ->
						syncState.update {
							it.copy(isSyncing = true, progress = progress, message = message)
						}
					}

					if (result.isSuccess) {
						preferenceManager.lastFullSyncTime = currentTime.toEpochMilliseconds()
						if (complete) preferenceManager.lastCompleteLibrarySyncTime = currentTime.toEpochMilliseconds()
						Logger.i("SyncManager", "Full library sync complete.")
					}
					cycleResult = result

				} finally {
					syncState.update {
						it.copy(isSyncing = false, message = Res.string.info_status_idle)
					}
				}
		}
		return cycleResult
	}

	private suspend fun scheduleNextRetryWakeup() {
		retryWakeJob?.cancel()
		val nowEpochMs = Clock.System.now().toEpochMilliseconds()
		val ownerId = sessionManager.ownerId.value ?: return
		val nextRetryEpochMs = syncDao.getNextRetryEpochMs(ownerId, nowEpochMs) ?: return
		retryWakeJob = scope.launch {
			delay((nextRetryEpochMs - Clock.System.now().toEpochMilliseconds()).coerceAtLeast(0L))
			requestSync()
		}
	}

	private suspend fun processDueQueueActions() {
		val ownerId = sessionManager.ownerId.value ?: return
		val actions = syncDao.getDueActions(ownerId, Clock.System.now().toEpochMilliseconds())
		if (actions.isEmpty()) return

		processOrderedSyncActions(
			actions = actions,
			execute = { action ->
				sessionManager.withApi { api -> when (action.actionType) {
					SyncActionType.STAR -> api.star(action.itemId)
					SyncActionType.UNSTAR -> api.unstar(action.itemId)
					SyncActionType.DELETE_PLAYLIST -> api.deletePlaylist(action.itemId)
					SyncActionType.SCROBBLE -> api.scrobble(
						action.itemId,
						action.createdAtEpochMs.takeIf { it > 0 }
							?.let(Instant::fromEpochMilliseconds)
							?: Clock.System.now(),
						submission = true
					)

					SyncActionType.STAR_0 -> api.setRating(action.itemId, 0)
					SyncActionType.STAR_1 -> api.setRating(action.itemId, 1)
					SyncActionType.STAR_2 -> api.setRating(action.itemId, 2)
					SyncActionType.STAR_3 -> api.setRating(action.itemId, 3)
					SyncActionType.STAR_4 -> api.setRating(action.itemId, 4)
					SyncActionType.STAR_5 -> api.setRating(action.itemId, 5)
				} }
			},
			onSuccess = { action ->
				if (action.actionType == SyncActionType.DELETE_PLAYLIST) {
					syncDao.finishPlaylistDeletion(action.id, action.itemId)
				} else {
					syncDao.removeAction(action.id)
				}
				Logger.i(
					"SyncManager",
					"Successfully synced ${action.actionType} for ${action.itemId}"
				)
			},
			onFailure = { action, error ->
				if (error is CancellationException) throw error
				val disposition = classifySyncFailure(
					httpStatus = (error as? ResponseException)?.response?.status?.value,
					subsonicErrorCode = (error as? SubsonicException)?.code
				)
				val failedAction = action.afterSyncFailure(
					disposition = disposition,
					nowEpochMs = Clock.System.now().toEpochMilliseconds(),
					errorSummary = (error.message ?: error::class.simpleName ?: "Unknown error").redactLoggedNetworkUrls().take(500)
				)
				syncDao.updateAction(failedAction)
				Logger.e(
					"SyncManager",
					"Failed ${action.actionType} for ${action.itemId}; disposition=$disposition",
					error
				)
			}
		)
	}
}
