package paige.navic.reader

import paige.navic.util.core.Logger

private const val ReaderCanonicalCoordinateRejectionDetail =
	"Canonical coordinate mapping rejected"

internal object ReaderWhispersyncReducer {
	fun onReadaloudPlaybackState(
		controller: ReaderController,
		playbackState: ReaderReadaloudPlaybackUiState,
		publishOverlayProgress: Boolean = true
	): ReaderControllerStep = ReaderOverlayReducer.onNarrationResumed(
		before = controller.state,
		step = controller.reduceReadaloudPlaybackState(
			playbackState = playbackState,
			publishOverlayProgress = publishOverlayProgress
		)
	)

	fun onPlaybackCommand(
		controller: ReaderController,
		command: ReaderReadaloudPlaybackCommand
	): ReaderControllerStep = controller.reduceWhispersyncPlaybackCommand(command)

	fun loadSidecar(
		controller: ReaderController,
		sidecar: WhispersyncSidecar
	): ReaderControllerStep = controller.reduceLoadWhispersyncSidecar(sidecar)

	fun reportLoadFailure(
		controller: ReaderController,
		message: ReaderWhispersyncStatusMessage,
		detail: String?
	): ReaderControllerStep = controller.reduceWhispersyncLoadFailure(message, detail)

	fun onRawTextProvenanceStatusChanged(
		controller: ReaderController,
		event: ReaderEngineEvent.RawTextProvenanceStatusChanged
	): ReaderControllerStep = controller.reduceRawTextProvenanceStatusChanged(event)

	fun onCanonicalPreflightResult(
		controller: ReaderController,
		event: ReaderEngineEvent.WhispersyncCanonicalPreflightResult
	): ReaderControllerStep = controller.reduceWhispersyncCanonicalPreflightResult(event)

	fun repairMismatch(controller: ReaderController): ReaderControllerStep =
		controller.reduceRepairWhispersyncMismatch()

	fun onVisibleTextRange(
		controller: ReaderController,
		event: ReaderEngineEvent.VisibleTextRange
	): ReaderControllerStep = controller
		.carryCanonicalAdmissionToRedisplayedDestination(event)
		.reduceVisibleTextRange(event)

	fun onTextPoint(
		controller: ReaderController,
		event: ReaderEngineEvent.TextPoint
	): ReaderControllerStep = controller.reduceTextPoint(event)

	fun toggleCueMap(controller: ReaderController): ReaderControllerStep =
		controller.reduceToggleWhispersyncCueMap()

	fun onCueMapRendered(
		controller: ReaderController,
		event: ReaderEngineEvent.WhispersyncCueMapRendered
	): ReaderControllerStep = controller.reduceWhispersyncCueMapRendered(event)

	fun onCueMapSeekRequested(
		controller: ReaderController,
		event: ReaderEngineEvent.WhispersyncCueMapSeekRequested
	): ReaderControllerStep = controller.reduceWhispersyncCueMapSeekRequested(event)

	fun onCueMapHoldOutcome(
		controller: ReaderController,
		event: ReaderEngineEvent.WhispersyncCueMapHoldOutcome
	): ReaderControllerStep = controller.reduceWhispersyncCueMapHoldOutcome(event)

	fun reserveUserNavigation(
		controller: ReaderController,
		requiresPageTurnSettlement: Boolean = true
	): ReaderController = controller.withWhispersyncCausalIntent(
		provenance = ReaderWhispersyncEventProvenance.UserNavigation,
		requiresPageTurnSettlement = requiresPageTurnSettlement
	)

	fun reserveExplicitCueSelection(controller: ReaderController): ReaderController =
		if (
			controller.state.whispersync.playbackIntent == ReaderWhispersyncPlaybackIntent.Enabled &&
			controller.state.whispersync.available
		) {
			controller.withWhispersyncCausalIntent(
				ReaderWhispersyncEventProvenance.ExplicitCueSelection
			)
		} else {
			controller
		}

	fun onRelocated(
		controller: ReaderController,
		event: ReaderEngineEvent.Relocated
	): ReaderControllerStep = controller.reduceWhispersyncRelocated(event)

	fun onDestinationChanged(
		step: ReaderControllerStep,
		destinationReplaced: Boolean
	): ReaderControllerStep = step.replaceWhispersyncCueMapDestination(destinationReplaced)

	fun onPaginationProfileStatusChanged(
		controller: ReaderController,
		event: ReaderEngineEvent.PaginationProfileStatusChanged
	): ReaderControllerStep = controller.copy(
		state = controller.state.copy(paginationProfile = event.profile)
	).replaceWhispersyncCueMapPresentationContext()

	fun onSettingsPresentationCommitted(
		controller: ReaderController,
		event: ReaderEngineEvent.SettingsPresentationCommitted
	): ReaderControllerStep = controller.copy(
		state = controller.state.copy(readerSettingsPresentationSnapshotKey = event.snapshotKey)
	).replaceWhispersyncCueMapPresentationContext()

	fun cancelCueMapHold(
		controller: ReaderController,
		reason: ReaderWhispersyncCueMapHoldOutcome
	): ReaderControllerStep = if (!controller.state.whispersync.cueMap.enabled) {
		ReaderControllerStep(controller)
	} else {
		ReaderControllerStep(
			controller = controller,
			engineCommands = listOf(ReaderEngineCommand.CancelWhispersyncCueMapHold(reason))
		)
	}
}

private fun ReaderControllerStep.replaceWhispersyncCueMapDestination(
	destinationReplaced: Boolean
): ReaderControllerStep {
	val cueMap = controller.state.whispersync.cueMap
	if (!destinationReplaced || !cueMap.enabled) return this
	val revisionDigest = controller.state.whispersync.sidecar?.revisionDigest.orEmpty()
	val nextCueMap = if (revisionDigest.matches(Regex("[0-9a-f]{12}"))) {
		cueMap.replaced(revisionDigest)
	} else {
		cueMap
	}
	return copy(
		controller = controller.copy(
			state = controller.state.copy(
				whispersync = controller.state.whispersync.copy(cueMap = nextCueMap)
			)
		),
		engineCommands = listOf(
			ReaderEngineCommand.CancelWhispersyncCueMapHold(
				ReaderWhispersyncCueMapHoldOutcome.CancelledGenerationReplacement
			)
		) + engineCommands
	)
}

private fun ReaderController.replaceWhispersyncCueMapPresentationContext(): ReaderControllerStep {
	val cueMap = state.whispersync.cueMap
	val revisionDigest = state.whispersync.sidecar?.revisionDigest.orEmpty()
	val nextCueMap = if (cueMap.enabled && revisionDigest.matches(Regex("[0-9a-f]{12}"))) {
		cueMap.replaced(revisionDigest)
	} else {
		cueMap
	}
	val next = copy(
		state = state.copy(
			whispersync = state.whispersync.copy(cueMap = nextCueMap)
		)
	)
	return ReaderControllerStep(
		controller = next,
		engineCommands = listOfNotNull(next.whispersyncCueMapPresentationCommand())
	)
}

private fun ReaderController.reduceReadaloudPlaybackState(
	playbackState: ReaderReadaloudPlaybackUiState,
	publishOverlayProgress: Boolean
): ReaderControllerStep {
	if (!state.supportsReaderEngineCapability(ReaderEngineCapability.MediaOverlay)) {
		return ReaderControllerStep(this)
	}
	val currentWhispersync = state.whispersync
	if (state.shellCoverVisible) {
		val terminal = currentWhispersync.isCanonicalMappingTerminal()
		val stoppedPlaybackState = playbackState.copy(
			isPlaying = false,
			positionMs = 0L
		)
		return ReaderControllerStep(
			controller = copy(
				state = state.copy(
					chrome = state.chrome.onReadaloudPlaybackState(stoppedPlaybackState),
					whispersync = currentWhispersync.copy(
						playbackIntent = ReaderWhispersyncPlaybackIntent.UserStopped,
						transportPhase = if (terminal) {
							ReaderWhispersyncTransportPhase.Failed
						} else {
							ReaderWhispersyncTransportPhase.Unavailable
						},
						playbackStartPending = false,
						stopResetPending = false,
						pendingAudioSeek = null,
						lastEventProvenance = ReaderWhispersyncEventProvenance.AudioProgress
					)
				)
			),
			readaloudPlaybackCommand = ReaderReadaloudPlaybackCommand.StopAndReset
				.takeIf { playbackState.isPlaying }
		)
	}

	val canonicalSidecar = currentWhispersync.sidecar?.takeIf { it.coordinateBasis != null }
	val canonicalDestination = state.destinationCommitIdentity
	val canonicalPlaybackSegment = if (playbackState.isPlaying) {
		playbackState.audioResource
			?.takeIf { it.isNotBlank() }
			?.let { audioResource ->
				currentWhispersync.timeline?.activeSegment(
					audioResource = audioResource,
					positionMs = playbackState.positionMs,
					audioTrackIndex = playbackState.trackIndex
				)
			}
	} else {
		null
	}
	val canonicalProvenanceId = canonicalPlaybackSegment?.rawProvenanceId
		?: currentWhispersync.canonicalPreflight?.request?.provenanceId
	val canonicalAdmitted = canonicalSidecar == null || (
		currentWhispersync.canonicalGenerationState ==
			ReaderWhispersyncCanonicalGenerationState.Open &&
			canonicalDestination != null &&
			currentWhispersync.canonicalPreflightAdmits(
				sidecar = canonicalSidecar,
				destination = canonicalDestination,
				provenanceId = canonicalPlaybackSegment?.rawProvenanceId,
				rawSpineIndex = canonicalPlaybackSegment?.spineIndex
			) &&
			canonicalProvenanceId?.let { provenanceId ->
				state.rawTextProvenanceById[provenanceId]?.status
			} == RawTextProvenanceStatus.Ready
	)
	if (
		canonicalSidecar != null && !canonicalAdmitted && playbackState.isPlaying &&
		currentWhispersync.transportPhase == ReaderWhispersyncTransportPhase.Playing &&
		currentWhispersync.canonicalGenerationState == ReaderWhispersyncCanonicalGenerationState.Open &&
		currentWhispersync.canonicalPreflight?.status == ReaderWhispersyncCanonicalPreflightStatus.Pending
	) {
		// Admitted playback whose page was re-presented (same page redisplayed, new destination
		// identity) re-validates its canonical mapping. That is not a failure: hold the highlight
		// and keep the audio playing until the preflight answers. Ready re-admits on the next
		// progress tick; Rejected pauses through failCanonicalWhispersyncMapping (#24).
		val hasCanonicalOverlay = state.hasCanonicalWhispersyncOverlay()
		return ReaderControllerStep(
			controller = copy(
				state = state.copy(
					chrome = state.chrome.onReadaloudPlaybackState(playbackState),
					whispersync = currentWhispersync.copy(
						sync = currentWhispersync.sync.rejectOverlay(null),
						lastEventProvenance = ReaderWhispersyncEventProvenance.AudioProgress
					),
					activeMediaOverlay = state.activeMediaOverlay.takeUnless { hasCanonicalOverlay },
					activeMediaOverlayAnchorReceipt = state.activeMediaOverlayAnchorReceipt
						.takeUnless { hasCanonicalOverlay },
					audioMetadataLabel = state.audioMetadataLabel.takeUnless { hasCanonicalOverlay }
				)
			),
			engineCommands = listOfNotNull(
				ReaderEngineCommand.ClearMediaOverlay.takeIf { hasCanonicalOverlay }
			)
		)
	}
	if (canonicalSidecar != null && !canonicalAdmitted) {
		val terminal = currentWhispersync.isCanonicalMappingTerminal()
		val hasCanonicalOverlay = state.hasCanonicalWhispersyncOverlay()
		return ReaderControllerStep(
			controller = copy(
				state = state.copy(
					chrome = state.chrome.onReadaloudPlaybackState(
						playbackState.copy(isPlaying = false)
					),
					whispersync = currentWhispersync.copy(
						sync = currentWhispersync.sync.rejectOverlay(null),
						pendingAudioSeek = null,
						transportPhase = if (terminal) {
							ReaderWhispersyncTransportPhase.Failed
						} else {
							ReaderWhispersyncTransportPhase.Preparing
						},
						preparedVisibleTarget = null,
						playbackStartPending = false,
						stopResetPending = false,
						lastEventProvenance = ReaderWhispersyncEventProvenance.AudioProgress
					),
					activeMediaOverlay = state.activeMediaOverlay.takeUnless { hasCanonicalOverlay },
					activeMediaOverlayAnchorReceipt = state.activeMediaOverlayAnchorReceipt
						.takeUnless { hasCanonicalOverlay },
					audioMetadataLabel = state.audioMetadataLabel.takeUnless { hasCanonicalOverlay }
				)
			),
			engineCommands = listOfNotNull(
				ReaderEngineCommand.ClearMediaOverlay.takeIf { hasCanonicalOverlay }
			),
			readaloudPlaybackCommand = ReaderReadaloudPlaybackCommand.Pause
				.takeIf { playbackState.isPlaying }
		)
	}
	if (currentWhispersync.stopResetPending) {
		if (playbackState.isPlaying) {
			return ReaderControllerStep(
				controller = copy(
					state = state.copy(
						chrome = state.chrome.onReadaloudPlaybackState(
							playbackState.copy(isPlaying = false)
						),
						whispersync = currentWhispersync.copy(
							lastEventProvenance = ReaderWhispersyncEventProvenance.AudioProgress
						)
					)
				),
				readaloudPlaybackCommand = ReaderReadaloudPlaybackCommand.StopAndReset
			)
		}
		val resetTarget = currentWhispersync.preparedVisibleTarget?.audioSeekTarget
		return ReaderControllerStep(
			controller = copy(
				state = state.copy(
					chrome = state.chrome.onReadaloudPlaybackState(playbackState),
					whispersync = currentWhispersync.copy(
						stopResetPending = false,
						transportPhase = if (resetTarget == null) {
							ReaderWhispersyncTransportPhase.Unavailable
						} else {
							ReaderWhispersyncTransportPhase.Ready
						},
						status = readerWhispersyncReadyStatus(currentWhispersync.timeline),
						lastEventProvenance = ReaderWhispersyncEventProvenance.AudioProgress
					)
				)
			),
			whispersyncAudioSeekTarget = resetTarget
		)
	}

	val baseSync = if (currentWhispersync.sync.syncEnabled == playbackState.syncEnabled) {
		currentWhispersync.sync
	} else {
		currentWhispersync.sync.setSyncEnabled(playbackState.syncEnabled)
	}
	val navigationPending = currentWhispersync.pendingCausalIntent?.provenance ==
		ReaderWhispersyncEventProvenance.UserNavigation
	// A prepared start waiting for its overlay owns the transport: the player's reports from before
	// that start (the turn's pause, a last in-flight playing tick) are stale and must not cancel it
	// or play the old position (auto page-turn lost its Play on the tablet, v1.6.24).
	val preparedStartPending = currentWhispersync.playbackStartPending &&
		currentWhispersync.pendingAudioSeek != null &&
		currentWhispersync.transportPhase == ReaderWhispersyncTransportPhase.Preparing
	val playbackBlocked =
		currentWhispersync.transportPhase == ReaderWhispersyncTransportPhase.BoundaryPaused ||
			navigationPending || preparedStartPending
	if (playbackState.isPlaying && playbackBlocked) {
		return ReaderControllerStep(
			controller = copy(
				state = state.copy(
					chrome = state.chrome.onReadaloudPlaybackState(
						playbackState.copy(isPlaying = false)
					),
					whispersync = currentWhispersync.copy(
						sync = baseSync,
						transportPhase = if (navigationPending || preparedStartPending) {
							ReaderWhispersyncTransportPhase.Preparing
						} else {
							ReaderWhispersyncTransportPhase.BoundaryPaused
						},
						lastEventProvenance = ReaderWhispersyncEventProvenance.AudioProgress
					)
				)
			),
			readaloudPlaybackCommand = ReaderReadaloudPlaybackCommand.Pause
		)
	}
	val playbackStep = if (!playbackState.isPlaying) {
		when {
			currentWhispersync.transportPhase == ReaderWhispersyncTransportPhase.BoundaryPaused ||
				navigationPending || preparedStartPending -> ReaderWhispersyncPlaybackPositionStep(state = baseSync)
			state.chrome.readaloudPlayback.isPlaying -> baseSync.onAudiobookPlaybackPausedStep(
				audioResource = playbackState.audioResource,
				positionMs = playbackState.positionMs,
				clearPlaybackOverlay = true
			)
			else -> ReaderWhispersyncPlaybackPositionStep(state = baseSync)
		}
	} else {
		playbackState.audioResource
			?.takeIf { it.isNotBlank() }
			?.let { audioResource ->
				baseSync.onAudiobookPlaybackPositionStep(
					timeline = currentWhispersync.timeline,
					audioResource = audioResource,
					audioTrackIndex = playbackState.trackIndex,
					positionMs = playbackState.positionMs,
					playbackSpeed = playbackState.playbackSpeed,
					highlightLeadMs = normalizedReaderWhispersyncHighlightLeadMs(
						state.chrome.settings.whispersyncHighlightLeadMs
					)
				)
			}
	}
	val syncState = playbackStep?.state ?: currentWhispersync.sync
	val command = syncState.engineCommand
		?.takeIf { syncState.engineCommandKey != currentWhispersync.sync.engineCommandKey }
	val overlayFragment = command.overlayFragmentOrNull()
	val visibleRange = currentWhispersync.visibleTextRange
	if (
		publishOverlayProgress &&
		overlayFragment != null &&
		overlayFragment.isOutsideWhispersyncVisibleRange(visibleRange)
	) {
		return pauseAtWhispersyncVisiblePageEnd(
			playbackState, syncState, overlayFragment.label, "outside-visible-range"
		)
	}

	val publishedCommand = command.takeIf {
		publishOverlayProgress ||
			(
				it !is ReaderEngineCommand.ApplyMediaOverlay &&
					it !is ReaderEngineCommand.UpdateMediaOverlayProgress
			)
	}
	val committedSync = if (command != null && publishedCommand == null) currentWhispersync.sync else syncState
	val publishedOverlayFragment = publishedCommand.overlayFragmentOrNull()
	val publishedClearOverlay = publishedCommand == ReaderEngineCommand.ClearMediaOverlay
	val publishedAnchorReceipt = when (publishedCommand) {
		is ReaderEngineCommand.ApplyMediaOverlay,
		ReaderEngineCommand.ClearMediaOverlay -> null
		else -> state.activeMediaOverlayAnchorReceipt
	}
	if (publishedOverlayFragment != null) {
		Logger.i(
			WhispersyncSyncLogTag,
			"Whispersync playback state=overlay-update matched=true active=true " +
				"command=${publishedCommand.whispersyncCommandLogValue()} " +
					"mode=${publishedOverlayFragment.coordinateMode.whispersyncCoordinateModeLogValue()}"
		)
	} else if (publishedClearOverlay) {
		Logger.i(
			WhispersyncSyncLogTag,
			"Whispersync apply overlay source=playback command=clear"
		)
	}
	val nextTransportPhase = when {
		playbackState.isPlaying -> ReaderWhispersyncTransportPhase.Playing
		currentWhispersync.transportPhase == ReaderWhispersyncTransportPhase.BoundaryPaused ->
			ReaderWhispersyncTransportPhase.BoundaryPaused
		currentWhispersync.playbackStartPending || navigationPending ->
			ReaderWhispersyncTransportPhase.Preparing
		currentWhispersync.preparedVisibleTarget != null -> ReaderWhispersyncTransportPhase.Ready
		else -> currentWhispersync.transportPhase
	}
	val observedSourceOrdinal = playbackState.audioResource?.let { audioResource ->
		currentWhispersync.timeline?.activeSegment(
			audioResource = audioResource,
			positionMs = playbackState.positionMs,
			audioTrackIndex = playbackState.trackIndex
		)?.sourceOrdinal
	}
	val revisionDigest = currentWhispersync.sidecar?.revisionDigest.orEmpty()
	val acknowledgedCueMap = currentWhispersync.cueMap.transportAcknowledged(
		sourceOrdinal = observedSourceOrdinal,
		revisionDigest = revisionDigest,
		audioResource = playbackState.audioResource,
		audioTrackIndex = playbackState.trackIndex,
		positionMs = playbackState.positionMs
	)
	val cueMapTransportAcknowledged =
		currentWhispersync.cueMap.transportAcknowledgementPending &&
			!acknowledgedCueMap.transportAcknowledgementPending
	val acknowledgedPreparedTarget = if (cueMapTransportAcknowledged) {
		val timeline = currentWhispersync.timeline
		val segment = currentWhispersync.cueMap.requestedTransport
			?.sourceOrdinal
			?.let { sourceOrdinal -> timeline?.segmentForSourceOrdinal(sourceOrdinal) }
		val target = if (timeline == null || segment == null) {
			null
		} else {
			WhispersyncOverlaySyncAdapter(timeline).readerTargetForSegment(segment)
		}
		val destinationCommitIdentity = state.destinationCommitIdentity
		if (target == null || destinationCommitIdentity == null) {
			null
		} else {
			ReaderWhispersyncPreparedVisibleTarget(
				destinationCommitIdentity = destinationCommitIdentity,
				firstVisibleCue = target.cue,
				audioSeekTarget = target.seekTarget,
				preparationGeneration = currentWhispersync.preparationGeneration + 1L
			)
		}
	} else {
		null
	}
	val nextCueMap = acknowledgedCueMap.audioActive(
		sourceOrdinal = observedSourceOrdinal.takeIf { playbackState.isPlaying },
		revisionDigest = revisionDigest
	)
	return ReaderControllerStep(
		copy(
			state = state.copy(
				chrome = state.chrome.onReadaloudPlaybackState(playbackState),
				whispersync = currentWhispersync.copy(
					sync = committedSync,
					pendingAudioSeek = currentWhispersync.pendingAudioSeek
						?.takeIf { it.overlayRequestId == committedSync.activeOverlayRequestId },
					preparedVisibleTarget =
						acknowledgedPreparedTarget ?: currentWhispersync.preparedVisibleTarget,
					preparationGeneration = acknowledgedPreparedTarget
						?.preparationGeneration ?: currentWhispersync.preparationGeneration,
					playbackIntent = if (playbackState.isPlaying) {
						ReaderWhispersyncPlaybackIntent.Enabled
					} else {
						currentWhispersync.playbackIntent
					},
					transportPhase = nextTransportPhase,
					lastEventProvenance = ReaderWhispersyncEventProvenance.AudioProgress,
					status = when {
						playbackStep?.status != null -> playbackStep.status
						cueMapTransportAcknowledged ->
							readerWhispersyncReadyStatus(currentWhispersync.timeline)
						else -> currentWhispersync.status
					},
					cueMap = nextCueMap
				),
				activeMediaOverlay = publishedCommand.confirmedOverlayOrPrevious(
					state.activeMediaOverlay
				),
				activeMediaOverlayAnchorReceipt = publishedAnchorReceipt,
				audioMetadataLabel = publishedCommand.confirmedOverlayLabelOrPrevious(
					state.audioMetadataLabel
				)
			)
		),
		engineCommands = listOfNotNull(publishedCommand)
	).withWhispersyncCueMapPresentation(previousController = this)
}

private fun ReaderController.reduceWhispersyncPlaybackCommand(
	command: ReaderReadaloudPlaybackCommand
): ReaderControllerStep {
	if (!state.supportsReaderEngineCapability(ReaderEngineCapability.MediaOverlay)) {
		return ReaderControllerStep(this)
	}
	return when (command) {
		ReaderReadaloudPlaybackCommand.Play -> resumeOrBeginWhispersyncPlayback()
		ReaderReadaloudPlaybackCommand.Pause -> pauseWhispersyncPlayback()
		ReaderReadaloudPlaybackCommand.StopAndReset -> stopAndResetWhispersyncPlayback()
		else -> ReaderControllerStep(
			controller = this,
			readaloudPlaybackCommand = command
		)
	}
}

private fun ReaderController.resumeOrBeginWhispersyncPlayback(): ReaderControllerStep {
	val current = state.whispersync
	if (whispersyncPlayBlocker() != null) return ReaderControllerStep(this)
	if (
		current.userPaused &&
		current.userPausedDestinationCommitIdentity == state.destinationCommitIdentity
	) {
		return ReaderControllerStep(
			controller = copy(
				state = state.copy(
					whispersync = current.copy(
						userPaused = false,
						userPausedDestinationCommitIdentity = null
					)
				)
			),
			readaloudPlaybackCommand = ReaderReadaloudPlaybackCommand.Play
		)
	}
	return beginPreparedWhispersyncPlayback()
}

/**
 * Why a Whispersync Play request cannot start right now, or null when it may proceed.
 * The reducer refuses on exactly these conditions; the screen logs the reason so a refused
 * Play is observable instead of silent.
 */
internal fun ReaderController.whispersyncPlayBlocker(): String? {
	val current = state.whispersync
	current.pageHoldReason?.let { reason -> return "page-not-ready-$reason" }
	if (
		current.userPaused &&
		current.userPausedDestinationCommitIdentity == state.destinationCommitIdentity
	) {
		return if (hasCurrentCanonicalAdmission()) null else "user-paused-without-canonical-admission"
	}
	return preparedPlaybackBlocker()
}

/** The conditions under which a prepared visible target may not begin playback (any caller). */
private fun ReaderController.preparedPlaybackBlocker(): String? {
	val current = state.whispersync
	// A finished spread (BoundaryPaused) replays from its first visible word; turning continues.
	val prepared = current.preparedVisibleTarget ?: return "no-prepared-visible-target"
	val preparedSegment = prepared.audioSeekTarget.segment
	if (current.sidecar?.coordinateBasis != null) {
		if (current.canonicalGenerationState != ReaderWhispersyncCanonicalGenerationState.Open) {
			return "canonical-generation-${current.canonicalGenerationState}"
		}
		if (
			!current.canonicalPreflightAdmits(
				sidecar = current.sidecar,
				destination = prepared.destinationCommitIdentity,
				provenanceId = preparedSegment.rawProvenanceId,
				rawSpineIndex = preparedSegment.spineIndex
			)
		) {
			return "canonical-preflight-not-admitted"
		}
		val provenanceStatus = preparedSegment.rawProvenanceId?.let { state.rawTextProvenanceById[it]?.status }
		if (provenanceStatus != RawTextProvenanceStatus.Ready) return "raw-provenance-$provenanceStatus"
	}
	if (state.shellCoverVisible) return "shell-cover-visible"
	if (prepared.destinationCommitIdentity != state.destinationCommitIdentity) return "prepared-destination-stale"
	return null
}

private fun ReaderController.pauseWhispersyncPlayback(): ReaderControllerStep {
	val current = state.whispersync
	return ReaderControllerStep(
		controller = copy(
			state = state.copy(
				whispersync = current.copy(
					userPaused = true,
					userPausedDestinationCommitIdentity = state.destinationCommitIdentity,
					playbackStartPending = false,
					pendingAudioSeek = null
				)
			)
		),
		readaloudPlaybackCommand = ReaderReadaloudPlaybackCommand.Pause
	)
}

internal fun ReaderController.beginPreparedWhispersyncPlayback(): ReaderControllerStep {
	val currentWhispersync = state.whispersync
	if (preparedPlaybackBlocker() != null) return ReaderControllerStep(this)
	val prepared = currentWhispersync.preparedVisibleTarget ?: return ReaderControllerStep(this)
	val enabledSync = currentWhispersync.sync.setSyncEnabled(true)
	val readerStep = enabledSync.followReaderTarget(prepared.readerTarget())
	val requestId = readerStep.state.activeOverlayRequestId
	val alreadyConfirmed = readerStep.state.hasConfirmedOverlay(requestId)
	val command = readerStep.state.engineCommand?.takeIf {
		readerStep.state.engineCommandKey != currentWhispersync.sync.engineCommandKey ||
			(!alreadyConfirmed && it is ReaderEngineCommand.ApplyMediaOverlay)
	}
	if (alreadyConfirmed) {
		return ReaderControllerStep(
			controller = copy(
				state = state.copy(
					whispersync = currentWhispersync.copy(
						sync = readerStep.state,
						pendingAudioSeek = null,
						playbackIntent = ReaderWhispersyncPlaybackIntent.Enabled,
						transportPhase = ReaderWhispersyncTransportPhase.Seeking,
						playbackStartPending = false,
						stopResetPending = false,
						userPaused = false,
						userPausedDestinationCommitIdentity = null,
						status = prepared.seekingStatus()
					)
				)
			),
			whispersyncAudioSeekTarget = prepared.audioSeekTarget,
			readaloudPlaybackCommand = ReaderReadaloudPlaybackCommand.Play
		)
	}
	if (command == null || requestId == null) return ReaderControllerStep(this)
	return ReaderControllerStep(
		controller = copy(
			state = state.copy(
				whispersync = currentWhispersync.copy(
					sync = readerStep.state,
					pendingAudioSeek = ReaderWhispersyncPendingAudioSeek(
						overlayRequestId = requestId,
						target = prepared.audioSeekTarget
					),
					playbackIntent = ReaderWhispersyncPlaybackIntent.Enabled,
					transportPhase = ReaderWhispersyncTransportPhase.Preparing,
					playbackStartPending = true,
					stopResetPending = false,
					userPaused = false,
					userPausedDestinationCommitIdentity = null,
					status = prepared.seekingStatus()
				),
				activeMediaOverlay = null,
				activeMediaOverlayAnchorReceipt = null,
				audioMetadataLabel = null
			)
		),
		engineCommands = listOf(command)
	)
}

private fun ReaderController.stopAndResetWhispersyncPlayback(): ReaderControllerStep {
	val currentWhispersync = state.whispersync
	return ReaderControllerStep(
		controller = copy(
			state = state.copy(
				whispersync = currentWhispersync.copy(
					sync = currentWhispersync.sync.rejectOverlay(null),
					pendingAudioSeek = null,
					playbackIntent = ReaderWhispersyncPlaybackIntent.UserStopped,
					transportPhase = if (currentWhispersync.isCanonicalMappingTerminal()) {
						ReaderWhispersyncTransportPhase.Failed
					} else {
						ReaderWhispersyncTransportPhase.Preparing
					},
					playbackStartPending = false,
					stopResetPending = !currentWhispersync.isCanonicalMappingTerminal(),
					userPaused = false,
					userPausedDestinationCommitIdentity = null,
					pendingCausalIntent = null,
					status = if (currentWhispersync.isCanonicalMappingTerminal()) {
						currentWhispersync.status
					} else {
						readerWhispersyncReadyStatus(currentWhispersync.timeline)
					}
				),
				activeMediaOverlay = null,
				activeMediaOverlayAnchorReceipt = null,
				audioMetadataLabel = null
			)
		),
		engineCommands = listOf(ReaderEngineCommand.ClearMediaOverlay),
		readaloudPlaybackCommand = ReaderReadaloudPlaybackCommand.StopAndReset
	)
}

private fun ReaderController.reduceLoadWhispersyncSidecar(
	sidecar: WhispersyncSidecar
): ReaderControllerStep {
	if (!state.supportsReaderEngineCapability(ReaderEngineCapability.MediaOverlay)) {
		return ReaderControllerStep(this)
	}
	val currentWhispersync = state.whispersync
	val visibleRange = currentWhispersync.visibleTextRange
	val canonical = sidecar.coordinateBasis != null
	val nextGeneration = currentWhispersync.preparationGeneration + 1L
	val prepared = if (canonical) {
		null
	} else {
		state.destinationCommitIdentity?.let { destinationCommitIdentity ->
			visibleRange
				?.takeIf { it.destinationCommitIdentity == destinationCommitIdentity }
				?.preparedTarget(
					timeline = sidecar.timeline,
					destinationCommitIdentity = destinationCommitIdentity,
					preparationGeneration = nextGeneration
				)
		}
	}
	val nextCueMap = if (
		currentWhispersync.cueMap.presentationGeneration > 0L &&
		currentWhispersync.sidecar?.revisionDigest != sidecar.revisionDigest &&
		sidecar.revisionDigest.matches(Regex("[0-9a-f]{12}"))
	) {
		currentWhispersync.cueMap.replaced(sidecar.revisionDigest)
	} else {
		currentWhispersync.cueMap
	}
	val nextWhispersync = currentWhispersync.copy(
		sidecar = sidecar,
		visibleTextRange = visibleRange,
		pendingAudioSeek = null,
		status = readerWhispersyncReadyStatus(sidecar.timeline),
		transportPhase = if (prepared == null) {
			ReaderWhispersyncTransportPhase.Preparing
		} else {
			ReaderWhispersyncTransportPhase.Ready
		},
		preparedVisibleTarget = prepared,
		preparationGeneration = if (prepared == null) {
			currentWhispersync.preparationGeneration
		} else {
			nextGeneration
		},
		canonicalPreflight = null,
		canonicalGenerationState = ReaderWhispersyncCanonicalGenerationState.Open,
		canonicalTerminalRejectedProvenanceIds = emptySet(),
		canonicalRetryHasFreshRawRange = false,
		canonicalRecoveryRequiresFreshVisibleRange = false,
		lastEventProvenance = ReaderWhispersyncEventProvenance.PresentationMaintenance,
		cueMap = nextCueMap
	)
	val loaded = copy(state = state.copy(whispersync = nextWhispersync))
	val step = if (canonical) {
		loaded.beginCanonicalPreflightIfPossible()
	} else {
		ReaderControllerStep(loaded)
	}
	return step.withWhispersyncCueMapPresentation(previousController = this)
}

private fun ReaderController.reduceRawTextProvenanceStatusChanged(
	event: ReaderEngineEvent.RawTextProvenanceStatusChanged
): ReaderControllerStep {
	val previousProvenance = state.rawTextProvenanceById[event.provenanceId]
		?: return ReaderControllerStep(this)
	val updated = copy(
		state = state.copy(
			rawTextProvenanceById = state.rawTextProvenanceById + (
				event.provenanceId to RawTextProvenanceState(event.status, event.reason)
			)
		)
	)
	val sidecar = updated.state.whispersync.sidecar ?: return ReaderControllerStep(updated)
	val referenced = sidecar.referencedRawTextProvenanceDescriptors().any { descriptor ->
		descriptor.id == event.provenanceId
	}
	if (!referenced) return ReaderControllerStep(updated)
	return when (event.status) {
		RawTextProvenanceStatus.Rejected -> {
			if (
				previousProvenance.status == RawTextProvenanceStatus.Rejected &&
					updated.state.whispersync.isCanonicalMappingTerminal()
			) {
				ReaderControllerStep(updated)
			} else {
				updated.failCanonicalWhispersyncMapping(event.provenanceId)
			}
		}
		RawTextProvenanceStatus.Ready -> {
			val current = updated.state.whispersync
			val ready = updated.copy(
				state = updated.state.copy(
					whispersync = current.copy(
						canonicalTerminalRejectedProvenanceIds =
							current.canonicalTerminalRejectedProvenanceIds - event.provenanceId
					)
				)
			)
			when (current.canonicalGenerationState) {
				ReaderWhispersyncCanonicalGenerationState.Open ->
					ready.beginCanonicalPreflightIfPossible()
				ReaderWhispersyncCanonicalGenerationState.Terminal -> ReaderControllerStep(ready)
				ReaderWhispersyncCanonicalGenerationState.RetryArmed -> {
					if (
						ready.state.whispersync.canonicalTerminalRejectedProvenanceIds.isEmpty()
					) {
						ReaderControllerStep(
							controller = ready,
							engineCommands = listOf(
								ReaderEngineCommand.RequestVisibleTextRange("canonical-coordinate-retry")
							)
						)
					} else {
						ReaderControllerStep(ready)
					}
				}
			}
		}
		RawTextProvenanceStatus.Pending -> ReaderControllerStep(updated)
	}
}

private fun ReaderController.reduceWhispersyncCanonicalPreflightResult(
	event: ReaderEngineEvent.WhispersyncCanonicalPreflightResult
): ReaderControllerStep {
	val current = state.whispersync
	val preflight = current.canonicalPreflight
	val request = preflight?.request
	Logger.i(
		WhispersyncSyncLogTag,
		"Whispersync canonical preflight result status=${event.status} reason=${event.reason} " +
			"tracked=${preflight?.status} generationMatches=${event.validationGeneration == request?.validationGeneration} " +
			"requestDestinationMatches=${event.destinationCommitIdentity == request?.destinationCommitIdentity} " +
			"stateDestinationMatches=${event.destinationCommitIdentity == state.destinationCommitIdentity} " +
			"provenanceMatches=${event.provenanceId == request?.provenanceId && event.rawSpineIndex == request?.rawSpineIndex} " +
			"provenanceReady=${request?.let { state.rawTextProvenanceById[it.provenanceId]?.status } == RawTextProvenanceStatus.Ready}"
	)
	if (preflight == null || request == null) return ReaderControllerStep(this)
	if (
		preflight.status != ReaderWhispersyncCanonicalPreflightStatus.Pending ||
		event.revisionDigest != request.revisionDigest ||
		event.validationGeneration != request.validationGeneration ||
		event.destinationCommitIdentity != request.destinationCommitIdentity ||
		event.destinationCommitIdentity != state.destinationCommitIdentity ||
		event.provenanceId != request.provenanceId ||
		event.rawSpineIndex != request.rawSpineIndex ||
		state.rawTextProvenanceById[request.provenanceId]?.status != RawTextProvenanceStatus.Ready
	) {
		return ReaderControllerStep(this)
	}
	if (event.status == ReaderWhispersyncCanonicalPreflightStatus.Rejected) {
		val rejected = copy(
			state = state.copy(
				whispersync = current.copy(
					canonicalPreflight = preflight.copy(
						status = ReaderWhispersyncCanonicalPreflightStatus.Rejected
					)
				)
			)
		)
		return rejected.failCanonicalWhispersyncMapping()
	}
	if (event.status != ReaderWhispersyncCanonicalPreflightStatus.Ready || event.reason != null) {
		return ReaderControllerStep(this)
	}

	val recovering = current.canonicalGenerationState ==
		ReaderWhispersyncCanonicalGenerationState.RetryArmed
	val descriptor = current.sidecar?.referencedRawTextProvenanceDescriptors()
		?.singleOrNull { candidate ->
			candidate.id == request.provenanceId &&
				candidate.spineIndex == request.rawSpineIndex
		}
	val visibleRange = current.visibleTextRange
		?.takeIf { range ->
			range.matchesCanonicalPreflight(request) &&
				(!recovering || descriptor?.let { proof ->
					range.matchesCanonicalDescriptor(proof, request.destinationCommitIdentity)
				} == true)
		}
	val nextGeneration = current.preparationGeneration + 1L
	val prepared = visibleRange?.preparedTarget(
		timeline = current.timeline,
		destinationCommitIdentity = request.destinationCommitIdentity,
		preparationGeneration = nextGeneration
	)
	if (
		recovering &&
			(
				!current.canonicalRetryHasFreshRawRange ||
					current.canonicalTerminalRejectedProvenanceIds.isNotEmpty() ||
					prepared == null
			)
	) {
		return ReaderControllerStep(this)
	}
	val observedNavigation = current.pendingCausalIntent?.takeIf {
		prepared != null && it.rangeObserved &&
			it.destinationCommitIdentity == request.destinationCommitIdentity
	}
	val resumeObservedNavigation = observedNavigation != null &&
		current.playbackIntent == ReaderWhispersyncPlaybackIntent.Enabled &&
		!current.userPaused
	val next = copy(
		state = state.copy(
			whispersync = current.copy(
				pendingCausalIntent = current.pendingCausalIntent.takeUnless { observedNavigation != null },
				canonicalPreflight = preflight.copy(
					status = ReaderWhispersyncCanonicalPreflightStatus.Ready
				),
				canonicalGenerationState = if (recovering) {
					ReaderWhispersyncCanonicalGenerationState.Open
				} else {
					current.canonicalGenerationState
				},
				canonicalRetryHasFreshRawRange = false,
				canonicalRecoveryRequiresFreshVisibleRange = false,
				preparedVisibleTarget = prepared,
				preparationGeneration = if (prepared == null) {
					current.preparationGeneration
				} else {
					nextGeneration
				},
				transportPhase = if (prepared == null || resumeObservedNavigation) {
					ReaderWhispersyncTransportPhase.Preparing
				} else {
					ReaderWhispersyncTransportPhase.Ready
				},
				status = if (prepared == null) current.status else readerWhispersyncReadyStatus(current.timeline),
				lastEventProvenance = if (observedNavigation != null) {
					ReaderWhispersyncEventProvenance.UserNavigation
				} else {
					ReaderWhispersyncEventProvenance.PresentationMaintenance
				}
			)
		)
	)
	if (resumeObservedNavigation) {
		return next.beginPreparedWhispersyncPlayback()
			.withWhispersyncCueMapPresentation(previousController = this)
	}
	return ReaderControllerStep(
		controller = next,
		engineCommands = listOfNotNull(
			ReaderEngineCommand.RequestVisibleTextRange("canonical-coordinate-preflight-ready")
				.takeIf { prepared == null }
		)
	).withWhispersyncCueMapPresentation(previousController = this)
}

private fun ReaderController.beginCanonicalPreflightIfPossible(): ReaderControllerStep {
	val current = state.whispersync
	if (current.canonicalGenerationState == ReaderWhispersyncCanonicalGenerationState.Terminal) {
		return ReaderControllerStep(this)
	}
	if (
		current.canonicalGenerationState == ReaderWhispersyncCanonicalGenerationState.RetryArmed &&
			(
				!current.canonicalRetryHasFreshRawRange ||
					current.canonicalTerminalRejectedProvenanceIds.isNotEmpty()
			)
	) {
		return ReaderControllerStep(this)
	}
	val nextGeneration = current.canonicalPreflightGeneration + 1L
	val request = canonicalPreflightRequest(nextGeneration) ?: return ReaderControllerStep(this)
	val existing = current.canonicalPreflight
	if (
		existing != null &&
		existing.request.copy(validationGeneration = request.validationGeneration) == request &&
		existing.status != ReaderWhispersyncCanonicalPreflightStatus.Rejected
	) {
		return ReaderControllerStep(this)
	}
	val next = copy(
		state = state.copy(
			whispersync = current.copy(
				pendingAudioSeek = null,
				preparedVisibleTarget = null,
				playbackStartPending = false,
				transportPhase = when {
					current.isCanonicalMappingTerminal() -> ReaderWhispersyncTransportPhase.Failed
					// Re-validation under admitted, playing audio keeps playing (#24).
					current.transportPhase == ReaderWhispersyncTransportPhase.Playing ->
						ReaderWhispersyncTransportPhase.Playing
					else -> ReaderWhispersyncTransportPhase.Preparing
				},
				canonicalPreflightGeneration = nextGeneration,
				canonicalPreflight = ReaderWhispersyncCanonicalPreflightState(
					request = request,
					status = ReaderWhispersyncCanonicalPreflightStatus.Pending
				)
			)
		)
	)
	return ReaderControllerStep(
		controller = next,
		engineCommands = listOf(ReaderEngineCommand.ValidateWhispersyncCanonicalCues(request))
	).withWhispersyncCueMapPresentation(previousController = this)
}

private fun ReaderController.canonicalPreflightRequest(
	validationGeneration: Long
): ReaderWhispersyncCanonicalPreflightRequest? {
	val current = state.whispersync
	val sidecar = current.sidecar?.takeIf { it.coordinateBasis != null } ?: return null
	val destination = state.destinationCommitIdentity ?: return null
	val visibleRange = current.visibleTextRange
		?.takeIf { it.destinationCommitIdentity == destination }
		?: return null
	val normalizedVisibleHref = normalizedMediaOverlayResource(visibleRange.textHref)
	val descriptors = sidecar.referencedRawTextProvenanceDescriptors()
	val descriptor = descriptors.singleOrNull { candidate ->
		val hrefMatches = normalizedMediaOverlayResource(candidate.href) == normalizedVisibleHref
		if (visibleRange.rawProvenanceId != null || visibleRange.rawSpineIndex != null) {
			hrefMatches && candidate.id == visibleRange.rawProvenanceId &&
				candidate.spineIndex == visibleRange.rawSpineIndex
		} else {
			hrefMatches
		}
	} ?: return null
	if (
		current.canonicalGenerationState == ReaderWhispersyncCanonicalGenerationState.RetryArmed &&
			(
				!current.canonicalRetryHasFreshRawRange ||
					!visibleRange.matchesCanonicalDescriptor(descriptor, destination)
			)
	) return null
	if (state.rawTextProvenanceById[descriptor.id]?.status != RawTextProvenanceStatus.Ready) return null
	val cues = sidecar.timeline.segments
		.filter { segment ->
			segment.rawProvenanceId == descriptor.id &&
				segment.spineIndex == descriptor.spineIndex &&
				normalizedMediaOverlayResource(segment.textHref) ==
					normalizedMediaOverlayResource(descriptor.href)
		}
		.mapNotNull { segment ->
			val sourceOrdinal = segment.sourceOrdinal.takeIf { it >= 0 } ?: return@mapNotNull null
			val textStart = segment.textStart ?: return@mapNotNull null
			val textEnd = segment.textEnd ?: return@mapNotNull null
			ReaderWhispersyncCueMapCue(
				sourceOrdinal = sourceOrdinal,
				textHref = segment.textHref,
				textStart = textStart,
				textEnd = textEnd,
				ebookText = segment.ebookText,
				coordinateMode = ReaderOverlayCoordinateMode.WordSyncV1ExtractedUtf8,
				rawProvenanceId = descriptor.id,
				rawSpineIndex = descriptor.spineIndex,
				rawByteStart = textStart,
				rawByteEnd = textEnd
			)
		}
	if (cues.isEmpty()) return null
	return ReaderWhispersyncCanonicalPreflightRequest(
		revisionDigest = sidecar.revisionDigest,
		validationGeneration = validationGeneration,
		destinationCommitIdentity = destination,
		provenanceId = descriptor.id,
		rawSpineIndex = descriptor.spineIndex,
		cues = cues
	)
}

private fun ReaderController.failCanonicalWhispersyncMapping(
	rejectedProvenanceId: String? = null
): ReaderControllerStep {
	val current = state.whispersync
	val sidecar = current.sidecar?.takeIf { it.coordinateBasis != null }
		?: return ReaderControllerStep(this)
	val failedCueMap = if (sidecar.revisionDigest.matches(Regex("[0-9a-f]{12}"))) {
		current.cueMap.replaced(sidecar.revisionDigest, force = true)
	} else {
		current.cueMap
	}
	val hasCanonicalOverlay = state.hasCanonicalWhispersyncOverlay()
	val playbackActive = state.chrome.readaloudPlayback.isPlaying
	val failed = copy(
		state = state.copy(
			chrome = if (playbackActive) {
				state.chrome.copy(
					readaloudPlayback = state.chrome.readaloudPlayback.copy(isPlaying = false)
				)
			} else {
				state.chrome
			},
			whispersync = current.copy(
				sync = current.sync.rejectOverlay(null),
				pendingAudioSeek = null,
				transportPhase = ReaderWhispersyncTransportPhase.Failed,
				preparedVisibleTarget = null,
				playbackStartPending = false,
				stopResetPending = false,
				canonicalPreflight = current.canonicalPreflight?.copy(
					status = ReaderWhispersyncCanonicalPreflightStatus.Rejected
				),
				canonicalGenerationState = ReaderWhispersyncCanonicalGenerationState.Terminal,
				canonicalTerminalRejectedProvenanceIds =
					current.canonicalTerminalRejectedProvenanceIds + listOfNotNull(rejectedProvenanceId),
				canonicalRetryHasFreshRawRange = false,
				canonicalRecoveryRequiresFreshVisibleRange = true,
				lastEventProvenance = ReaderWhispersyncEventProvenance.PresentationMaintenance,
				status = ReaderWhispersyncStatus(
					kind = ReaderWhispersyncStatusKind.Mismatch,
					message = ReaderWhispersyncStatusMessage.Mismatch,
					detail = ReaderCanonicalCoordinateRejectionDetail
				),
				cueMap = failedCueMap
			),
			activeMediaOverlay = state.activeMediaOverlay.takeUnless { hasCanonicalOverlay },
			activeMediaOverlayAnchorReceipt = state.activeMediaOverlayAnchorReceipt
				.takeUnless { hasCanonicalOverlay },
			audioMetadataLabel = state.audioMetadataLabel.takeUnless { hasCanonicalOverlay }
		)
	)
	return ReaderControllerStep(
		controller = failed,
		engineCommands = listOfNotNull(
			ReaderEngineCommand.ClearMediaOverlay.takeIf { hasCanonicalOverlay },
			failed.whispersyncCueMapPresentationCommand()
		),
		readaloudPlaybackCommand = ReaderReadaloudPlaybackCommand.Pause.takeIf { playbackActive }
	)
}

internal fun ReaderController.hasCurrentCanonicalAdmission(): Boolean {
	val current = state.whispersync
	val sidecar = current.sidecar?.takeIf { it.coordinateBasis != null } ?: return true
	if (current.canonicalGenerationState != ReaderWhispersyncCanonicalGenerationState.Open) return false
	val destination = state.destinationCommitIdentity ?: return false
	val preflight = current.canonicalPreflight
		?.takeIf { it.status == ReaderWhispersyncCanonicalPreflightStatus.Ready }
		?: return false
	val request = preflight.request
	val descriptor = sidecar.referencedRawTextProvenanceDescriptors().singleOrNull { candidate ->
		candidate.id == request.provenanceId && candidate.spineIndex == request.rawSpineIndex
	} ?: return false
	return current.canonicalPreflightAdmits(
		sidecar = sidecar,
		destination = destination,
		provenanceId = descriptor.id,
		rawSpineIndex = descriptor.spineIndex
	) &&
		state.rawTextProvenanceById[descriptor.id]?.status == RawTextProvenanceStatus.Ready &&
		current.visibleTextRange?.matchesCanonicalDescriptor(descriptor, destination) == true
}

private fun ReaderWhispersyncSessionState.isCanonicalMappingTerminal(): Boolean =
	sidecar?.coordinateBasis != null &&
		canonicalGenerationState != ReaderWhispersyncCanonicalGenerationState.Open

private fun ReaderControllerState.hasCanonicalWhispersyncOverlay(): Boolean =
	activeMediaOverlay?.coordinateMode == ReaderOverlayCoordinateMode.WordSyncV1ExtractedUtf8 ||
		whispersync.sync.engineCommand.overlayFragmentOrNull()?.coordinateMode ==
			ReaderOverlayCoordinateMode.WordSyncV1ExtractedUtf8 ||
		whispersync.sync.activeCueKey != null

private fun ReaderWhispersyncVisibleTextRange.matchesCanonicalDescriptor(
	descriptor: ReaderRawTextProvenanceDescriptor,
	destination: ReaderDestinationCommitIdentity
): Boolean =
	destinationCommitIdentity == destination &&
		normalizedMediaOverlayResource(textHref) ==
			normalizedMediaOverlayResource(descriptor.href) &&
		rawProvenanceId == descriptor.id &&
		rawSpineIndex == descriptor.spineIndex &&
		rawByteStart?.let { it >= 0 } == true &&
		rawByteEnd?.let { end ->
			end > requireNotNull(rawByteStart) && end <= descriptor.byteLength
		} == true

private fun ReaderWhispersyncVisibleTextRange.matchesCanonicalPreflight(
	request: ReaderWhispersyncCanonicalPreflightRequest
): Boolean =
	destinationCommitIdentity == request.destinationCommitIdentity &&
		rawProvenanceId == request.provenanceId &&
		rawSpineIndex == request.rawSpineIndex &&
		rawByteStart?.let { it >= 0 } == true &&
		rawByteEnd?.let { end -> end > requireNotNull(rawByteStart) } == true

private fun ReaderController.reduceWhispersyncLoadFailure(
	message: ReaderWhispersyncStatusMessage,
	detail: String? = null
): ReaderControllerStep {
	if (!state.supportsReaderEngineCapability(ReaderEngineCapability.MediaOverlay)) {
		return ReaderControllerStep(this)
	}
	if (state.whispersync.isCanonicalMappingTerminal()) return ReaderControllerStep(this)
	return ReaderControllerStep(
		copy(
			state = state.copy(
				whispersync = state.whispersync.copy(
					transportPhase = ReaderWhispersyncTransportPhase.Failed,
					status = ReaderWhispersyncStatus(
						kind = ReaderWhispersyncStatusKind.LoadFailed,
						message = message,
						detail = detail?.trim()?.takeIf { it.isNotEmpty() }
					)
				)
			)
		)
	)
}

private fun ReaderController.reduceRepairWhispersyncMismatch(): ReaderControllerStep {
	if (!state.supportsReaderEngineCapability(ReaderEngineCapability.MediaOverlay)) {
		return ReaderControllerStep(this)
	}
	if (state.shellCoverVisible) return ReaderControllerStep(this)
	val currentWhispersync = state.whispersync
	if (!currentWhispersync.status.repairable) return ReaderControllerStep(this)
	val canonicalSidecar = currentWhispersync.sidecar?.takeIf {
		it.coordinateBasis != null &&
			currentWhispersync.status.detail == ReaderCanonicalCoordinateRejectionDetail
	}
	if (canonicalSidecar != null) {
		val rejectedIds = currentWhispersync.canonicalTerminalRejectedProvenanceIds +
			canonicalSidecar.referencedRawTextProvenanceDescriptors()
				.filter { descriptor ->
					state.rawTextProvenanceById[descriptor.id]?.status ==
						RawTextProvenanceStatus.Rejected
				}
				.map(ReaderRawTextProvenanceDescriptor::id)
		var retryController = copy(
			state = state.copy(
				whispersync = currentWhispersync.copy(
					canonicalPreflight = null,
					canonicalGenerationState =
						ReaderWhispersyncCanonicalGenerationState.RetryArmed,
					canonicalTerminalRejectedProvenanceIds = rejectedIds,
					canonicalRetryHasFreshRawRange = false,
					canonicalRecoveryRequiresFreshVisibleRange = true,
					transportPhase = ReaderWhispersyncTransportPhase.Failed
				)
			)
		)
		val retryCommands = mutableListOf<ReaderEngineCommand>()
		canonicalSidecar.referencedRawTextProvenanceDescriptors()
			.filter { descriptor -> descriptor.id in rejectedIds }
			.forEach { descriptor ->
				val install = retryController.installRawTextProvenance(
					descriptor = descriptor,
					forceDispatch = true
				)
				retryController = install.controller
				retryCommands += install.engineCommands
			}
		return ReaderControllerStep(
			controller = retryController,
			engineCommands = retryCommands +
				ReaderEngineCommand.RequestVisibleTextRange("canonical-coordinate-retry")
		)
	}
	val destinationCommitIdentity = state.destinationCommitIdentity ?: return ReaderControllerStep(this)
	val visibleRange = currentWhispersync.visibleTextRange
		?.takeIf { it.destinationCommitIdentity == destinationCommitIdentity }
		?: return ReaderControllerStep(this)
	val target = readerWhispersyncVisibleTarget(
		timeline = currentWhispersync.timeline,
		textHref = visibleRange.textHref,
		visibleStart = visibleRange.visibleStart,
		visibleEnd = visibleRange.visibleEnd,
		rawProvenanceId = visibleRange.rawProvenanceId,
		rawSpineIndex = visibleRange.rawSpineIndex,
		rawByteStart = visibleRange.rawByteStart,
		rawByteEnd = visibleRange.rawByteEnd
	) ?: return ReaderControllerStep(this)
	val syncStep = currentWhispersync.sync
		.rejectOverlay(null)
		.followReaderTarget(target)
	val command = syncStep.state.engineCommand
		?.takeIf { syncStep.state.engineCommandKey != currentWhispersync.sync.engineCommandKey }
	val nextGeneration = currentWhispersync.preparationGeneration + 1L
	val prepared = ReaderWhispersyncPreparedVisibleTarget(
		destinationCommitIdentity = destinationCommitIdentity,
		firstVisibleCue = target.cue,
		audioSeekTarget = target.seekTarget,
		preparationGeneration = nextGeneration
	)
	return ReaderControllerStep(
		controller = copy(
			state = state.copy(
				whispersync = currentWhispersync.copy(
					sync = syncStep.state,
					pendingAudioSeek = null,
					preparedVisibleTarget = prepared,
					preparationGeneration = nextGeneration,
					transportPhase = ReaderWhispersyncTransportPhase.Ready,
					lastEventProvenance = ReaderWhispersyncEventProvenance.PresentationMaintenance,
					status = readerWhispersyncReadyStatus(currentWhispersync.timeline)
				),
				activeMediaOverlay = command.confirmedOverlayOrPrevious(state.activeMediaOverlay),
				activeMediaOverlayAnchorReceipt = null,
				audioMetadataLabel = command.confirmedOverlayLabelOrPrevious(state.audioMetadataLabel)
			)
		),
		engineCommands = listOfNotNull(command)
	)
}

// A committed navigation can be followed by a settle relocation in the same session (a TOC jump
// commits twice). The newer commit is the navigation's real landing, so the intent follows it instead
// of waiting forever for a range of the superseded commit.
private fun ReaderWhispersyncCausalIntent.followingSupersedingCommit(
	current: ReaderDestinationCommitIdentity?
): ReaderWhispersyncCausalIntent {
	val bound = destinationCommitIdentity ?: return this
	if (
		provenance != ReaderWhispersyncEventProvenance.UserNavigation ||
		!destinationCommitted ||
		current == null ||
		current.foliateSessionId != bound.foliateSessionId ||
		current.commitSequence <= bound.commitSequence
	) {
		return this
	}
	return copy(destinationCommitIdentity = current, rangeObserved = true)
}

private fun ReaderEngineEvent.VisibleTextRange.toWhispersyncVisibleTextRange() =
	ReaderWhispersyncVisibleTextRange(
		textHref = textHref,
		visibleStart = visibleStart,
		visibleEnd = visibleEnd,
		rangeCfi = rangeCfi,
		source = source,
		rawProvenanceId = rawProvenanceId,
		rawSpineIndex = rawSpineIndex,
		rawByteStart = rawByteStart,
		rawByteEnd = rawByteEnd,
		causalSequence = causalSequence,
		destinationCommitIdentity = destinationCommitIdentity
	)

/**
 * The canonical preflight validates the whole spine's cues against the Foliate session's
 * document; it does not depend on which page of that spine is visible. A new commit of the same
 * session and spine (the live page re-presented to restore its authority, or a turn within the
 * spine) therefore keeps an accepted admission instead of clearing the highlight to re-validate
 * it. Re-validating there re-presented the page again and looped (#24). A new session, another
 * spine, a changed descriptor or a non-Ready preflight still re-validates.
 */
private fun ReaderController.carryCanonicalAdmissionToRedisplayedDestination(
	event: ReaderEngineEvent.VisibleTextRange
): ReaderController {
	val current = state.whispersync
	val existing = current.canonicalPreflight
		?.takeIf { it.status == ReaderWhispersyncCanonicalPreflightStatus.Ready }
		?: return this
	val destination = state.destinationCommitIdentity ?: return this
	val admitted = existing.request.destinationCommitIdentity
	if (
		state.shellCoverVisible ||
		current.canonicalGenerationState != ReaderWhispersyncCanonicalGenerationState.Open ||
		event.destinationCommitIdentity != destination ||
		admitted == destination ||
		admitted.foliateSessionId != destination.foliateSessionId
	) {
		return this
	}
	val request = copy(
		state = state.copy(
			whispersync = current.copy(visibleTextRange = event.toWhispersyncVisibleTextRange())
		)
	).canonicalPreflightRequest(existing.request.validationGeneration) ?: return this
	if (request.copy(destinationCommitIdentity = admitted) != existing.request) return this
	return copy(
		state = state.copy(
			whispersync = current.copy(canonicalPreflight = existing.copy(request = request))
		)
	)
}

private fun ReaderController.reduceVisibleTextRange(
	event: ReaderEngineEvent.VisibleTextRange
): ReaderControllerStep {
	val visibleRange = event.toWhispersyncVisibleTextRange()
	val currentWhispersync = state.whispersync
	if (state.shellCoverVisible) {
		val shouldClearOverlay =
			currentWhispersync.sync.activeOverlayRequestId != null || state.activeMediaOverlay != null
		return ReaderControllerStep(
			controller = copy(
				state = state.copy(
					whispersync = currentWhispersync.copy(
						sync = currentWhispersync.sync.rejectOverlay(null),
						visibleTextRange = visibleRange,
						pendingAudioSeek = null,
						preparedVisibleTarget = null,
						transportPhase = if (currentWhispersync.isCanonicalMappingTerminal()) {
							ReaderWhispersyncTransportPhase.Failed
						} else {
							ReaderWhispersyncTransportPhase.Unavailable
						},
						lastEventProvenance = ReaderWhispersyncEventProvenance.PresentationMaintenance,
						status = if (currentWhispersync.isCanonicalMappingTerminal()) {
							currentWhispersync.status
						} else {
							readerWhispersyncReadyStatus(currentWhispersync.timeline)
						}
					),
					activeMediaOverlay = null,
					activeMediaOverlayAnchorReceipt = null,
					audioMetadataLabel = null
				)
			),
			engineCommands = listOfNotNull(
				ReaderEngineCommand.ClearMediaOverlay.takeIf { shouldClearOverlay }
			)
		)
	}
	val destinationCommitIdentity = state.destinationCommitIdentity
	val pendingIntent = currentWhispersync.pendingCausalIntent
		?.followingSupersedingCommit(destinationCommitIdentity)
	val pendingNavigation = pendingIntent?.takeIf {
		it.provenance == ReaderWhispersyncEventProvenance.UserNavigation
	}
	Logger.i(
		WhispersyncSyncLogTag,
		"Whispersync visible range state=received " +
			"matched=true active=${currentWhispersync.sync.activeCueKey != null} " +
			"count=${currentWhispersync.whispersyncSegmentCountLogValue()} " +
			"source=${event.source.whispersyncSourceLogValue()} " +
			"audioFollow=${event.isWhispersyncAudioFollowRange()} " +
			"destinationAvailable=${destinationCommitIdentity != null} " +
			"destinationMatches=${event.destinationCommitIdentity == destinationCommitIdentity} " +
			"navigationPending=${pendingNavigation != null} " +
			"navigationCommitted=${pendingNavigation?.destinationCommitted == true} " +
			"causalPresent=${event.causalSequence != null} " +
			"causalMatches=${pendingNavigation != null && event.causalSequence == pendingNavigation.sequence} " +
			"rangeObserved=${pendingNavigation?.rangeObserved == true} " +
			"raw=${event.rawProvenanceId != null}"
	)
	if (event.isWhispersyncAudioFollowRange()) {
		return ReaderControllerStep(
			controller = copy(
				state = state.copy(
					whispersync = currentWhispersync.copy(
						visibleTextRange = visibleRange,
						lastEventProvenance = ReaderWhispersyncEventProvenance.AudioProgress
					)
				)
			)
		)
	}

	if (
		destinationCommitIdentity == null ||
		event.destinationCommitIdentity != destinationCommitIdentity
	) {
		return ReaderControllerStep(
			copy(
				state = state.copy(
					whispersync = currentWhispersync.copy(
						lastEventProvenance = ReaderWhispersyncEventProvenance.PresentationMaintenance
					)
				)
			)
		)
	}
	if (pendingNavigation != null && !pendingNavigation.destinationCommitted) {
		return ReaderControllerStep(
			controller = copy(
				state = state.copy(
					whispersync = currentWhispersync.copy(
						lastEventProvenance = ReaderWhispersyncEventProvenance.PresentationMaintenance
					)
				)
			)
		)
	}
	val navigationMatched = pendingNavigation?.takeIf {
		it.destinationCommitted &&
			it.destinationCommitIdentity == destinationCommitIdentity &&
			(
				(event.causalSequence != null && event.causalSequence == it.sequence) ||
					// A curl-settled destination carries no causal sequence; its committed identity binds it.
					((it.rangeObserved || it.requiresPageTurnSettlement) && event.causalSequence == null)
			)
	}
	if (pendingNavigation != null && navigationMatched == null) {
		return ReaderControllerStep(
			copy(
				state = state.copy(
					whispersync = currentWhispersync.copy(
						lastEventProvenance = ReaderWhispersyncEventProvenance.PresentationMaintenance
					)
				)
			)
		)
	}
	val nextGeneration = currentWhispersync.preparationGeneration + 1L
	val destinationReplaced = currentWhispersync.visibleTextRange?.destinationCommitIdentity !=
		event.destinationCommitIdentity
	val revisionDigest = currentWhispersync.sidecar?.revisionDigest.orEmpty()
	val nextCueMap = if (
		destinationReplaced && currentWhispersync.cueMap.enabled &&
		revisionDigest.matches(Regex("[0-9a-f]{12}"))
	) {
		currentWhispersync.cueMap.replaced(revisionDigest)
	} else {
		currentWhispersync.cueMap
	}
	val canonicalSidecar = currentWhispersync.sidecar?.takeIf { it.coordinateBasis != null }
	val canonicalPreflight = currentWhispersync.canonicalPreflight
	val canonicalDescriptor = canonicalSidecar?.referencedRawTextProvenanceDescriptors()
		?.singleOrNull { descriptor ->
			descriptor.id == visibleRange.rawProvenanceId &&
				descriptor.spineIndex == visibleRange.rawSpineIndex &&
				normalizedMediaOverlayResource(descriptor.href) ==
					normalizedMediaOverlayResource(visibleRange.textHref)
		}
	val currentRawAuthorityReady = canonicalDescriptor != null &&
		state.rawTextProvenanceById[canonicalDescriptor.id]?.status == RawTextProvenanceStatus.Ready &&
		visibleRange.matchesCanonicalDescriptor(canonicalDescriptor, destinationCommitIdentity)
	val freshRetryAuthority =
		currentWhispersync.canonicalGenerationState ==
			ReaderWhispersyncCanonicalGenerationState.RetryArmed &&
			currentRawAuthorityReady
	val canonicalAdmitted = canonicalSidecar == null || (
		currentWhispersync.canonicalGenerationState ==
			ReaderWhispersyncCanonicalGenerationState.Open &&
			canonicalPreflight?.status == ReaderWhispersyncCanonicalPreflightStatus.Ready &&
			currentWhispersync.canonicalPreflightAdmits(
				sidecar = canonicalSidecar,
				destination = destinationCommitIdentity,
				provenanceId = visibleRange.rawProvenanceId,
				rawSpineIndex = visibleRange.rawSpineIndex
			) &&
			visibleRange.matchesCanonicalPreflight(canonicalPreflight.request) &&
			currentRawAuthorityReady
	)
	if (!canonicalAdmitted) {
		val hasCanonicalOverlay = state.hasCanonicalWhispersyncOverlay()
		val blocked = copy(
			state = state.copy(
				whispersync = currentWhispersync.copy(
					sync = currentWhispersync.sync.rejectOverlay(null),
					visibleTextRange = visibleRange,
					pendingAudioSeek = null,
					preparedVisibleTarget = null,
					playbackStartPending = false,
					canonicalRetryHasFreshRawRange = freshRetryAuthority,
					pendingCausalIntent = if (navigationMatched != null) {
						navigationMatched.copy(rangeObserved = true)
					} else {
						pendingIntent
					},
					transportPhase = when {
						currentWhispersync.isCanonicalMappingTerminal() -> ReaderWhispersyncTransportPhase.Failed
						// Redisplay of the page under playing audio: re-validation, not navigation (#24).
						navigationMatched == null &&
							currentWhispersync.transportPhase == ReaderWhispersyncTransportPhase.Playing ->
							ReaderWhispersyncTransportPhase.Playing
						else -> ReaderWhispersyncTransportPhase.Preparing
					},
					lastEventProvenance = if (navigationMatched != null) {
						ReaderWhispersyncEventProvenance.UserNavigation
					} else {
						ReaderWhispersyncEventProvenance.PresentationMaintenance
					},
					cueMap = nextCueMap
				),
				activeMediaOverlay = state.activeMediaOverlay.takeUnless { hasCanonicalOverlay },
				activeMediaOverlayAnchorReceipt = state.activeMediaOverlayAnchorReceipt
					.takeUnless { hasCanonicalOverlay },
				audioMetadataLabel = state.audioMetadataLabel.takeUnless { hasCanonicalOverlay }
			)
		)
		val preflightStep = blocked.beginCanonicalPreflightIfPossible()
		return preflightStep.copy(
			engineCommands = listOfNotNull(
				ReaderEngineCommand.ClearMediaOverlay.takeIf { hasCanonicalOverlay }
			) + preflightStep.engineCommands
		).withWhispersyncCueMapPresentation(previousController = this)
	}
	val prepared = visibleRange.preparedTarget(
		timeline = currentWhispersync.timeline,
		destinationCommitIdentity = destinationCommitIdentity,
		preparationGeneration = nextGeneration
	)
	val shouldResume = navigationMatched != null &&
		currentWhispersync.playbackIntent == ReaderWhispersyncPlaybackIntent.Enabled &&
		!currentWhispersync.userPaused
	// A redisplay of the same destination must not cancel a start already waiting for its overlay
	// confirmation (a turn's seek would otherwise be sent without Play).
	val startStillPending = !shouldResume && prepared != null &&
		currentWhispersync.playbackStartPending &&
		currentWhispersync.pendingAudioSeek != null &&
		currentWhispersync.visibleTextRange?.destinationCommitIdentity == destinationCommitIdentity
	val nextTransport = when {
		prepared == null -> ReaderWhispersyncTransportPhase.Unavailable
		shouldResume || startStillPending -> ReaderWhispersyncTransportPhase.Preparing
		currentWhispersync.transportPhase == ReaderWhispersyncTransportPhase.Playing ->
			ReaderWhispersyncTransportPhase.Playing
		currentWhispersync.transportPhase == ReaderWhispersyncTransportPhase.BoundaryPaused ->
			ReaderWhispersyncTransportPhase.BoundaryPaused
		else -> ReaderWhispersyncTransportPhase.Ready
	}
	val preparedController = copy(
		state = state.copy(
			whispersync = currentWhispersync.copy(
				visibleTextRange = visibleRange,
				preparedVisibleTarget = prepared,
				preparationGeneration = if (prepared == null) {
					currentWhispersync.preparationGeneration
				} else {
					nextGeneration
				},
				pendingCausalIntent = pendingIntent.takeUnless { navigationMatched != null },
				playbackStartPending = startStillPending,
				canonicalRecoveryRequiresFreshVisibleRange = false,
				transportPhase = nextTransport,
				lastEventProvenance = if (navigationMatched != null) {
					ReaderWhispersyncEventProvenance.UserNavigation
				} else {
					ReaderWhispersyncEventProvenance.PresentationMaintenance
				},
				status = readerWhispersyncReadyStatus(currentWhispersync.timeline),
				cueMap = nextCueMap
			)
		)
	)
	val step = if (shouldResume && prepared != null) {
		preparedController.beginPreparedWhispersyncPlayback()
	} else {
		ReaderControllerStep(preparedController)
	}
	return step.withWhispersyncCueMapPresentation(previousController = this)
}

private fun ReaderController.reduceToggleWhispersyncCueMap(): ReaderControllerStep {
	if (state.shellCoverVisible || !state.whispersync.available) return ReaderControllerStep(this)
	val revisionDigest = state.whispersync.sidecar?.revisionDigest
		?.takeIf { it.matches(Regex("[0-9a-f]{12}")) }
		?: return ReaderControllerStep(this)
	val nextCueMap = state.whispersync.cueMap.toggled(revisionDigest)
	val next = copy(
		state = state.copy(
			whispersync = state.whispersync.copy(cueMap = nextCueMap)
		)
	)
	return ReaderControllerStep(
		controller = next,
		engineCommands = listOfNotNull(next.whispersyncCueMapPresentationCommand())
	)
}

private fun ReaderController.reduceWhispersyncCueMapRendered(
	event: ReaderEngineEvent.WhispersyncCueMapRendered
): ReaderControllerStep {
	if (!matchesCurrentCueMapPresentation(
			sourceRevisionDigest = event.revisionDigest,
			sourcePresentationGeneration = event.presentationGeneration,
			sourceDestination = event.destinationCommitIdentity
		)) return ReaderControllerStep(this)
	val visibleOrdinals = state.whispersync.cueMap.presentation(state)
		?.cues?.map(ReaderWhispersyncCueMapCue::sourceOrdinal)
		?.toSet()
		?: return ReaderControllerStep(this)
	if (
		event.sourceOrdinalsInDomReadingOrder.any { it !in visibleOrdinals } ||
		event.markerReceipts.any { marker -> marker.sourceOrdinal !in visibleOrdinals }
	) {
		return ReaderControllerStep(this)
	}
	val geometryReceipt = event.markerReceipts.takeIf { markers -> markers.isNotEmpty() }
		?.let { markers ->
			runCatching {
				ReaderWhispersyncCueMapGeometryReceipt(
					revisionDigest = event.revisionDigest,
					presentationGeneration = event.presentationGeneration,
					destinationCommitIdentity = event.destinationCommitIdentity,
					markers = markers
				)
			}.getOrNull() ?: return ReaderControllerStep(this)
		}
	return ReaderControllerStep(
		copy(
			state = state.copy(
				whispersync = state.whispersync.copy(
					cueMap = state.whispersync.cueMap.rendered(
						sourceOrdinals = event.sourceOrdinalsInDomReadingOrder,
						revisionDigest = event.revisionDigest,
						geometryReceipt = geometryReceipt
					)
				)
			)
		)
	)
}

private fun ReaderController.reduceWhispersyncCueMapSeekRequested(
	event: ReaderEngineEvent.WhispersyncCueMapSeekRequested
): ReaderControllerStep {
	if (!matchesCurrentCueMapPresentation(
			sourceRevisionDigest = event.revisionDigest,
			sourcePresentationGeneration = event.presentationGeneration,
			sourceDestination = event.destinationCommitIdentity
		)) return ReaderControllerStep(this)
	val currentWhispersync = state.whispersync
	if (currentWhispersync.cueMap.transportAcknowledgementPending) return ReaderControllerStep(this)
	val presentation = currentWhispersync.cueMap.presentation(state) ?: return ReaderControllerStep(this)
	if (presentation.cues.none { it.sourceOrdinal == event.sourceOrdinal }) return ReaderControllerStep(this)
	val timeline = currentWhispersync.timeline ?: return ReaderControllerStep(this)
	val segment = timeline.segmentForSourceOrdinal(event.sourceOrdinal) ?: return ReaderControllerStep(this)
	val target = WhispersyncOverlaySyncAdapter(timeline).readerTargetForSegment(segment)
	val syncStep = currentWhispersync.sync
		.setSyncEnabled(true)
		.followReaderTarget(target)
	val seekTarget = syncStep.seekTarget ?: return ReaderControllerStep(this)
	val overlayCommand = syncStep.state.engineCommand
		?.takeIf { syncStep.state.engineCommandKey != currentWhispersync.sync.engineCommandKey }
	val nextCueMap = currentWhispersync.cueMap.requested(
		sourceOrdinal = event.sourceOrdinal,
		revisionDigest = event.revisionDigest,
		audioResource = seekTarget.audioResource,
		audioTrackIndex = seekTarget.audioTrackIndex,
		positionMs = seekTarget.positionMs
	)
	val next = copy(
		state = state.copy(
			whispersync = currentWhispersync.copy(
				sync = syncStep.state,
				pendingAudioSeek = null,
				transportPhase = ReaderWhispersyncTransportPhase.Seeking,
				lastEventProvenance = ReaderWhispersyncEventProvenance.ExplicitCueSelection,
				status = ReaderWhispersyncStatus(
					kind = ReaderWhispersyncStatusKind.SeekingAudio,
					message = ReaderWhispersyncStatusMessage.SeekingAudio,
					audioResource = segment.audioResource,
					positionMs = segment.startMs
				),
				cueMap = nextCueMap
			),
			activeMediaOverlay = overlayCommand.confirmedOverlayOrPrevious(state.activeMediaOverlay),
			activeMediaOverlayAnchorReceipt = when (overlayCommand) {
				is ReaderEngineCommand.ApplyMediaOverlay,
				ReaderEngineCommand.ClearMediaOverlay -> null
				else -> state.activeMediaOverlayAnchorReceipt
			},
			audioMetadataLabel = overlayCommand.confirmedOverlayLabelOrPrevious(
				state.audioMetadataLabel
			)
		)
	)
	return ReaderControllerStep(
		controller = next,
		engineCommands = listOfNotNull(overlayCommand) +
			listOfNotNull(next.whispersyncCueMapPresentationCommand()),
		whispersyncAudioSeekTarget = seekTarget
	)
}

private fun ReaderController.reduceWhispersyncCueMapHoldOutcome(
	event: ReaderEngineEvent.WhispersyncCueMapHoldOutcome
): ReaderControllerStep {
	val cueMap = state.whispersync.cueMap
	val revisionDigest = state.whispersync.sidecar?.revisionDigest
	if (
		!cueMap.enabled || event.revisionDigest != revisionDigest ||
		event.presentationGeneration != cueMap.presentationGeneration
	) {
		return ReaderControllerStep(this)
	}
	return ReaderControllerStep(
		copy(
			state = state.copy(
				whispersync = state.whispersync.copy(
					cueMap = cueMap.holdOutcome(
						sourceOrdinal = event.sourceOrdinal,
						revisionDigest = event.revisionDigest,
						outcome = event.outcome
					)
				)
			)
		)
	)
}

private fun ReaderController.matchesCurrentCueMapPresentation(
	sourceRevisionDigest: String,
	sourcePresentationGeneration: Long,
	sourceDestination: ReaderDestinationCommitIdentity
): Boolean {
	val current = state.whispersync
	return current.cueMap.enabled &&
		current.sidecar?.revisionDigest == sourceRevisionDigest &&
		current.cueMap.presentationGeneration == sourcePresentationGeneration &&
		state.destinationCommitIdentity == sourceDestination
}

private fun ReaderController.whispersyncCueMapPresentationCommand(): ReaderEngineCommand? =
	state.whispersync.cueMap.presentation(state)
		?.let(ReaderEngineCommand::ReplaceWhispersyncCueMap)

private fun ReaderControllerStep.withWhispersyncCueMapPresentation(
	previousController: ReaderController
): ReaderControllerStep {
	val presentation = controller.state.whispersync.cueMap.presentation(controller.state) ?: return this
	val previousPresentation = previousController.state.whispersync.cueMap
		.presentation(previousController.state)
	if (presentation == previousPresentation) {
		return copy(
			engineCommands = engineCommands.filterNot {
				it is ReaderEngineCommand.ReplaceWhispersyncCueMap
			}
		)
	}
	val command = ReaderEngineCommand.ReplaceWhispersyncCueMap(presentation)
	return copy(
		engineCommands = engineCommands
			.filterNot { it is ReaderEngineCommand.ReplaceWhispersyncCueMap } + command
	)
}

private fun ReaderController.reduceTextPoint(
	event: ReaderEngineEvent.TextPoint
): ReaderControllerStep {
	if (state.shellCoverVisible) return ReaderControllerStep(this)
	val currentWhispersync = state.whispersync
	val causalIntent = currentWhispersync.pendingCausalIntent
	val explicitSelection = causalIntent?.provenance ==
		ReaderWhispersyncEventProvenance.ExplicitCueSelection &&
		event.causalSequence != null &&
		event.causalSequence == causalIntent.sequence &&
		event.destinationCommitIdentity != null &&
		event.destinationCommitIdentity == state.destinationCommitIdentity
	Logger.i(
		WhispersyncSyncLogTag,
		"Whispersync text point state=received matched=$explicitSelection " +
			"active=${currentWhispersync.sync.activeCueKey != null} " +
			"source=${event.source.whispersyncSourceLogValue()}"
	)
	if (!explicitSelection) {
		return ReaderControllerStep(
			copy(
				state = state.copy(
					whispersync = currentWhispersync.copy(
						lastEventProvenance = ReaderWhispersyncEventProvenance.PresentationMaintenance
					)
				)
			)
		)
	}
	val consumedWhispersync = currentWhispersync.copy(
		pendingCausalIntent = null,
		lastEventProvenance = ReaderWhispersyncEventProvenance.ExplicitCueSelection
	)
	if (currentWhispersync.playbackIntent != ReaderWhispersyncPlaybackIntent.Enabled) {
		return ReaderControllerStep(copy(state = state.copy(whispersync = consumedWhispersync)))
	}
	val destination = requireNotNull(state.destinationCommitIdentity)
	val sidecar = currentWhispersync.sidecar
	if (
		sidecar?.coordinateBasis != null &&
			(
				currentWhispersync.canonicalGenerationState !=
					ReaderWhispersyncCanonicalGenerationState.Open ||
					!currentWhispersync.canonicalPreflightAdmits(
						sidecar = sidecar,
						destination = destination,
						provenanceId = event.rawProvenanceId
					) ||
					event.rawProvenanceId?.let { provenanceId ->
						state.rawTextProvenanceById[provenanceId]?.status
					} != RawTextProvenanceStatus.Ready
			)
	) {
		return ReaderControllerStep(copy(state = state.copy(whispersync = consumedWhispersync)))
	}
	val syncStep = currentWhispersync.sync.onTextPoint(
		timeline = currentWhispersync.timeline,
		textHref = event.textHref,
		textOffset = event.textOffset,
		rawProvenanceId = event.rawProvenanceId,
		rawByteOffset = event.rawByteOffset
	)
	val target = syncStep.audioSeekTarget
		?: return ReaderControllerStep(copy(state = state.copy(whispersync = consumedWhispersync)))
	val command = syncStep.state.engineCommand
		?.takeIf { syncStep.state.engineCommandKey != currentWhispersync.sync.engineCommandKey }
	return ReaderControllerStep(
		controller = copy(
			state = state.copy(
				whispersync = consumedWhispersync.copy(
					sync = syncStep.state,
					pendingAudioSeek = null,
					transportPhase = ReaderWhispersyncTransportPhase.Seeking,
					status = syncStep.status ?: consumedWhispersync.status
				),
				activeMediaOverlay = command.confirmedOverlayOrPrevious(state.activeMediaOverlay),
				activeMediaOverlayAnchorReceipt = when (command) {
					is ReaderEngineCommand.ApplyMediaOverlay,
					ReaderEngineCommand.ClearMediaOverlay -> null
					else -> state.activeMediaOverlayAnchorReceipt
				},
				audioMetadataLabel = command.confirmedOverlayLabelOrPrevious(state.audioMetadataLabel)
			)
		),
		engineCommands = listOfNotNull(command),
		whispersyncAudioSeekTarget = target
	)
}

private fun ReaderController.withWhispersyncCausalIntent(
	provenance: ReaderWhispersyncEventProvenance,
	requiresPageTurnSettlement: Boolean = false
): ReaderController {
	val currentWhispersync = state.whispersync
	val nextSequence = currentWhispersync.causalIntentSequence + 1L
	val navigation = provenance == ReaderWhispersyncEventProvenance.UserNavigation
	val displacedNarration = if (navigation) displacedNarration() else null
	return copy(
		state = state.copy(
			whispersync = currentWhispersync.copy(
				sync = if (navigation) {
					currentWhispersync.sync.rejectOverlay(null)
				} else {
					currentWhispersync.sync
				},
				pendingAudioSeek = if (navigation) null else currentWhispersync.pendingAudioSeek,
				visibleTextRange = currentWhispersync.visibleTextRange.takeUnless { navigation },
				pendingCausalIntent = ReaderWhispersyncCausalIntent(
					sequence = nextSequence,
					provenance = provenance,
					requiresPageTurnSettlement = requiresPageTurnSettlement
				),
				causalIntentSequence = nextSequence,
				preparedVisibleTarget = currentWhispersync.preparedVisibleTarget.takeUnless { navigation },
				transportPhase = if (
					navigation && currentWhispersync.available &&
						!currentWhispersync.isCanonicalMappingTerminal()
				) {
					ReaderWhispersyncTransportPhase.Preparing
				} else {
					currentWhispersync.transportPhase
				},
				playbackStartPending = if (navigation) false else currentWhispersync.playbackStartPending,
				// Turning a page by hand pauses a book's own narration, also while the page hold has it.
				pageHoldResumePending = currentWhispersync.pageHoldResumePending &&
					!(navigation && currentWhispersync.timeline == null),
				lastEventProvenance = provenance
			),
			activeMediaOverlay = state.activeMediaOverlay.takeUnless { navigation },
			unmarkedMediaOverlay = displacedNarration ?: state.unmarkedMediaOverlay,
			mediaOverlayMarkedOnPage = state.mediaOverlayMarkedOnPage && !navigation,
			activeMediaOverlayAnchorReceipt = state.activeMediaOverlayAnchorReceipt.takeUnless { navigation },
			pendingMediaOverlayFollow = state.pendingMediaOverlayFollow.takeUnless { navigation },
			// Play marks the displaced sentence again if it is visible, but never pulls the reader back to it.
			followedMediaOverlayRequestId = if (navigation) {
				displacedNarration?.overlayRequestId
			} else {
				state.followedMediaOverlayRequestId
			},
			audioMetadataLabel = state.audioMetadataLabel.takeUnless { navigation }
		)
	)
}

/** The sentence of a book's own narration that a page turned by hand takes the mark from. */
private fun ReaderController.displacedNarration(): ReaderOverlayFragment? =
	(state.activeMediaOverlay ?: state.unmarkedMediaOverlay).takeIf { state.whispersync.timeline == null }

private fun ReaderController.reduceWhispersyncRelocated(
	event: ReaderEngineEvent.Relocated
): ReaderControllerStep {
	val currentWhispersync = state.whispersync
	val pending = currentWhispersync.pendingCausalIntent?.takeIf {
		it.provenance == ReaderWhispersyncEventProvenance.UserNavigation
	}
	val destinationCommitIdentity = event.destinationCommitIdentity
	val settledByNativeCurl = state.pageTurnSettlementAck?.let { ack ->
		event.pageTurnSettleToken != null &&
			ack.token == event.pageTurnSettleToken &&
			ack.foliateSessionId == event.foliateSessionId
	} == true
	// Native curl relocations (goToVisualPage) carry no causal sequence; their exact settlement token
	// identifies the committed gesture instead.
	val sequenceMatched = pending != null && (
		if (pending.requiresPageTurnSettlement) {
			settledByNativeCurl
		} else {
			event.causalSequence != null && event.causalSequence == pending.sequence
		}
	)
	val destinationMatched = destinationCommitIdentity != null &&
		destinationCommitIdentity == state.destinationCommitIdentity
	val settlementMatched = pending?.requiresPageTurnSettlement != true || settledByNativeCurl
	if (!sequenceMatched || !destinationMatched || !settlementMatched) {
		val pendingFollow = state.pendingMediaOverlayFollow.takeIf { pending == null }
		return ReaderControllerStep(
			controller = copy(
				state = state.copy(
					whispersync = currentWhispersync.copy(
						lastEventProvenance = ReaderWhispersyncEventProvenance.PresentationMaintenance
					),
					pendingMediaOverlayFollow = if (pendingFollow != null) null else state.pendingMediaOverlayFollow
				)
			),
			engineCommands = listOfNotNull(
				pendingFollow?.let(ReaderEngineCommand::ApplyMediaOverlay)
			)
		)
	}
	val shouldClearOverlay =
		currentWhispersync.sync.activeOverlayRequestId != null || state.activeMediaOverlay != null
	val displacedNarration = displacedNarration()
	return ReaderControllerStep(
		controller = copy(
			state = state.copy(
				whispersync = currentWhispersync.copy(
					sync = currentWhispersync.sync.rejectOverlay(null),
					pendingAudioSeek = null,
					preparedVisibleTarget = null,
					pendingCausalIntent = pending.copy(
						destinationCommitted = true,
						destinationCommitIdentity = destinationCommitIdentity
					),
					transportPhase = if (currentWhispersync.isCanonicalMappingTerminal()) {
						ReaderWhispersyncTransportPhase.Failed
					} else {
						ReaderWhispersyncTransportPhase.Preparing
					},
					lastEventProvenance = ReaderWhispersyncEventProvenance.UserNavigation
				),
				activeMediaOverlay = null,
				activeMediaOverlayAnchorReceipt = null,
				pendingMediaOverlayFollow = null,
				// The turn has settled, but the sentence it left is still not one to go back to.
				unmarkedMediaOverlay = displacedNarration,
				mediaOverlayMarkedOnPage = false,
				followedMediaOverlayRequestId = displacedNarration?.overlayRequestId,
				audioMetadataLabel = null
			)
		),
		engineCommands = listOfNotNull(
			ReaderEngineCommand.ClearMediaOverlay.takeIf { shouldClearOverlay }
		),
		readaloudReaderInteraction = event.locator.href
			?.takeIf { it.isNotBlank() }
			?.let { href ->
				ReaderReadaloudReaderInteraction.UserNavigation(
					textHref = href,
					causalSequence = pending.sequence
				)
			}
	)
}

private fun ReaderWhispersyncVisibleTextRange.preparedTarget(
	timeline: WhispersyncTimeline?,
	destinationCommitIdentity: ReaderDestinationCommitIdentity,
	preparationGeneration: Long
): ReaderWhispersyncPreparedVisibleTarget? {
	val target = readerWhispersyncVisibleTarget(
		timeline = timeline,
		textHref = textHref,
		visibleStart = visibleStart,
		visibleEnd = visibleEnd,
		rawProvenanceId = rawProvenanceId,
		rawSpineIndex = rawSpineIndex,
		rawByteStart = rawByteStart,
		rawByteEnd = rawByteEnd
	) ?: return null
	return ReaderWhispersyncPreparedVisibleTarget(
		destinationCommitIdentity = destinationCommitIdentity,
		firstVisibleCue = target.cue,
		audioSeekTarget = target.seekTarget,
		preparationGeneration = preparationGeneration
	)
}

private fun ReaderWhispersyncPreparedVisibleTarget.seekingStatus(): ReaderWhispersyncStatus =
	ReaderWhispersyncStatus(
		kind = ReaderWhispersyncStatusKind.SeekingAudio,
		message = ReaderWhispersyncStatusMessage.SeekingAudio,
		detail = audioSeekTarget.segment.label,
		audioResource = audioSeekTarget.audioResource,
		positionMs = audioSeekTarget.positionMs
	)

private fun ReaderEngineCommand?.confirmedOverlayOrPrevious(
	previous: ReaderOverlayFragment?
): ReaderOverlayFragment? =
	when (this) {
		is ReaderEngineCommand.ApplyMediaOverlay -> null
		is ReaderEngineCommand.UpdateMediaOverlayProgress -> fragment
		ReaderEngineCommand.ClearMediaOverlay -> null
		else -> previous
	}

private fun ReaderEngineCommand?.confirmedOverlayLabelOrPrevious(
	previous: String?
): String? =
	when (this) {
		is ReaderEngineCommand.ApplyMediaOverlay -> null
		is ReaderEngineCommand.UpdateMediaOverlayProgress -> fragment.label ?: previous
		ReaderEngineCommand.ClearMediaOverlay -> null
		else -> previous
	}

internal fun ReaderController.pauseAtWhispersyncVisiblePageEnd(
	playbackState: ReaderReadaloudPlaybackUiState,
	sync: ReaderWhispersyncSyncState,
	detail: String?,
	reason: String
): ReaderControllerStep {
	turnedAutomaticallyAtPageEnd(reason)?.let { return it }
	Logger.i(
		WhispersyncSyncLogTag,
		"Whispersync playback state=page-ended matched=false active=false " +
			"reason=$reason command=pause"
	)
	return ReaderControllerStep(
		controller = copy(
			state = state.copy(
				chrome = state.chrome.onReadaloudPlaybackState(playbackState.copy(isPlaying = false)),
				whispersync = state.whispersync.copy(
					sync = sync.rejectOverlay(null),
					pendingAudioSeek = null,
					playbackIntent = ReaderWhispersyncPlaybackIntent.Enabled,
					transportPhase = ReaderWhispersyncTransportPhase.BoundaryPaused,
					playbackStartPending = false,
					lastEventProvenance = ReaderWhispersyncEventProvenance.AudioProgress,
					status = ReaderWhispersyncStatus(
						kind = ReaderWhispersyncStatusKind.NoActiveCue,
						message = ReaderWhispersyncStatusMessage.VisiblePageEnded,
						detail = detail,
						audioResource = playbackState.audioResource,
						positionMs = playbackState.positionMs
					)
				),
				activeMediaOverlay = null,
				activeMediaOverlayAnchorReceipt = null,
				audioMetadataLabel = null
			)
		),
		engineCommands = listOf(ReaderEngineCommand.ClearMediaOverlay),
		readaloudPlaybackCommand = ReaderReadaloudPlaybackCommand.Pause
	)
}

/** Narration reaching the page's end; not a cue landing off a page the reader browsed to. */
private val ReaderWhispersyncAutoTurnReasons = setOf("visible-narration-ended", "first-word-past-page")

/**
 * "Turn page" boundary mode: the page end is the transport's Next while playing. No boundary pause
 * first: the turn pauses the narration itself and resumes it from the new page's first visible
 * word once it settles. (Pausing first left the turn with no pending start, so audio stopped.)
 */
private fun ReaderController.turnedAutomaticallyAtPageEnd(reason: String): ReaderControllerStep? {
	if (
		reason !in ReaderWhispersyncAutoTurnReasons ||
		normalizedReaderWhispersyncPageBoundaryBehavior(state.chrome.settings.whispersyncPageBoundary) !=
		ReaderWhispersyncPageBoundaryBehavior.TurnPageAutomatically
	) {
		return null
	}
	// One turn per page end: a page end arriving while that turn is still settling changes nothing.
	if (state.whispersync.pendingCausalIntent?.provenance == ReaderWhispersyncEventProvenance.UserNavigation) {
		return ReaderControllerStep(this)
	}
	Logger.i(WhispersyncSyncLogTag, "Whispersync page end auto-turn reason=$reason direction=next")
	// The page end fires only while playing: pause for the turn whoever started the audio.
	val turned = onViewerAction(ReaderViewerAction.TurnPage(ReaderPageTurnDirection.Next, withAudio = true))
	return turned.copy(readaloudPlaybackCommand = turned.readaloudPlaybackCommand ?: ReaderReadaloudPlaybackCommand.Pause)
}
