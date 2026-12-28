package paige.navic.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SmilMediaOverlayFollowTest {
	private fun openedReadaloudController(
		pageBoundary: ReaderWhispersyncPageBoundaryBehavior =
			ReaderWhispersyncPageBoundaryBehavior.TurnPageAutomatically,
		isPlaying: Boolean = true
	): ReaderController {
		val publication = ReaderPublicationIdentity(
			bookId = "narrated-1",
			resourceHref = "narrated.epub",
			kind = ReaderPublicationKind.Readaloud,
			format = ReaderPublicationFormat.Epub
		)
		val opened = ReaderController().open(
			ReaderEngineOpenRequest(
				publication = publication,
				url = "https://appassets.androidplatform.net/reader-cache/narrated-1/narrated.epub",
				mediaOverlayEnabled = true,
				settings = defaultReaderSettings().copy(
					whispersyncPageBoundary = pageBoundary.value
				)
			)
		).controller
		return opened.onReadaloudPlaybackState(
			ReaderReadaloudPlaybackUiState(
				isAvailable = true,
				isPlaying = isPlaying,
				syncEnabled = true
			)
		).controller
	}

	private fun smilFragment(id: String, requestId: Long): ReaderOverlayFragment =
		ReaderOverlayFragment(
			resourceHref = "EPUB/Audio/ch1.mp3",
			fragmentId = id,
			textHref = "EPUB/c1.xhtml",
			clipBeginSeconds = 12.306,
			clipEndSeconds = 16.260,
			overlayRequestId = requestId
		)

	@Test
	fun smilOutsideVisiblePageFollowsToFragmentAndReappliesOnRelocateWhenAutoTurnEnabled() {
		val fragment = smilFragment("s4", requestId = 4L)
		val applied = openedReadaloudController(
			pageBoundary = ReaderWhispersyncPageBoundaryBehavior.TurnPageAutomatically
		).applyMediaOverlay(fragment).controller

		val followStep = applied.onEngineEvent(
			ReaderEngineEvent.MediaOverlayInactive(
				fragmentId = "s4",
				overlayRequestId = 4L,
				reason = "outside-visible-page"
			)
		)
		val nav = assertIs<ReaderEngineCommand.NavigateTo>(followStep.engineCommands.single())
		assertEquals("EPUB/c1.xhtml#s4", nav.locator.href)
		assertEquals("media-overlay-follow", nav.relocationReason)
		assertNull(followStep.readaloudPlaybackCommand)

		// Once the reader lands on the page containing #s4, the fragment is re-applied.
		val relocatedStep = followStep.controller.onEngineEvent(
			ReaderEngineEvent.Relocated(
				locator = ReaderLocator(href = "EPUB/c1.xhtml", pageIndex = 1, pageCount = 2),
				foliateSessionId = "session-1",
				destinationCommitIdentity = ReaderDestinationCommitIdentity("session-1", 2L)
			)
		)
		val reapply = assertIs<ReaderEngineCommand.ApplyMediaOverlay>(relocatedStep.engineCommands.single())
		assertEquals(fragment, reapply.fragment)

		// Engine confirms the highlight on page 2.
		val activeStep = relocatedStep.controller.onEngineEvent(
			ReaderEngineEvent.MediaOverlayActive(fragment = fragment)
		)
		assertEquals(fragment, activeStep.controller.state.activeMediaOverlay)
	}

	@Test
	fun smilOutsideVisiblePagePausesAtPageBoundaryWhenPauseSettingActive() {
		val fragment = smilFragment("s4", requestId = 4L)
		val applied = openedReadaloudController(
			pageBoundary = ReaderWhispersyncPageBoundaryBehavior.PauseAtVisiblePageEnd
		).marked(smilFragment("s3", requestId = 3L)).applyMediaOverlay(fragment).controller

		val pauseStep = applied.onEngineEvent(
			ReaderEngineEvent.MediaOverlayInactive(
				fragmentId = "s4",
				overlayRequestId = 4L,
				reason = "outside-visible-page"
			)
		)
		assertTrue(pauseStep.engineCommands.isEmpty())
		assertEquals(ReaderReadaloudPlaybackCommand.Pause, pauseStep.readaloudPlaybackCommand)
		assertNull(pauseStep.controller.state.activeMediaOverlay)
	}

	@Test
	fun playAfterThePauseAtThePagesEndMarksTheWaitingSentenceAndDoesNotPauseAgain() {
		val fragment = smilFragment("s4", requestId = 4L)
		val paused = openedReadaloudController(
			pageBoundary = ReaderWhispersyncPageBoundaryBehavior.PauseAtVisiblePageEnd
		).marked(smilFragment("s3", requestId = 3L))
			.applyMediaOverlay(fragment).controller
			.refused(fragment).controller
			.playing(false).controller
		val resumed = paused.turnedByHand().playing(true)
		assertEquals(
			listOf<ReaderEngineCommand>(ReaderEngineCommand.ApplyMediaOverlay(fragment)),
			resumed.engineCommands
		)
		assertTrue(resumed.controller.playing(true).engineCommands.isEmpty(), "Play applies it once.")

		// Still on another page: the narration goes on, also at the next sentence.
		val elsewhere = resumed.controller.refused(fragment)
		assertNull(elsewhere.readaloudPlaybackCommand)
		val next = smilFragment("s5", requestId = 5L)
		assertNull(elsewhere.controller.applyMediaOverlay(next).controller.refused(next).readaloudPlaybackCommand)
	}

	@Test
	fun aSentenceSoughtWhilePausedIsFollowedOnPlay() {
		val fragment = smilFragment("s4", requestId = 4L)
		val sought = openedReadaloudController(isPlaying = false)
			.applyMediaOverlay(fragment).controller
			.refused(fragment)
		assertTrue(sought.engineCommands.isEmpty())

		val resumed = sought.controller.playing(true)
		assertEquals(
			listOf<ReaderEngineCommand>(ReaderEngineCommand.ApplyMediaOverlay(fragment)),
			resumed.engineCommands
		)
		val follow = resumed.controller.refused(fragment)
		assertIs<ReaderEngineCommand.NavigateTo>(follow.engineCommands.single())
	}

	@Test
	fun playAfterAPageTurnedByHandNeverPullsTheReaderBack() {
		val turnPages = ReaderWhispersyncPageBoundaryBehavior.TurnPageAutomatically
		val fragment = smilFragment("s2", requestId = 2L)
		val marked = openedReadaloudController(pageBoundary = turnPages, isPlaying = false).marked(fragment)
		val sought = openedReadaloudController(pageBoundary = turnPages, isPlaying = false)
			.applyMediaOverlay(fragment).controller.refused(fragment).controller
		listOf(
			marked.turnedByHand(),
			sought.turnedByHand(),
			// The player announced the sentence again while the page was still turning.
			marked.turnedByHand(whileTurning = { marked(fragment) })
		).forEach { turned ->
			val resumed = turned.playing(true)
			assertEquals(listOf<ReaderEngineCommand>(ReaderEngineCommand.ApplyMediaOverlay(fragment)), resumed.engineCommands)
			val refused = resumed.controller.refused(fragment)
			assertTrue(refused.engineCommands.isEmpty())
			assertNull(refused.readaloudPlaybackCommand)

			// The next sentence is followed again.
			val next = smilFragment("s3", requestId = 3L)
			assertNull(resumed.controller.state.whispersync.pendingCausalIntent, "The turn has settled.")
			val follow = refused.controller.applyMediaOverlay(next).controller.refused(next)
			assertIs<ReaderEngineCommand.NavigateTo>(follow.engineCommands.single())
		}
	}

	@Test
	fun playMarksTheSentenceAPageTurnTookTheMarkFrom() {
		val fragment = smilFragment("s2", requestId = 2L)
		val turned = ReaderWhispersyncReducer.reserveUserNavigation(
			openedReadaloudController(isPlaying = false).marked(fragment)
		)
		assertNull(turned.state.activeMediaOverlay)
		assertEquals(fragment, turned.state.unmarkedMediaOverlay)
	}

	@Test
	fun aNewSentenceOrTheEndOfOneReplacesTheWaitingSentence() {
		val fragment = smilFragment("s4", requestId = 4L)
		val waiting = openedReadaloudController(isPlaying = false)
			.applyMediaOverlay(fragment).controller
			.refused(fragment).controller
		assertEquals(fragment, waiting.state.unmarkedMediaOverlay)
		assertTrue(waiting.clearMediaOverlay().controller.playing(true).engineCommands.isEmpty())
		assertNull(waiting.applyMediaOverlay(smilFragment("s5", requestId = 5L)).controller.state.unmarkedMediaOverlay)
	}

	/** A page turn as the reader reports it: reserved, relocated, and then its visible text. */
	private fun ReaderController.turnedByHand(
		whileTurning: ReaderController.() -> ReaderController = { this }
	): ReaderController {
		val reserved = ReaderWhispersyncReducer
			.reserveUserNavigation(this, requiresPageTurnSettlement = false)
			.whileTurning()
		val sequence = reserved.state.whispersync.pendingCausalIntent?.sequence
		val destination = ReaderDestinationCommitIdentity("session-1", 2L)
		return reserved.onEngineEvent(
			ReaderEngineEvent.Relocated(
				locator = ReaderLocator(href = "EPUB/c1.xhtml", pageIndex = 1, pageCount = 2),
				foliateSessionId = "session-1",
				causalSequence = sequence,
				destinationCommitIdentity = destination
			)
		).controller.onEngineEvent(
			ReaderEngineEvent.VisibleTextRange(
				textHref = "EPUB/c1.xhtml",
				visibleStart = 100,
				visibleEnd = 200,
				causalSequence = sequence,
				destinationCommitIdentity = destination
			)
		).controller
	}

	private fun ReaderController.marked(fragment: ReaderOverlayFragment): ReaderController =
		applyMediaOverlay(fragment).controller
			.onEngineEvent(ReaderEngineEvent.MediaOverlayActive(fragment = fragment)).controller

	private fun ReaderController.refused(fragment: ReaderOverlayFragment): ReaderControllerStep =
		onEngineEvent(
			ReaderEngineEvent.MediaOverlayInactive(
				fragmentId = fragment.fragmentId,
				overlayRequestId = fragment.overlayRequestId,
				reason = "outside-visible-page"
			)
		)

	@Test
	fun narrationHeldWhileThePagesArePreparedAgainReadsOnOnceTheyAreReady() {
		val held = ReaderCoordinator(controller = openedReadaloudController().marked(smilFragment("s1", requestId = 1L)))
			.dispatch { onWhispersyncPageReadiness("blocking-initial-preparation") }
		assertEquals(ReaderReadaloudPlaybackCommand.Pause, held.readaloudPlaybackCommand)
		val paused = held.coordinator.dispatch { playing(false) }.coordinator

		val released = paused.dispatch { onWhispersyncPageReadiness(null) }
		assertEquals(ReaderReadaloudPlaybackCommand.Play, released.readaloudPlaybackCommand)
		assertNull(released.whispersyncAudioSeekTarget)
		assertNull(released.coordinator.dispatch { onWhispersyncPageReadiness(null) }.readaloudPlaybackCommand)

		// A page turned by hand meanwhile pauses it, as at any other time.
		val turned = paused.dispatch { onViewerAction(ReaderViewerAction.TurnPage(ReaderPageTurnDirection.Next)) }
		assertNull(turned.coordinator.dispatch { onWhispersyncPageReadiness(null) }.readaloudPlaybackCommand)
	}

	@Test
	fun pauseOrStopPressedBeforeThePlayerReportsTheHoldIsKept() {
		listOf(
			ReaderReadaloudPlaybackCommand.Pause,
			ReaderReadaloudPlaybackCommand.StopAndReset,
			ReaderReadaloudPlaybackCommand.SetSyncEnabled(false)
		).forEach { command ->
			val held = ReaderCoordinator(controller = openedReadaloudController())
				.dispatch { onWhispersyncPageReadiness("blocking-initial-preparation") }.coordinator
			val pressed = held.dispatch { onNarrationRequest(command) }.coordinator
				// The player's last report from before the pause arrives late.
				.dispatch { playing(true) }.coordinator
				.dispatch { playing(false) }.coordinator
			val released = pressed.dispatch { onWhispersyncPageReadiness(null) }
			assertNull(released.readaloudPlaybackCommand, "$command")

			// Playing on later and another hold work as before.
			val next = released.coordinator.dispatch { playing(true) }.coordinator
				.dispatch { onWhispersyncPageReadiness("blocking-profile-regeneration") }.coordinator
				.dispatch { onWhispersyncPageReadiness(null) }
			assertEquals(ReaderReadaloudPlaybackCommand.Play, next.readaloudPlaybackCommand)
		}
	}

	@Test
	fun aRequestAfterTheHoldHasPausedThePlayerCounts() {
		val held = ReaderCoordinator(controller = openedReadaloudController())
			.dispatch { onWhispersyncPageReadiness("blocking-initial-preparation") }.coordinator
			.dispatch { playing(false) }.coordinator
		val paused = held.dispatch { onNarrationRequest(ReaderReadaloudPlaybackCommand.Pause) }.coordinator
		assertNull(paused.dispatch { onWhispersyncPageReadiness(null) }.readaloudPlaybackCommand)

		// Play from a headset meanwhile takes the pause back; the hold stops it until the page is ready.
		val played = paused.dispatch { onNarrationRequest(ReaderReadaloudPlaybackCommand.Play) }.coordinator
			.dispatch { playing(true) }
		assertEquals(ReaderReadaloudPlaybackCommand.Pause, played.readaloudPlaybackCommand)
		val released = played.coordinator.dispatch { playing(false) }.coordinator
			.dispatch { onWhispersyncPageReadiness(null) }
		assertEquals(ReaderReadaloudPlaybackCommand.Play, released.readaloudPlaybackCommand)
	}

	@Test
	fun pausedNarrationStaysPausedWhenThePagesArePreparedAgain() {
		val held = ReaderCoordinator(controller = openedReadaloudController(isPlaying = false))
			.dispatch { onWhispersyncPageReadiness("blocking-initial-preparation") }
		assertNull(held.readaloudPlaybackCommand)
		assertNull(held.coordinator.dispatch { onWhispersyncPageReadiness(null) }.readaloudPlaybackCommand)
	}

	private fun ReaderController.playing(isPlaying: Boolean): ReaderControllerStep =
		onReadaloudPlaybackState(
			ReaderReadaloudPlaybackUiState(isAvailable = true, isPlaying = isPlaying, syncEnabled = true)
		)

	@Test
	fun smilOutsideVisiblePageDoesNotFollowWhenUserJustTurnedPage() {
		val fragment = smilFragment("s4", requestId = 4L)
		val turned = openedReadaloudController(
			pageBoundary = ReaderWhispersyncPageBoundaryBehavior.TurnPageAutomatically
		).onViewerAction(ReaderViewerAction.TurnPage(ReaderPageTurnDirection.Next)).controller
		val applied = turned.applyMediaOverlay(fragment).controller

		val inactiveStep = applied.onEngineEvent(
			ReaderEngineEvent.MediaOverlayInactive(
				fragmentId = "s4",
				overlayRequestId = 4L,
				reason = "outside-visible-page"
			)
		)
		assertTrue(inactiveStep.engineCommands.isEmpty())
		assertNull(inactiveStep.readaloudPlaybackCommand)
	}

	@Test
	fun smilMissingFragmentElementIsRefusedWithoutErrorOrNavigation() {
		val fragment = smilFragment("does-not-exist", requestId = 9L)
		val applied = openedReadaloudController(
			pageBoundary = ReaderWhispersyncPageBoundaryBehavior.TurnPageAutomatically
		).applyMediaOverlay(fragment).controller

		val refusedStep = applied.onEngineEvent(
			ReaderEngineEvent.MediaOverlayInactive(
				fragmentId = "does-not-exist",
				overlayRequestId = 9L,
				reason = "missing-fragment-element"
			)
		)
		assertTrue(refusedStep.engineCommands.isEmpty())
		assertNull(refusedStep.readaloudPlaybackCommand)
		assertNull(refusedStep.controller.state.errorMessage)
		assertNull(refusedStep.controller.state.activeMediaOverlay)
	}
}
