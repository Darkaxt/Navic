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
		).applyMediaOverlay(fragment).controller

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
