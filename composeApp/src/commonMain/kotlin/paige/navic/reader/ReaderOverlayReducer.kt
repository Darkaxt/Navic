package paige.navic.reader

data class ReaderExternalLinkPromptState(
	val href: String,
	val anchorHref: String? = null
)

sealed interface ReaderLinkInteraction {
	data class Internal(
		val href: String? = null,
		val prevented: Boolean = false,
		val source: String? = null
	) : ReaderLinkInteraction

	data class External(
		val href: String? = null,
		val anchorHref: String? = null
	) : ReaderLinkInteraction
}
data class ReaderFootnotePopupState(
	val href: String? = null,
	val text: String? = null,
	val noteType: String? = null,
	val hidden: Boolean = false
) {
	val visible: Boolean
		get() = !href.isNullOrBlank() || !text.isNullOrBlank() || !noteType.isNullOrBlank()
}

sealed interface ReaderOverlayInteraction {
	data class Created(val index: Int? = null) : ReaderOverlayInteraction
	data class FootnoteOpened(
		val href: String? = null,
		val noteType: String? = null
	) : ReaderOverlayInteraction
	data object FootnoteClosed : ReaderOverlayInteraction
	data object PullUp : ReaderOverlayInteraction
}

internal fun ReaderControllerState.withoutNarrationMarks(): ReaderControllerState = copy(
	pendingMediaOverlayFollow = null,
	followedMediaOverlayRequestId = null,
	unmarkedMediaOverlay = null,
	mediaOverlayMarkedOnPage = false
)

internal object ReaderOverlayReducer {
	fun apply(controller: ReaderController, fragment: ReaderOverlayFragment): ReaderControllerStep =
		if (!controller.state.supportsReaderEngineCapability(ReaderEngineCapability.MediaOverlay)) {
			ReaderControllerStep(controller)
		} else {
			ReaderControllerStep(
				controller = controller.copy(
					state = controller.state.copy(
						activeMediaOverlay = fragment,
						activeMediaOverlayAnchorReceipt = null,
						pendingMediaOverlayFollow = null,
						unmarkedMediaOverlay = null,
						followedMediaOverlayRequestId = controller.state.followedMediaOverlayRequestId
							?.takeIf { it == fragment.overlayRequestId },
						audioMetadataLabel = fragment.label
					)
				),
				engineCommands = listOf(ReaderEngineCommand.ApplyMediaOverlay(fragment))
			)
		}

	/**
	 * A sentence whose mark no page took (a seek while paused, the pause at a page's end, a page turned
	 * by hand) is not announced again by the player: Play applies it once more.
	 */
	fun onNarrationResumed(before: ReaderControllerState, step: ReaderControllerStep): ReaderControllerStep {
		val state = step.controller.state
		val playback = state.chrome.readaloudPlayback
		val fragment = state.unmarkedMediaOverlay
		if (
			fragment == null || state.whispersync.timeline != null ||
			before.chrome.readaloudPlayback.isPlaying || !playback.isPlaying || !playback.syncEnabled
		) {
			return step
		}
		val applied = apply(step.controller, fragment)
		return step.copy(
			controller = applied.controller,
			engineCommands = step.engineCommands + applied.engineCommands
		)
	}

	fun updateProgress(controller: ReaderController, fragment: ReaderOverlayFragment): ReaderControllerStep =
		if (!controller.state.supportsReaderEngineCapability(ReaderEngineCapability.MediaOverlay)) {
			ReaderControllerStep(controller)
		} else {
			ReaderControllerStep(
				controller = controller.copy(
					state = controller.state.copy(
						activeMediaOverlay = fragment,
						audioMetadataLabel = fragment.label ?: controller.state.audioMetadataLabel
					)
				),
				engineCommands = listOf(ReaderEngineCommand.UpdateMediaOverlayProgress(fragment))
			)
		}

	fun clear(controller: ReaderController, fragmentId: String?): ReaderControllerStep {
		val state = controller.state
		if (!state.supportsReaderEngineCapability(ReaderEngineCapability.MediaOverlay)) {
			return ReaderControllerStep(controller)
		}
		val currentFragmentId = state.activeMediaOverlay?.fragmentId
		val shouldClear = state.activeMediaOverlay != null &&
			(fragmentId == null || fragmentId == currentFragmentId)
		return if (shouldClear) {
			ReaderControllerStep(
				controller = controller.copy(
					state = state.copy(
						activeMediaOverlay = null,
						activeMediaOverlayAnchorReceipt = null,
						pendingMediaOverlayFollow = null,
						followedMediaOverlayRequestId = null,
						unmarkedMediaOverlay = null,
						audioMetadataLabel = null
					)
				),
				engineCommands = listOf(ReaderEngineCommand.ClearMediaOverlay)
			)
		} else {
			ReaderControllerStep(controller.copy(state = state.copy(unmarkedMediaOverlay = null)))
		}
	}

	fun onActive(
		controller: ReaderController,
		event: ReaderEngineEvent.MediaOverlayActive,
		resolveCueMapSourceOrdinal: (
			WhispersyncTimeline?,
			ReaderOverlayFragment
		) -> Int? = { timeline, fragment -> timeline?.sourceOrdinalFor(fragment) },
		projectCueMapPresentation: (
			ReaderWhispersyncCueMapState,
			ReaderControllerState
		) -> ReaderWhispersyncCueMapPresentation? = { cueMap, state -> cueMap.presentation(state) }
	): ReaderControllerStep {
		val state = controller.state
		if (state.shellCoverVisible) return ReaderControllerStep(controller)
		val currentWhispersync = state.whispersync
		if (
			currentWhispersync.pendingCausalIntent?.provenance ==
			ReaderWhispersyncEventProvenance.UserNavigation
		) {
			return ReaderControllerStep(controller)
		}
		val requestId = event.fragment.overlayRequestId
		val activeRequestId = currentWhispersync.sync.activeOverlayRequestId
		if (
			currentWhispersync.timeline == null &&
			requestId != null &&
			state.activeMediaOverlay?.overlayRequestId == requestId
		) {
			return ReaderControllerStep(
				controller = controller.copy(
					state = state.copy(
						activeMediaOverlay = event.fragment,
						activeMediaOverlayAnchorReceipt = event.anchorReceipt,
						activeMediaOverlayAnchorRefused = event.anchorReceipt == null,
						pendingMediaOverlayFollow = null,
						mediaOverlayMarkedOnPage = true,
						audioMetadataLabel = event.fragment.label
					)
				)
			)
		}
		if (requestId != activeRequestId) return ReaderControllerStep(controller)

		val wasConfirmed = currentWhispersync.sync.hasConfirmedOverlay(requestId)
		if (wasConfirmed && event.anchorReceipt == null) {
			return ReaderControllerStep(controller)
		}
		val confirmedSync = currentWhispersync.sync.confirmOverlay(requestId)

		val pendingSeek = currentWhispersync.pendingAudioSeek
		val audioSeekTarget = pendingSeek
			?.takeIf { it.overlayRequestId == requestId && !wasConfirmed }
			?.target
		val startPlayback = currentWhispersync.playbackStartPending && audioSeekTarget != null
		val progress = audioSeekTarget?.let {
			state.publication?.let { publication ->
				state.chrome.currentLocator?.toBinderyReadingProgress(
					bookId = publication.bookId,
					resourceHref = publication.resourceHref,
					kind = publication.kind
				)
			}
		}
		val currentCueMap = currentWhispersync.cueMap
		val shouldResolveCueMapSourceOrdinal = currentCueMap.enabled &&
			(!wasConfirmed || currentCueMap.renderedHighlightSourceOrdinal == null)
		val nextCueMap = if (shouldResolveCueMapSourceOrdinal) {
			currentCueMap.renderedHighlight(
				sourceOrdinal = resolveCueMapSourceOrdinal(
					currentWhispersync.timeline,
					event.fragment
				),
				revisionDigest = currentWhispersync.sidecar?.revisionDigest.orEmpty()
			)
		} else {
			currentCueMap
		}
		val cueMapChanged = nextCueMap != currentCueMap
		val nextController = controller.copy(
			state = state.copy(
				whispersync = currentWhispersync.copy(
					sync = confirmedSync,
					pendingAudioSeek = pendingSeek
						?.takeUnless { it.overlayRequestId == requestId },
					playbackStartPending = currentWhispersync.playbackStartPending &&
						audioSeekTarget == null,
					transportPhase = if (audioSeekTarget != null) {
						ReaderWhispersyncTransportPhase.Seeking
					} else {
						currentWhispersync.transportPhase
					},
					status = if (audioSeekTarget != null) {
						readerWhispersyncReadyStatus(currentWhispersync.timeline)
					} else {
						currentWhispersync.status
					},
					cueMap = nextCueMap
				),
				activeMediaOverlay = event.fragment,
				activeMediaOverlayAnchorReceipt = event.anchorReceipt,
				activeMediaOverlayAnchorRefused = event.anchorReceipt == null,
				audioMetadataLabel = event.fragment.label
			)
		)
		return ReaderControllerStep(
			controller = nextController,
			engineCommands = if (cueMapChanged) {
				listOfNotNull(
					projectCueMapPresentation(
						nextController.state.whispersync.cueMap,
						nextController.state
					)?.let(ReaderEngineCommand::ReplaceWhispersyncCueMap)
				)
			} else {
				emptyList()
			},
			progressToSave = progress,
			whispersyncAudioSeekTarget = audioSeekTarget,
			readaloudPlaybackCommand = ReaderReadaloudPlaybackCommand.Play.takeIf { startPlayback }
		)
	}

	fun onInactive(
		controller: ReaderController,
		event: ReaderEngineEvent.MediaOverlayInactive
	): ReaderControllerStep {
		val state = controller.state
		val currentSync = state.whispersync.sync
		val requestId = event.overlayRequestId
		if (requestId == null) {
			if (currentSync.activeOverlayRequestId != null) {
				return ReaderControllerStep(controller)
			}
			val currentFragmentId = state.activeMediaOverlay?.fragmentId
			val shouldClear = state.activeMediaOverlay != null &&
				(event.fragmentId == null || event.fragmentId == currentFragmentId)
			return if (shouldClear) {
				ReaderControllerStep(
					controller.copy(
						state = state.copy(
							activeMediaOverlay = null,
							activeMediaOverlayAnchorReceipt = null,
							audioMetadataLabel = null
						)
					)
				)
			} else {
				ReaderControllerStep(controller)
			}
		}
		if (
			state.whispersync.timeline == null &&
			state.activeMediaOverlay?.overlayRequestId == requestId
		) {
			val fragment = state.activeMediaOverlay
			val userNavigationPending = state.whispersync.pendingCausalIntent?.provenance ==
				ReaderWhispersyncEventProvenance.UserNavigation
			if (
				event.reason == "outside-visible-page" &&
				state.chrome.readaloudPlayback.isPlaying &&
				!userNavigationPending
			) {
				when (normalizedReaderWhispersyncPageBoundaryBehavior(state.chrome.settings.whispersyncPageBoundary)) {
					ReaderWhispersyncPageBoundaryBehavior.TurnPageAutomatically -> {
						val targetHref = fragment.textHref?.trim()?.takeIf { it.isNotEmpty() }?.let { href ->
							val id = fragment.fragmentId?.trim()?.takeIf { it.isNotEmpty() }
							if (id != null && !href.contains('#')) "$href#$id" else href
						}
						if (state.followedMediaOverlayRequestId != requestId && targetHref != null) {
							return ReaderControllerStep(
								controller = controller.copy(
									state = state.copy(
										pendingMediaOverlayFollow = fragment,
										followedMediaOverlayRequestId = requestId
									)
								),
								engineCommands = listOf(
									ReaderEngineCommand.NavigateTo(
										locator = ReaderLocator(href = targetHref),
										relocationReason = "media-overlay-follow"
									)
								)
							)
						}
					}
					// Only leaving a page whose sentences were marked is a page end: Play far from
					// the narrated page reads on instead of pausing again at every sentence.
					ReaderWhispersyncPageBoundaryBehavior.PauseAtVisiblePageEnd -> if (state.mediaOverlayMarkedOnPage) {
						return ReaderControllerStep(
							controller = controller.copy(
								state = state.copy(
									activeMediaOverlay = null,
									activeMediaOverlayAnchorReceipt = null,
									pendingMediaOverlayFollow = null,
									unmarkedMediaOverlay = fragment,
									mediaOverlayMarkedOnPage = false,
									audioMetadataLabel = null
								)
							),
							readaloudPlaybackCommand = ReaderReadaloudPlaybackCommand.Pause
						)
					}
				}
			}
			val currentFragmentId = fragment.fragmentId
			val shouldClear = event.fragmentId == null || event.fragmentId == currentFragmentId
			return ReaderControllerStep(
				controller = controller.copy(
					state = state.copy(
						activeMediaOverlay = state.activeMediaOverlay.takeUnless { shouldClear },
						activeMediaOverlayAnchorReceipt =
							state.activeMediaOverlayAnchorReceipt.takeUnless { shouldClear },
						pendingMediaOverlayFollow = null,
						unmarkedMediaOverlay = fragment.takeIf {
							event.reason == "outside-visible-page" || event.reason == "user-relocation-active"
						},
						audioMetadataLabel = state.audioMetadataLabel.takeUnless { shouldClear }
					)
				)
			)
		}
		if (requestId != currentSync.activeOverlayRequestId) {
			return ReaderControllerStep(controller)
		}
		val currentFragmentId = state.activeMediaOverlay?.fragmentId
		val shouldClear = event.fragmentId == null || event.fragmentId == currentFragmentId
		// A refused anchor for the pending prepared start is terminal for that Play request:
		// leave Preparing so the transport is not stuck waiting for a confirmation that will
		// never arrive, and let the next Play retry from the prepared visible target.
		val pendingStartRefused = state.whispersync.pendingAudioSeek?.overlayRequestId == requestId
		return ReaderControllerStep(
			controller = controller.copy(
				state = state.copy(
					whispersync = state.whispersync.copy(
						sync = currentSync.rejectOverlay(requestId),
						pendingAudioSeek = null,
						playbackStartPending = state.whispersync.playbackStartPending && !pendingStartRefused,
						transportPhase = if (
							pendingStartRefused &&
							state.whispersync.transportPhase == ReaderWhispersyncTransportPhase.Preparing &&
							state.whispersync.preparedVisibleTarget != null
						) {
							ReaderWhispersyncTransportPhase.Ready
						} else {
							state.whispersync.transportPhase
						},
						status = readerWhispersyncReadyStatus(state.whispersync.timeline)
					),
					activeMediaOverlay = state.activeMediaOverlay.takeUnless { shouldClear },
					activeMediaOverlayAnchorReceipt =
						state.activeMediaOverlayAnchorReceipt.takeUnless { shouldClear },
					audioMetadataLabel = state.audioMetadataLabel.takeUnless { shouldClear }
				)
			),
			readaloudPlaybackCommand = ReaderReadaloudPlaybackCommand.Pause
				.takeIf { state.chrome.readaloudPlayback.isPlaying }
		)
	}

	fun onExternalLink(
		controller: ReaderController,
		event: ReaderEngineEvent.ExternalLinkOpened
	): ReaderControllerStep {
		val href = event.href?.trim()?.takeIf { it.isNotEmpty() }
		val anchorHref = event.anchorHref?.trim()?.takeIf { it.isNotEmpty() }
		return ReaderControllerStep(
			controller.copy(
				state = controller.state.copy(
					lastLinkInteraction = ReaderLinkInteraction.External(event.href, event.anchorHref),
					externalLinkPrompt = href?.let { ReaderExternalLinkPromptState(it, anchorHref) }
				)
			)
		)
	}

	fun onFootnoteOpened(
		controller: ReaderController,
		event: ReaderEngineEvent.FootnoteOpened
	): ReaderControllerStep = ReaderControllerStep(
		controller.copy(
			state = controller.state.copy(
				footnotePopup = ReaderFootnotePopupState(
					href = event.href,
					text = event.text,
					noteType = event.noteType,
					hidden = event.hidden
				),
				lastOverlayInteraction = ReaderOverlayInteraction.FootnoteOpened(event.href, event.noteType)
			)
		)
	)

	fun onFootnoteClosed(controller: ReaderController): ReaderControllerStep =
		ReaderControllerStep(
			controller.copy(
				state = controller.state.copy(
					footnotePopup = null,
					lastOverlayInteraction = ReaderOverlayInteraction.FootnoteClosed
				)
			)
		)

	fun dismissExternalLink(controller: ReaderController): ReaderControllerStep =
		ReaderControllerStep(
			controller.copy(state = controller.state.copy(externalLinkPrompt = null))
		)

	// Open chrome does not cost an extra BACK: like the app-bar arrow, BACK closes the book (#31).
	fun onBack(controller: ReaderController): ReaderControllerBackStep {
		val state = controller.state
		val closeOverlay = when {
			state.dialog == ReaderControllerDialog.Search -> controller.closeSearchDialog()
			state.dialog != null -> controller.closeDialog()
			state.selectionNoteDraft != null -> controller.dismissSelectionNote()
			state.selectionActions.visible -> controller.dismissSelectionActions()
			state.annotationPopup?.visible == true -> controller.dismissAnnotationPopup()
			state.footnotePopup?.visible == true -> controller.dismissFootnotePopup()
			state.externalLinkPrompt != null -> controller.dismissExternalLinkPrompt()
			else -> null
		}
		return closeOverlay?.asBackStep() ?: returnToShellCoverBeforeLeaving(controller)
	}

	fun showNativeShellCover(controller: ReaderController): ReaderControllerStep {
		val state = controller.state
		return ReaderControllerStep(
			controller = controller.copy(
				state = state.copy(
					shellCoverVisible = true,
					pendingShellCoverDismissal = null,
					nativeShellCoverReturnLocatorKey = readerNativeShellCoverReturnLocatorKey(
						state.chrome.currentLocator
					),
					menuVisible = false,
					dialog = null,
					whispersync = state.whispersync.forShellCoverPresentation(),
					activeMediaOverlay = null,
					activeMediaOverlayAnchorReceipt = null,
					audioMetadataLabel = null
				)
			),
			engineCommands = state.clearOverlayForShellCoverCommands(),
			readaloudPlaybackCommand = state.shellCoverReadaloudResetCommand()
		)
	}

	private fun returnToShellCoverBeforeLeaving(
		controller: ReaderController
	): ReaderControllerBackStep {
		val state = controller.state
		// #85: over a failed preparation the closed cover only showed a stale preparation card;
		// BACK leaves the reader.
		if (
			!state.shellCoverVisible &&
			state.canReturnToShellCover &&
			!state.nativeShellCoverUrl.isNullOrBlank() &&
			state.whispersync.pageHoldReason != ReaderPagePreparationFailedHoldReason
		) {
			return ReaderControllerBackStep(
				controller = controller.copy(
					state = state.copy(
						shellCoverVisible = true,
						menuVisible = false,
						dialog = null,
						whispersync = state.whispersync.forShellCoverPresentation(),
						activeMediaOverlay = null,
						activeMediaOverlayAnchorReceipt = null,
						audioMetadataLabel = null
					)
				),
				engineCommands = state.clearOverlayForShellCoverCommands(),
				handled = true,
				readaloudPlaybackCommand = state.shellCoverReadaloudResetCommand()
			)
		}
		return ReaderControllerBackStep(controller = controller, handled = false)
	}

	private fun ReaderControllerStep.asBackStep(): ReaderControllerBackStep =
		ReaderControllerBackStep(
			controller = controller,
			engineCommands = engineCommands,
			handled = true,
			readaloudPlaybackCommand = readaloudPlaybackCommand
		)
}

private fun ReaderControllerState.shellCoverReadaloudResetCommand(): ReaderReadaloudPlaybackCommand? =
	ReaderReadaloudPlaybackCommand.StopAndReset.takeIf { chrome.readaloudPlayback.isAvailable }

private fun ReaderControllerState.clearOverlayForShellCoverCommands(): List<ReaderEngineCommand> =
	listOfNotNull(
		ReaderEngineCommand.ClearMediaOverlay.takeIf {
			supportsReaderEngineCapability(ReaderEngineCapability.MediaOverlay) &&
				(whispersync.sync.activeOverlayRequestId != null || activeMediaOverlay != null)
		}
	)

private fun ReaderWhispersyncSessionState.forShellCoverPresentation(): ReaderWhispersyncSessionState {
	val canonicalTerminal = sidecar?.coordinateBasis != null &&
		canonicalGenerationState != ReaderWhispersyncCanonicalGenerationState.Open
	return copy(
		sync = sync.rejectOverlay(null),
		visibleTextRange = null,
		pendingAudioSeek = null,
		playbackIntent = ReaderWhispersyncPlaybackIntent.UserStopped,
		transportPhase = if (canonicalTerminal) {
			ReaderWhispersyncTransportPhase.Failed
		} else {
			ReaderWhispersyncTransportPhase.Unavailable
		},
		preparedVisibleTarget = null,
		playbackStartPending = false,
		stopResetPending = false,
		pendingCausalIntent = null,
		status = if (canonicalTerminal) status else readerWhispersyncReadyStatus(timeline)
	)
}
