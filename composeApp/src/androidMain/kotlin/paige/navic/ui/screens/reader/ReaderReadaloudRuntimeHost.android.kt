package paige.navic.ui.screens.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import org.koin.compose.koinInject
import paige.navic.domain.repositories.BinderyReadingProgress
import paige.navic.domain.repositories.BinderyRepository
import paige.navic.reader.EmbeddedReadaloudPlaybackBridge
import paige.navic.reader.ReadaloudPlaybackLogTag
import paige.navic.reader.ReaderEngineCommand
import paige.navic.reader.ReaderOpenPublications
import paige.navic.reader.ReaderPublicationKind
import paige.navic.reader.ReaderReadaloudPlaybackCommand
import paige.navic.reader.ReaderReadaloudPlaybackUiState
import paige.navic.reader.ReaderReadaloudReaderInteraction
import paige.navic.reader.ReaderReadaloudSyncState
import paige.navic.reader.ReaderSessionLease
import paige.navic.reader.StorytellerReadaloudRuntime
import paige.navic.reader.StorytellerReadaloudRuntimeLoader
import paige.navic.reader.embeddedReadaloudVersionRowId
import paige.navic.reader.forgetPreparedReaderPublication
import paige.navic.reader.metadataLabelsForPlaybackPosition
import paige.navic.reader.onPlaybackPosition
import paige.navic.reader.onReaderInteraction
import paige.navic.reader.readerManagedStorageRoot
import paige.navic.reader.readerPublicationCacheKey
import paige.navic.reader.readerPublicationResourceLogLabel
import paige.navic.reader.readerPublicationValidator
import paige.navic.reader.setSyncEnabled
import paige.navic.reader.toPublicationResourceRequest
import paige.navic.shared.AudiobookPlaybackManager
import paige.navic.ui.navigation.Screen
import paige.navic.util.core.Logger

@Composable
actual fun ReaderReadaloudRuntimeHost(
	reader: Screen.Reader,
	readaloudSyncEnabled: Boolean,
	readerInteraction: ReaderReadaloudReaderInteraction?,
	readerInteractionKey: Long,
	onPublicationReady: (String, BinderyReadingProgress?) -> Unit,
	onEngineCommand: (ReaderEngineCommand, Long) -> Unit,
	playbackCommand: ReaderReadaloudPlaybackCommand?,
	playbackCommandKey: Long,
	onPlaybackState: (ReaderReadaloudPlaybackUiState) -> Unit,
	onError: (String) -> Unit
) {
	if (reader.kind != ReaderPublicationKind.Readaloud || !reader.mediaOverlayEnabled) return

	val context = LocalContext.current
	val repository = koinInject<BinderyRepository>()
	val audiobookPlaybackManager = koinInject<AudiobookPlaybackManager>()
	val audiobookUiState by audiobookPlaybackManager.uiState.collectAsState()
	val playbackTimelineRevision by audiobookPlaybackManager.playbackTimelineRevision.collectAsState()
	var runtime by remember(reader.resourceHref) { mutableStateOf<StorytellerReadaloudRuntime?>(null) }
	var syncState by remember(reader.resourceHref) {
		mutableStateOf(ReaderReadaloudSyncState(syncEnabled = readaloudSyncEnabled))
	}
	var consumedUserNavigationCausalSequence by remember(reader.resourceHref) {
		mutableStateOf<Long?>(null)
	}
	val currentRuntime by rememberUpdatedState(runtime)
	val currentSyncState by rememberUpdatedState(syncState)
	val currentOnEngineCommand by rememberUpdatedState(onEngineCommand)
	val currentOnPlaybackState by rememberUpdatedState(onPlaybackState)
	val currentOnPublicationReady by rememberUpdatedState(onPublicationReady)
	val currentOnError by rememberUpdatedState(onError)
	val sessionLeases = remember { mutableListOf<ReaderSessionLease>() }
	val controller = remember(audiobookPlaybackManager, reader.bookId, reader.title, reader.resourceHref) {
		EmbeddedReadaloudPlaybackBridge(
			audiobookPlaybackManager = audiobookPlaybackManager,
			bookId = reader.bookId,
			bookTitle = reader.title,
			versionRowId = embeddedReadaloudVersionRowId(reader.resourceHref),
			currentPlan = { currentRuntime?.playbackPlan }
		)
	}

	val request = remember(reader) { reader.toPublicationResourceRequest().copy(externalShellCoverHref = null) }
	DisposableEffect(request) {
		// Without a resource, loading below reports the error.
		val cacheKey = request.takeIf { it.resourceHref.isNotBlank() }?.readerPublicationCacheKey()
		val close = cacheKey?.let(ReaderOpenPublications::open)
		onDispose { close?.invoke() }
	}

	DisposableEffect(controller, sessionLeases) {
		onDispose {
			controller.release()
			sessionLeases.forEach(ReaderSessionLease::release)
		}
	}

	LaunchedEffect(runtime, audiobookUiState, playbackTimelineRevision, syncState.syncEnabled) {
		val activeRuntime = currentRuntime ?: return@LaunchedEffect
		val position = controller.currentLoadedPosition()
		if (position == null) {
			currentOnPlaybackState(
				ReaderReadaloudPlaybackUiState(
					isAvailable = true,
					isPlaying = false,
					syncEnabled = currentSyncState.syncEnabled
				)
			)
			return@LaunchedEffect
		}
		currentOnPlaybackState(
			position.toReaderReadaloudPlaybackUiState(
				isAvailable = true,
				activeAudioLabel = activeRuntime.timeline.activeLabelForPlaybackPosition(
					plan = activeRuntime.playbackPlan,
					position = position
				),
				activeAudioMetadata = activeRuntime.playbackPlan.metadataLabelsForPlaybackPosition(position),
				syncEnabled = currentSyncState.syncEnabled
			)
		)
		val nextState = currentSyncState.onPlaybackPosition(
			plan = activeRuntime.playbackPlan,
			timeline = activeRuntime.timeline,
			position = position
		)
		if (nextState.engineCommandKey != currentSyncState.engineCommandKey) {
			nextState.engineCommand?.let { command ->
				currentOnEngineCommand(command, nextState.engineCommandKey)
			}
		}
		syncState = nextState
	}

	LaunchedEffect(reader.bookId, reader.resourceHref, reader.title) {
		runtime = null
		syncState = ReaderReadaloudSyncState(syncEnabled = readaloudSyncEnabled)
		consumedUserNavigationCausalSequence = null
		Logger.i(
			ReadaloudPlaybackLogTag,
			"Preparing readaloud publication bookId=${reader.bookId} " +
				"resource=${readerPublicationResourceLogLabel(reader.resourceHref)} " +
				"source=${readerPublicationResourceLogLabel(reader.publicationUrl)}"
		)
		val savedProgressLookup = async { repository.savedReaderProgressFor(reader) }
		runCatching {
			StorytellerReadaloudRuntimeLoader(
				fetchResourceBytes = { path ->
					Logger.i(
						ReadaloudPlaybackLogTag,
						"Fetching readaloud resource path=${readerPublicationResourceLogLabel(path)}"
					)
					repository.getResourceBytes(path).getOrThrow().also { bytes ->
						Logger.i(
							ReadaloudPlaybackLogTag,
							"Fetched readaloud resource path=${readerPublicationResourceLogLabel(path)} bytes=${bytes.size}"
						)
					}
				},
				cacheRoot = readerManagedStorageRoot(context),
				fetchResourceValidator = repository::readerPublicationValidator,
				onReplacing = ::forgetPreparedReaderPublication
			).load(request)
		}.fold(
			onSuccess = { loadedRuntime ->
				sessionLeases += loadedRuntime.sessionLease
				val savedProgress = savedProgressLookup.await()
				runtime = loadedRuntime
				Logger.i(
					ReadaloudPlaybackLogTag,
					"Readaloud publication prepared url=${readerPublicationResourceLogLabel(loadedRuntime.publicationUrl)} " +
						"cache=${if (loadedRuntime.fromCache) "hit" else "miss"} " +
						"cacheKey=${loadedRuntime.cacheKey} " +
						"tracks=${loadedRuntime.playbackPlan.mediaItems.size} " +
						"clips=${loadedRuntime.timeline.clips.size}"
				)
				// Opening only prepares the plan; Play is what loads it into AudiobookPlaybackManager.
				onPlaybackState(
					ReaderReadaloudPlaybackUiState(
						isAvailable = true,
						syncEnabled = syncState.syncEnabled
					)
				)
				currentOnPublicationReady(loadedRuntime.publicationUrl, savedProgress)
			},
			onFailure = { error ->
				savedProgressLookup.cancel()
				if (error is CancellationException) throw error
				Logger.e(
					ReadaloudPlaybackLogTag,
					"Failed to load readaloud publication " +
						"bookId=${reader.bookId} resource=${readerPublicationResourceLogLabel(reader.resourceHref)} " +
						"title=${reader.title}",
					error
				)
				onPlaybackState(ReaderReadaloudPlaybackUiState(isAvailable = false))
				currentOnError(error.message ?: "Unable to load readaloud publication.")
			}
		)
	}

	LaunchedEffect(playbackCommandKey) {
		when (playbackCommand) {
			ReaderReadaloudPlaybackCommand.Play -> controller.play()
			ReaderReadaloudPlaybackCommand.Pause -> controller.pause()
			ReaderReadaloudPlaybackCommand.StopAndReset -> controller.stopAndReset()
			is ReaderReadaloudPlaybackCommand.SeekTo -> controller.seekTo(playbackCommand.positionMs)
			is ReaderReadaloudPlaybackCommand.SeekToTrack ->
				controller.seekTo(playbackCommand.trackIndex, playbackCommand.positionMs)
			is ReaderReadaloudPlaybackCommand.SetSpeed -> controller.setPlaybackSpeed(playbackCommand.speed)
			is ReaderReadaloudPlaybackCommand.SetSyncEnabled -> {
				if (!playbackCommand.enabled) {
					controller.stopAndReset()
				}
				val nextState = syncState.setSyncEnabled(playbackCommand.enabled)
				if (nextState.engineCommandKey != syncState.engineCommandKey) {
					nextState.engineCommand?.let { command ->
						currentOnEngineCommand(command, nextState.engineCommandKey)
					}
				}
				syncState = nextState
			}
			null -> Unit
		}
	}

	LaunchedEffect(readerInteractionKey) {
		val interaction = readerInteraction ?: return@LaunchedEffect
		val activeRuntime = runtime ?: return@LaunchedEffect
		val navigationSequence =
			(interaction as? ReaderReadaloudReaderInteraction.UserNavigation)?.causalSequence
		if (navigationSequence != null && navigationSequence == consumedUserNavigationCausalSequence) {
			return@LaunchedEffect
		}
		val step = syncState.onReaderInteraction(
			plan = activeRuntime.playbackPlan,
			timeline = activeRuntime.timeline,
			interaction = interaction,
			position = controller.currentLoadedPosition()
		)
		step.consumedUserNavigationCausalSequence?.let {
			consumedUserNavigationCausalSequence = it
		}
		if (step.state.engineCommandKey != syncState.engineCommandKey) {
			step.state.engineCommand?.let { command ->
				onEngineCommand(command, step.state.engineCommandKey)
			}
		}
		syncState = step.state
		step.audioSeekTarget?.let { seekTarget ->
			controller.seekTo(seekTarget.trackIndex, seekTarget.positionMs)
		}
	}
}

private fun paige.navic.reader.ReadaloudPlaybackPosition.toReaderReadaloudPlaybackUiState(
	isAvailable: Boolean,
	activeAudioLabel: String? = null,
	activeAudioMetadata: paige.navic.reader.ReadaloudPlaybackMetadataLabels? = null,
	syncEnabled: Boolean = true
): ReaderReadaloudPlaybackUiState =
	ReaderReadaloudPlaybackUiState(
		isAvailable = isAvailable,
		isPlaying = isPlaying,
		trackIndex = trackIndex,
		positionMs = positionMs,
		durationMs = durationMs,
		playbackSpeed = playbackSpeed,
		activeAudioLabel = activeAudioLabel,
		activeAudioMetadata = activeAudioMetadata,
		syncEnabled = syncEnabled
	)
