package paige.navic.shared

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AndroidMediaPlayerViewModelSourceTest {
	@Test
	fun serviceResumptionSharesTheValidatedCacheAndStreamingSourcePolicy() {
		val service = androidSharedSourceFile("MediaPlayer.android.kt").readText()
		val factory = androidSharedSourceFile("AndroidMediaItemFactory.android.kt").readText()
		val viewModel = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt").readText()
		assertContains(service, "override fun onPlaybackResumption(")
		assertContains(service, "AndroidMediaItemFactory(sessionManager, downloadManager, applicationContext,")
		assertContains(service, "itemFactory::toMediaItem")
		assertContains(service, "playbackResumption?.onPlayerCommand(playerCommand)")
		assertContains(service, "playbackResumption?.close()")
		assertContains(service, "playbackStreamUri(id, sessionManager, preferenceManager, connectivityManager.isCellular.value)")
		assertContains(viewModel, "playbackStreamUri(id, sessionManager, preferenceManager, connectivityManager.isCellular.value)")
		val sourceSelection = factory.substringAfter("private fun DomainSong.mediaUri()")
		assertTrue(sourceSelection.indexOf("downloadManager.getDownloadedFilePath(id)") < sourceSelection.indexOf("streamUriForSongId(id)"))
	}

	@Test
	fun networkQualityAndTrackDetailsFollowTheSelectedSource() {
		val viewModel = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt").readText()
		val collect = viewModel.substringAfter("latestDownloadsById = downloads.associateBy")
			.substringBefore("override fun refreshAudioEffects")
		assertContains(collect, "downloadManager.getDownloadedFilePath(latestDownloadsById[item.mediaId])")
		assertContains(collect, "val newItem = playbackSourceUpdate(")
		assertContains(collect, "isCurrentItem = i == currentIndex")
		assertContains(collect, "PlaybackService.refreshQueuedSources(player, account, updates)")
		assertFalse(collect.contains("player.replaceMediaItem(i,"))
		assertContains(viewModel, "sourceTimelineRevision.update { it + 1 }")
		assertContains(viewModel, "controllerSetupJob?.cancel()")
		assertContains(viewModel, "state.withPlaybackTracks(Tracks.EMPTY)")
		assertContains(viewModel, "state.withPlaybackTracks(tracks)")
		assertContains(viewModel, "controller.currentMediaItem?.requestedPlaybackBitrateKbps()")
		val resume = viewModel.substringAfter("override fun resume()").substringBefore("private fun effectivePlaybackVolume")
		assertContains(resume, "player.playbackState == Player.STATE_IDLE || player.playerError != null")
		assertContains(resume, "playbackSourceUpdate(item,")
		val row = commonSourceFile("ui/screens/nowPlaying/components/rows/TechnicalInfoRow.kt").readText()
		assertContains(row, "requestedTranscodeBitrateKbps = playerState.playbackRequestedTranscodeBitrate")
		assertFalse(row.contains("streamingQualityCellular"))
	}

	@Test
	fun recoveryTargetsResolveAUsableLocalSourceBeforeSeeking() {
		val recovery = androidSharedSourceFile("AndroidStablePlaybackRecoveryCoordinator.android.kt").readText()
		assertContains(recovery, "preferredSongIds = cachedSongIds")
		for (function in listOf("finishConfirmedMissingSong", "finishTerminalFailure")) {
			assertContains(recovery.substringAfter("fun $function(").substringBefore("\n\t}"),
				"seekToRecoveryTarget(player, state, targetIndex)")
		}
		val seek = recovery.substringAfter("fun seekToRecoveryTarget(").substringBefore("\n\t}")
		assertTrue(seek.indexOf("getDownloadedFilePath") < seek.indexOf("player.seekTo"))
		assertContains(seek, "setUri(localUri)")
	}

	@Test
	fun idleNavigationAndOutageRecoveryAreWiredToTheBehavioralPolicies() {
		val viewModel = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt").readText()
		for (command in listOf("selectQueueItemIfAvailable", "next", "previous")) {
			val body = viewModel.substringAfter("fun $command(").substringBefore("\n\t}")
			assertContains(body, "prepareIdlePlaybackAfterSeek()", message = command)
		}
		val recovery = androidSharedSourceFile("AndroidStablePlaybackRecoveryCoordinator.android.kt").readText()
		val outage = recovery.substringAfter("fun handleServiceUnavailable(")
			.substringBefore("fun handleServiceRestored(")
		assertTrue(outage.indexOf("shouldKeepLocalPlaybackDuringOutage(") < outage.indexOf("val recovery = pendingRecovery("))
		assertContains(recovery, "positionMs = playbackRecoveryPositionMs(")
	}

	@Test
	fun supersedingCommandsInvalidateInitialDatastoreRestoreBeforeUiPublication() {
		val viewModel = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt").readText()
		val base = commonSourceFile("shared/MediaPlayer.kt").readText()
		val cancellation = viewModel.substringAfter("cancelPendingRestore = {").substringBefore("},")
		assertContains(cancellation, "cancelPendingInitialRestore()")
		assertContains(cancellation, "playbackStateSynchronizer.cancelPendingRestore()")
		val restore = base.substringAfter("private suspend fun restoreState()")
			.substringBefore("private fun observeAndSaveState()")
		val afterLoad = restore.substringAfter("stateRepository.loadStateForUi()")
		assertTrue(afterLoad.indexOf("if (initialStateRestoreInvalidated) return") in
			0 until afterLoad.indexOf("_uiState.value = stateToApply"))
		assertContains(restore, "!initialStateRestoreInvalidated &&")
		assertContains(base, "initialStateRestoreInvalidated = true")
		val cancelInitial = base.substringAfter("protected fun cancelPendingInitialRestore()").substringBefore("\n\t}")
		assertContains(cancelInitial, "initialStateRestoreCompleted.complete(Unit)")
	}

	@Test
	fun bulkStartupFeedbackIsGlobalAndSupersedingCommandsCancelPreparation() {
		val viewModel = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt").readText()
		val app = commonSourceFile("App.kt").readText()
		val dialog = commonSourceFile("ui/components/common/PlaybackStartDialog.kt").readText()
		assertContains(app, "PlaybackStartDialog(player.playbackStartFeedback, onCancel = player::cancelPlaybackStart)")
		assertContains(dialog, "onDismissRequest = onCancel")
		assertContains(dialog, "dismissOnClickOutside = false")
		assertContains(dialog, "VinylRecordOverlay(")
		assertFalse(dialog.contains("TextButton("))
		assertFalse(dialog.contains("feedback::hide"))
		val cancelStart = viewModel.substringAfter("override fun cancelPlaybackStart()").substringBefore("override fun pause()")
		assertContains(cancelStart, "bulkPlaybackCoordinator.cancelFromUser")
		assertContains(cancelStart, "pause()")
		assertContains(cancelStart, "controller?.stop()")
		// Cancelling can resume a waiting queue edit at once, so the edits are dropped first.
		val clear = viewModel.substringAfter("override fun clearQueue(").substringAfter("{")
			.substringBefore("viewModelScope.launch").trim().lines().map(String::trim)
		assertEquals(listOf("queueEditor.onQueueCleared()", "bulkPlaybackCoordinator.cancel()"), clear.take(2))
		val pause = viewModel.substringAfter("override fun pause()").substringBefore("private fun cancelTransportCommand")
		assertContains(pause, "bulkPlaybackCoordinator.cancel(invalidateRestore = false)")
		assertContains(pause, "cancelTransportCommand()")
		assertContains(pause, "playbackStateSynchronizer.cancelPendingRestore()")
		assertContains(pause, "suppressInitialRestorePlayback()")
		listOf("selectQueueItem", "resume", "next", "previous", "seek").forEach { command ->
			val body = viewModel.substringAfter("override fun $command(").substringBefore("\n\t}")
			assertContains(body, "runTransportCommand(", message = command)
		}
		val transport = viewModel.substringAfter("private fun runTransportCommand(").substringBefore("override fun resume()")
		assertContains(transport, "bulkPlaybackCoordinator.cancel(invalidateRestore = false)")
		assertContains(transport, "transportCommands.run(reason, preservePlayIntent, beforeWait, command)")
		assertContains(viewModel, "playbackStateSynchronizer::restoreForCommand")
		assertContains(viewModel, "{ awaitInitialStateRestore() }")
		val commands = androidSharedSourceFile("AndroidPlaybackTransportCoordinator.android.kt").readText()
		assertTrue(commands.indexOf("awaitInitialState()") < commands.indexOf("restore(snapshot)"))
		assertTrue(commands.indexOf("restore(snapshot)") < commands.indexOf("command(player)"))
		assertContains(commands, "revision != generation")
		assertContains(commands, "accountBoundary.isCurrent(account)")
		val starts = androidSharedSourceFile("AndroidBulkPlaybackCoordinator.android.kt").readText()
		listOf("playCollection", "startSongRadio", "playRadio").forEach { command ->
			assertContains(viewModel, "bulkPlaybackCoordinator.$command(")
			val body = starts.substringAfter("fun $command(").substringAfter("{").trimStart()
			assertTrue(body.startsWith("launchStart("), command)
		}
		val synchronizer = androidSharedSourceFile("AndroidPlaybackStateSynchronizer.android.kt").readText()
		assertContains(synchronizer, "restoreJob?.cancel()")
		assertContains(synchronizer, "restoreGeneration != generation")
	}

	@Test
	fun mediaItemMetadataMappingLivesOutsideAndroidMediaPlayerViewModel() {
		val viewModel = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt")
		val mediaItemFactory = androidSharedSourceFile("AndroidMediaItemFactory.android.kt")
		val viewModelText = viewModel.readText()
		val factoryText = mediaItemFactory.readText()

		assertTrue(
			viewModel.readLines().size < 1_500,
			"AndroidMediaPlayerViewModel should not own Media3 metadata construction and stream/download URI selection."
		)
		assertContains(viewModelText, "private val mediaItemFactory = AndroidMediaItemFactory(")
		assertContains(viewModelText, "mediaItemFactory::toMediaItem")
		assertContains(factoryText, "internal class AndroidMediaItemFactory")
		assertContains(factoryText, "fun toMediaItem(song: DomainSong): MediaItem")
		assertContains(factoryText, "MediaMetadata.Builder()")
		assertContains(factoryText, "downloadManager.getDownloadedFilePath(id)")
	}

	@Test
	fun nowPlayingBroadcastStateLivesOutsideAndroidMediaPlayerViewModel() {
		val viewModel = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt")
		val broadcaster = androidSharedSourceFile("AndroidNowPlayingBroadcaster.android.kt")
		val viewModelText = viewModel.readText()
		val broadcasterText = broadcaster.readText()

		assertTrue(
			viewModel.readLines().size < 1_450,
			"AndroidMediaPlayerViewModel should not own widget broadcast dedupe state or artwork URL assembly."
		)
		assertContains(viewModelText, "private val nowPlayingBroadcaster = AndroidNowPlayingBroadcaster(")
		assertContains(viewModelText, "nowPlayingBroadcaster.send(")
		assertContains(broadcasterText, "internal class AndroidNowPlayingBroadcaster")
		assertContains(broadcasterText, "fun send(")
		assertContains(broadcasterText, "shouldSendNowPlayingWidgetUpdate(")
		assertContains(broadcasterText, "playbackArtworkForSong(song)")
		assertFalse(
			broadcasterText.contains("activeArtworkUrl(") ||
				broadcasterText.contains("externalFallbackArtworkUrl("),
			"Now-playing broadcasts must use the shared Aurral-first playback artwork resolver, not server-first fallback helpers."
		)
	}

	@Test
	fun playbackFadeJobStateLivesOutsideAndroidMediaPlayerViewModel() {
		val viewModel = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt")
		val fader = androidSharedSourceFile("AndroidPlaybackVolumeFader.android.kt")
		val viewModelText = viewModel.readText()
		val faderText = fader.readText()

		assertTrue(
			viewModel.readLines().size < 1_410,
			"AndroidMediaPlayerViewModel should not own playback fade coroutine state."
		)
		assertContains(viewModelText, "private val playbackVolumeFader = AndroidPlaybackVolumeFader(")
		assertContains(viewModelText, "playbackVolumeFader.start(")
		assertContains(viewModelText, "playbackVolumeFader.cancel(")
		assertContains(faderText, "internal class AndroidPlaybackVolumeFader")
		assertContains(faderText, "private var fadeJob: Job? = null")
		assertContains(faderText, "restoreVolumeOnCancel")
	}

	@Test
	fun playbackOriginCheckpointStateLivesOutsideAndroidMediaPlayerViewModel() {
		val viewModel = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt")
		val recorder = androidSharedSourceFile("AndroidPlaybackOriginRecorder.android.kt")
		val viewModelText = viewModel.readText()
		val recorderText = recorder.readText()

		assertTrue(
			viewModel.readLines().size < 1_360,
			"AndroidMediaPlayerViewModel should not own playback-origin tracker/checkpoint state."
		)
		assertContains(viewModelText, "private val playbackOriginRecorder = AndroidPlaybackOriginRecorder(")
		assertContains(viewModelText, "playbackOriginRecorder.onPlaybackState(")
		assertContains(viewModelText, "playbackOriginRecorder.checkpointIfNeeded(")
		assertContains(recorderText, "private val tracker = PlaybackOriginTracker()")
		assertContains(recorderText, "private const val PlaybackOriginCheckpointIntervalMs")
		assertContains(recorderText, "repository.credit(")
	}

	@Test
	fun radioMediaItemConstructionLivesOutsideAndroidMediaPlayerViewModel() {
		val viewModel = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt")
		val radioFactory = androidSharedSourceFile("AndroidRadioMediaItemFactory.android.kt")
		val viewModelText = viewModel.readText()
		val radioFactoryText = radioFactory.readText()
		val starts = androidSharedSourceFile("AndroidBulkPlaybackCoordinator.android.kt").readText()

		assertTrue(
			viewModel.readLines().size < 1_360,
			"AndroidMediaPlayerViewModel should not own radio dummy-song and Media3 item construction."
		)
		assertContains(starts, "private val radioMediaItemFactory = AndroidRadioMediaItemFactory()")
		assertContains(viewModelText, "private val playbackArtworkResolver = AndroidPlaybackArtworkResolver(")
		assertContains(starts, "val radioItem = radioMediaItemFactory.create(radio)")
		assertContains(radioFactoryText, "internal class AndroidRadioMediaItemFactory")
		assertContains(radioFactoryText, "data class AndroidRadioMediaItem")
		assertContains(radioFactoryText, "DomainExplicitStatus.Unknown")
		assertContains(radioFactoryText, "MediaMetadata.Builder()")
	}

	@Test
	fun playbackAssetPrefetchStateLivesOutsideAndroidMediaPlayerViewModel() {
		val viewModel = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt")
		val prefetcher = androidSharedSourceFile("AndroidPlaybackAssetPrefetcher.android.kt")
		val viewModelText = viewModel.readText()
		val prefetcherText = prefetcher.readText()

		assertFalse(
			viewModelText.contains("private var lastCurrentArtworkPrefetchSongId") ||
				viewModelText.contains("private var lastUpcomingPrefetchSignature"),
			"AndroidMediaPlayerViewModel should not own playback asset prefetch dedupe state."
		)
		assertContains(viewModelText, "private val playbackAssetPrefetcher = AndroidPlaybackAssetPrefetcher(")
		assertContains(viewModelText, "playbackAssetPrefetcher.prefetchCurrentSongArtwork(")
		assertContains(viewModelText, "playbackAssetPrefetcher.prefetchUpcomingPlaybackAssets(")
		assertContains(prefetcherText, "internal class AndroidPlaybackAssetPrefetcher")
		assertContains(prefetcherText, "private var lastCurrentArtworkPrefetchSongId: String? = null")
		assertContains(prefetcherText, "private var lastUpcomingPrefetchSignature: String? = null")
		assertContains(prefetcherText, "musicBrainzArtworkRepository.prefetchArtworkForPlayingSong(song)")
		assertFalse(prefetcherText.contains("DownloadManager"))
		assertFalse(prefetcherText.contains("prefetchPlaybackSongs"))
	}

	@Test
	fun queueAutoFillJobStateLivesOutsideAndroidMediaPlayerViewModel() {
		val viewModel = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt")
		val queueAutoFiller = androidSharedSourceFile("AndroidQueueAutoFiller.android.kt")
		val viewModelText = viewModel.readText()
		val queueAutoFillerText = queueAutoFiller.readText()

		assertFalse(
			viewModelText.contains("private var autoFillQueueJob"),
			"AndroidMediaPlayerViewModel should not own queue auto-fill job state."
		)
		assertContains(viewModelText, "private val queueAutoFiller = AndroidQueueAutoFiller(")
		assertContains(viewModelText, "queueAutoFiller.maybeAutoFillQueue()")
		assertContains(viewModelText, "queueAutoFiller.cancel()")
		assertContains(queueAutoFillerText, "internal class AndroidQueueAutoFiller")
		assertContains(queueAutoFillerText, "private var autoFillQueueJob: Job? = null")
		assertContains(queueAutoFillerText, "fun maybeAutoFillQueue()")
		assertContains(queueAutoFillerText, "fun cancel()")
		assertContains(queueAutoFillerText, "shouldAutoFillQueue(")
	}

	@Test
	fun playbackRecoveryUsesCachedMedia3OrderAndNeverMutatesQueueOrder() {
		val viewModelText = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt").readText()
		val recoveryText = androidSharedSourceFile("AndroidStablePlaybackRecoveryCoordinator.android.kt").readText()

		assertContains(viewModelText, "private val playbackRecovery = AndroidStablePlaybackRecoveryCoordinator(")
		assertContains(viewModelText, "playbackRecovery.handlePlayerError")
		assertContains(viewModelText, "playbackRecovery.handleDownloadSnapshot")
		assertContains(viewModelText, "playbackRecovery.onUserPause()")
		assertContains(viewModelText, "playbackRecovery.onUserResume(")
		assertContains(viewModelText, "playbackRecovery.clear(\"queue-selection\")")
		assertContains(viewModelText, "observeNavidromeAvailability()")
		assertContains(viewModelText, "NavidromeOutageTrigger.RawNetworkLost")
		assertContains(viewModelText, "playbackRecovery.handleServiceRestored")
		assertContains(viewModelText, "notifyFailedDownload = playbackErrorNotifier::notifyFailedDownload")
		assertContains(recoveryText, "refreshCurrentRemoteMediaItem")
		assertContains(recoveryText, "private var pending: PendingPlaybackRecovery?")
		assertContains(recoveryText, "resolveOfflinePlaybackFallback(")
		assertContains(recoveryText, "upcomingIndexes = state.upcomingIndexes")
		assertContains(recoveryText, "OfflinePlaybackFallbackResolution.PlayUpcoming")
		assertContains(recoveryText, "requestServiceProbe()")
		val serviceFallbackBody = recoveryText
			.substringAfter("fun handleServiceUnavailable(")
			.substringBefore("fun handleServiceRestored(")
		assertFalse("prefetchPlaybackSongs" in serviceFallbackBody)
		assertContains(recoveryText, "playbackRecoveryResolution(")
		assertContains(recoveryText, "PlaybackRecoveryResolution.ResumeCurrent")
		assertContains(recoveryText, "setUri(File(localPath).toUri())")
		assertContains(recoveryText, "notifyFailedDownload()")
		assertFalse(viewModelText.contains("AndroidPlaybackDownloadRecoveryCoordinator"))
		assertFalse(viewModelText.contains("moveUiQueueItem"))
		assertFalse(recoveryText.contains("moveMediaItem"))
	}

	@Test
	fun parserFailuresResolveStaleIdsAndRepairTheLogicalQueueInPlace() {
		val viewModelText = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt").readText()
		val recoveryText = androidSharedSourceFile("AndroidStablePlaybackRecoveryCoordinator.android.kt").readText()

		assertContains(viewModelText, "private val staleSongResolver = createStalePlaybackSongResolver(")
		assertContains(viewModelText, "staleSongResolver = staleSongResolver::resolve")
		assertContains(viewModelText, "onQueueSongReplaced = ::replaceQueuedSong")
		assertContains(viewModelText, "private fun replaceQueuedSong(index: Int, replacement: DomainSong)")
		assertContains(viewModelText, "state.withQueueSongReplacement(index, replacement)")
		assertContains(recoveryText, "shouldProbeStalePlaybackSong(")
		assertContains(recoveryText, "StalePlaybackProbeResolution.Replacement")
		assertContains(recoveryText, "staleSongResolver(song)")
		assertContains(recoveryText, "val activeRecovery = pending?.takeIf")
		assertContains(recoveryText, "onQueueSongReplaced(currentIndex, resolution.song)")
		assertContains(recoveryText, "upcomingIndexes = state.upcomingIndexes")
	}

	@Test
	fun playbackDownloadRecoveryUsesExplicitRequestAndTerminalLifecycle() {
		val recoveryText = androidSharedSourceFile("AndroidStablePlaybackRecoveryCoordinator.android.kt").readText()

		assertContains(recoveryText, "downloadManager.requestPlaybackRecoveryDownload(song)")
		assertContains(recoveryText, "PlaybackDownloadRequestResult.Enqueued")
		assertContains(recoveryText, "PlaybackDownloadRequestResult.AlreadyActive")
		assertContains(recoveryText, "PlaybackDownloadRequestResult.AlreadyDownloaded")
		assertContains(recoveryText, "PlaybackDownloadRequestResult.MissingCatalogEntry")
		assertContains(recoveryText, "PlaybackDownloadRequestResult.InactiveSession")
		assertContains(recoveryText, "withActiveDownloadRequest(")
		assertContains(recoveryText, "PlaybackRecoveryDownloadLifecycle.Active")
		assertContains(recoveryText, "PlaybackRecoveryDownloadLifecycle.Rejected")
		assertFalse(recoveryText.contains("downloadManager.prefetchPlaybackSongs"))
	}

	@Test
	fun remoteRecoveryHandsOffToOfflineFallbackAtEveryAsyncBoundary() {
		val viewModelText = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt").readText()
		val recoveryText = androidSharedSourceFile("AndroidStablePlaybackRecoveryCoordinator.android.kt").readText()

		assertContains(viewModelText, "isEffectivelyOnline = { connectivityManager.isOnline.value }")
		assertContains(recoveryText, "private val isEffectivelyOnline: () -> Boolean")
		assertContains(recoveryText, "private fun handOffRemoteRecoveryWhenOffline(")
		assertContains(recoveryText, "currentItem.localConfiguration?.uri?.scheme == \"file\"")

		val playerErrorBody = recoveryText
			.substringAfter("fun handlePlayerError(")
			.substringBefore("private fun beginStaleSongProbe(")
		assertContains(playerErrorBody, "handOffRemoteRecoveryWhenOffline(")
		assertTrue(
			playerErrorBody.indexOf("handOffRemoteRecoveryWhenOffline(") <
				playerErrorBody.indexOf("beginStaleSongProbe("),
			"Offline arbitration must happen before stale-song network work."
		)

		val downloadRecoveryBody = recoveryText
			.substringAfter("private fun beginDownloadRecovery(")
			.substringBefore("private fun resumeCurrentFromLocalFile(")
		assertContains(downloadRecoveryBody, "handOffRemoteRecoveryWhenOffline(")
		assertTrue(
			downloadRecoveryBody.indexOf("handOffRemoteRecoveryWhenOffline(") <
				downloadRecoveryBody.indexOf("downloadManager.requestPlaybackRecoveryDownload(song)"),
			"Connectivity must be rechecked before issuing a recovery download."
		)

		val downloadSnapshotBody = recoveryText
			.substringAfter("fun handleDownloadSnapshot(")
			.substringBefore("fun onUserPause(")
		assertContains(downloadSnapshotBody, "handOffRemoteRecoveryWhenOffline(")
		assertTrue(
			downloadSnapshotBody.indexOf("handOffRemoteRecoveryWhenOffline(") <
				downloadSnapshotBody.indexOf("playbackRecoveryResolution("),
			"Pending queued recovery must hand off before it can resolve to Wait."
		)
	}

	@Test
	fun offlineRecoveryNeverPresentsQueuedDownloadProgress() {
		val viewModelText = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt").readText()
		val progressBody = viewModelText
			.substringAfter("private fun updatePlaybackDownloadProgress()")
			.substringBefore("private fun markPlaybackRecoveryPending()")
		val pendingUiBody = viewModelText
			.substringAfter("private fun markPlaybackRecoveryPending()")
			.substringBefore("private fun clearPlaybackRecoveryUi()")

		assertContains(
			progressBody,
			"playbackRecovery.isWaitingForService || !connectivityManager.isOnline.value"
		)
		assertContains(progressBody, "playbackDownloadProgress = null")
		assertContains(pendingUiBody, "isLoading = !playbackRecovery.isWaitingForService")
	}

	@Test
	fun stalePlaybackRecoveryEmitsBoundedDecisionDiagnostics() {
		val recoveryText = androidSharedSourceFile("AndroidStablePlaybackRecoveryCoordinator.android.kt").readText()
		val diagnosticsText = androidSharedSourceFile("AndroidPlaybackDiagnosticsLogger.android.kt").readText()

		assertContains(recoveryText, "diagnostics.onStaleSongProbeStarted(")
		assertContains(recoveryText, "diagnostics.onStaleSongProbeResult(")
		assertContains(recoveryText, "diagnostics.onStaleSongReplacement(")
		assertContains(recoveryText, "diagnostics.onPlaybackDownloadRequestResult(")
		assertContains(diagnosticsText, "stale-song-probe-started")
		assertContains(diagnosticsText, "stale-song-probe-result")
		assertContains(diagnosticsText, "stale-song-replaced")
		assertContains(diagnosticsText, "playback-download-request-result")
	}

	@Test
	fun bufferingDoesNotOverwriteUserPlaybackIntent() {
		val viewModelText = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt").readText()

		assertContains(viewModelText, "isPaused = !playWhenReady")
		assertContains(viewModelText, "isPaused = !controller.playWhenReady")
		assertFalse(viewModelText.contains("it.copy(isPaused = !isPlaying)"))
		assertFalse(viewModelText.contains("isPaused = !controller.isPlaying"))
	}

	@Test
	fun artworkPagerSettlementsAreOwnedByUserDrags() {
		val pagerText = commonSourceFile(
			"ui/screens/nowPlaying/components/controls/ArtworkPager.kt"
		).readText()

		assertContains(pagerText, "collectIsDraggedAsState")
		assertContains(pagerText, "NowPlayingPagerIntentTracker")
		assertContains(pagerText, "tracker.onUserDragStarted()")
		assertContains(pagerText, "player.selectQueueItem(")
		assertFalse(pagerText.contains("player.playAt(page)"))
		assertFalse(pagerText.contains("player.pause()"))
	}

	@Test
	fun queueSelectionCarriesOneFinalPlaybackIntent() {
		val commonPlayerText = commonSourceFile("shared/MediaPlayer.kt").readText()
		val androidPlayerText = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt").readText()

		assertContains(commonPlayerText, "abstract fun selectQueueItem(")
		assertContains(commonPlayerText, "QueueSelectionOrigin.DirectPlay")
		assertContains(androidPlayerText, "private var pendingQueueSelection: QueueSelectionRequest?")
		assertContains(androidPlayerText, "override fun selectQueueItem(")
		assertContains(androidPlayerText, "player.playWhenReady = request.playWhenReady")
		assertFalse(androidPlayerText.contains("pendingPlayIndex"))
	}

	@Test
	fun bulkPlaybackGeneratesOneQueueBeforeStartingIndexZero() {
		val commonPlayerText = commonSourceFile("shared/MediaPlayer.kt").readText()
		val androidPlayerText = androidSharedSourceFile("AndroidMediaPlayerViewModel.android.kt").readText()
		val bulkPlaybackText = androidSharedSourceFile("AndroidBulkPlaybackCoordinator.android.kt").readText()
		val genreText = commonSourceFile("ui/screens/genre/viewmodels/GenreDetailViewModel.kt").readText()
		val artistText = commonSourceFile("ui/screens/artist/viewmodels/ArtistDetailViewModel.kt").readText()
		val collectionButtonsText =
			commonSourceFile("ui/screens/collection/components/HeadingRowButtons.kt").readText()
		val aurralHubText = commonSourceFile("ui/screens/aurral/AurralHubViewModel.kt").readText()

		assertContains(commonPlayerText, "open fun playAll(")
		assertContains(androidPlayerText, "override fun playAll(")
		assertContains(androidPlayerText, "AndroidBulkPlaybackCoordinator(")
		assertContains(androidPlayerText, "bulkPlaybackCoordinator.playAll(songs, forceShuffle)")
		assertContains(bulkPlaybackText, "collectionPlaybackOrder(")
		assertContains(bulkPlaybackText, "player.setMediaItems(mediaItems, 0, 0L)")
		assertContains(bulkPlaybackText, "connectedController.filterNotNull().first()")
		assertContains(bulkPlaybackText, "PlaybackPreparationCoordinator(scope, feedback)")
		assertContains(bulkPlaybackText, "feedback.awaitSettled()")
		assertContains(androidPlayerText, "bulkPlaybackCoordinator.onPlayerEvents(player)")
		assertContains(androidPlayerText, "bulkPlaybackCoordinator.onControllerReady(this)")
		assertContains(androidPlayerText, "playAll(collection.songs, forceShuffle = true)")
		assertContains(genreText, "player.playAll(state.collection.songs)")
		assertContains(artistText, "player.playAll(songs)")
		assertContains(artistText, "player.playAll(songs, forceShuffle = true)")
		assertContains(collectionButtonsText, "player.playAll(collection.songs)")
		assertTrue(aurralHubText.split("player.playAll(").size - 1 >= 2)
		assertFalse(genreText.contains("player.playAt(0)"))
		assertFalse(artistText.contains("player.playAt(0)"))
		assertFalse(collectionButtonsText.contains("player.playAt(0)"))
		assertFalse(aurralHubText.contains("player.playAt(0)"))

		assertContains(androidPlayerText, "bulkPlaybackCoordinator.playCollection(collection, startSong)")
		val directCollectionBody = bulkPlaybackText
			.substringAfter("fun playCollection(")
			.substringBefore("fun startSongRadio(")
		assertContains(directCollectionBody, "indexOfFirst { it.id == startSong.id }")
		assertContains(directCollectionBody, "player.setMediaItems(items, startIndex, 0L)")
	}
}

private fun androidSharedSourceFile(fileName: String): File =
	listOf(
		File("src/androidMain/kotlin/paige/navic/shared/$fileName"),
		File("composeApp/src/androidMain/kotlin/paige/navic/shared/$fileName")
	).firstOrNull { it.isFile }
		?: error("Could not locate Android shared source file $fileName")

private fun commonSourceFile(relativePath: String): File =
	listOf(
		File("src/commonMain/kotlin/paige/navic/$relativePath"),
		File("composeApp/src/commonMain/kotlin/paige/navic/$relativePath")
	).firstOrNull { it.isFile }
		?: error("Could not locate common source file $relativePath")
