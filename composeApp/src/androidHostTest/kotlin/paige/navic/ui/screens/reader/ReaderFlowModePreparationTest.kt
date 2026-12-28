package paige.navic.ui.screens.reader

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import paige.navic.reader.ReaderAnimationLevelBasic
import paige.navic.reader.ReaderAnimationLevelMagic
import paige.navic.reader.ReaderAnimationLevelModerate
import paige.navic.reader.ReaderAnimationLevelNone
import paige.navic.reader.ReaderDirectionLtr
import paige.navic.reader.ReaderDirectionRtl
import paige.navic.reader.ReaderDragAnimationCanvas
import paige.navic.reader.ReaderFlowPaged
import paige.navic.reader.ReaderFlowPagedVertical
import paige.navic.reader.ReaderFlowScrolled
import paige.navic.reader.ReaderFlowScrolledGaps
import paige.navic.reader.ReaderPageInteractionState
import paige.navic.reader.ReaderPagePreparationPhase
import paige.navic.reader.ReaderPagePreparationPresentation
import paige.navic.reader.ReaderPagePreparationState
import paige.navic.reader.ReaderPageReadinessState
import paige.navic.reader.ReaderPageRendererReadinessState
import paige.navic.reader.ReaderPaginationProfileStatus
import paige.navic.reader.ReaderPublicationFormat
import paige.navic.reader.ReaderSettings
import paige.navic.reader.normalizedReaderDragAnimationMode
import paige.navic.reader.readerPageCurlSupportedForFlow
import paige.navic.reader.readerPagePreparationState
import paige.navic.reader.readerPageTurnContentReadyKey
import paige.navic.reader.readerPagedLayoutShowsTwoPages
import paige.navic.reader.readerScrolledFlowSupportedForFlow
import paige.navic.reader.withReaderAnimationLevel

class ReaderFlowModePreparationTest {
	@Test
	fun onlyHorizontalPagedReflowableModesEnableCurlPreparationInBothOrientationsAndDirections() {
		val allModes = listOf(
			ReaderFlowPaged,
			ReaderFlowPagedVertical,
			ReaderFlowScrolled,
			ReaderFlowScrolledGaps
		)
		val allDirections = listOf(ReaderDirectionLtr, ReaderDirectionRtl)
		val allAnimations = listOf(
			ReaderAnimationLevelNone,
			ReaderAnimationLevelBasic,
			ReaderAnimationLevelModerate,
			ReaderAnimationLevelMagic
		)
		val orientations = listOf(
			"portrait" to (412f to 915f),
			"landscape" to (1280f to 800f)
		)

		for (mode in allModes) {
			for (direction in allDirections) {
				for (animation in allAnimations) {
					val settings = ReaderSettings(
						flowMode = mode,
						paged = mode != ReaderFlowScrolled && mode != ReaderFlowScrolledGaps,
						direction = direction
					).withReaderAnimationLevel(animation)
					val curlSupported = readerPageCurlSupportedForFlow(
						publicationFormat = ReaderPublicationFormat.Epub,
						flowMode = settings.flowMode,
						paged = settings.paged
					)
					val canvasEnabled = curlSupported &&
						normalizedReaderDragAnimationMode(settings.dragAnimationMode) ==
						ReaderDragAnimationCanvas

					for ((orientationLabel, dims) in orientations) {
						val twoPages = readerPagedLayoutShowsTwoPages(settings, dims.first, dims.second)
						if (mode == ReaderFlowPaged) {
							assertTrue(curlSupported, "$mode/$direction/$animation/$orientationLabel should support curl")
							assertEquals(
								animation != ReaderAnimationLevelNone,
								canvasEnabled,
								"$mode/$direction/$animation/$orientationLabel canvas state"
							)
							if (orientationLabel == "landscape") {
								assertTrue(twoPages, "landscape $mode should allow spread")
							}
						} else {
							assertFalse(curlSupported, "$mode/$direction/$animation/$orientationLabel must not support curl")
							assertFalse(canvasEnabled, "$mode/$direction/$animation/$orientationLabel must not enable canvas")
							assertFalse(twoPages, "$mode/$direction/$animation/$orientationLabel is never a spread")
						}
					}
				}
			}
		}
	}

	@Test
	fun verticalAndStripModesOpenWithoutPaginationProfileOrRasterPreparation() {
		val nonCurlModes = listOf(
			ReaderFlowPagedVertical,
			ReaderFlowScrolled,
			ReaderFlowScrolledGaps
		)
		val emptyProfile = ReaderPaginationProfileStatus()
		val idleRaster = readerPagePreparationState(
			phase = ReaderPagePreparationPhase.Idle,
			requiredCount = 0,
			completedCount = 0,
			interactiveRequiredCount = 0,
			interactiveCompletedCount = 0,
			readiness = ReaderPageReadinessState(
				interaction = ReaderPageInteractionState.BlockingInitialPreparation
			)
		)

		for (mode in nonCurlModes) {
			val curlSupported = readerPageCurlSupportedForFlow(
				publicationFormat = ReaderPublicationFormat.Epub,
				flowMode = mode,
				paged = mode == ReaderFlowPagedVertical
			)
			assertFalse(curlSupported)
			assertNull(
				readerPageTurnContentReadyKey(
					profile = emptyProfile,
					requiresPaginationProfile = curlSupported,
					publicationReady = false
				),
				"$mode waits until publicationReady"
			)
			val readyKey = readerPageTurnContentReadyKey(
				profile = emptyProfile,
				requiresPaginationProfile = curlSupported,
				publicationReady = true
			)
			assertNotNull(readyKey, "$mode becomes ready on publicationReady without pagination profile")

			val merged = readerMergedPagePreparationState(
				pageTurnCanvasEnabled = false,
				pageTurnContentReady = true,
				rasterState = idleRaster,
				rendererState = ReaderPageRendererReadinessState()
			)
			assertEquals(ReaderPagePreparationPhase.Ready, merged.phase, "$mode phase")
			assertEquals(ReaderPagePreparationPresentation.Hidden, merged.presentation, "$mode presentation")
			assertTrue(merged.interactiveReady, "$mode interactiveReady")
		}
	}

	@Test
	fun readerRootGatesCanvasAndContentReadyOnHorizontalPagedFlow() {
		val root = File("src/commonMain/kotlin/paige/navic/ui/screens/reader/ReaderRoot.kt").readText()
		assertContains(root, "readerPageCurlSupportedForFlow(")
		assertContains(root, "pageTurnCanvasEnabled = horizontalPagedCurlSupported &&")
		assertContains(root, "requiresPaginationProfile = horizontalPagedCurlSupported")
		assertContains(root, "publicationReady = controllerState.publicationReady")
	}

	@Test
	fun layoutReviewCardDoesNotAppearWhenNewModePreparesNoPages() {
		val ready = readerMergedPagePreparationState(
			pageTurnCanvasEnabled = false,
			pageTurnContentReady = true,
			rasterState = ReaderPagePreparationState(),
			rendererState = ReaderPageRendererReadinessState()
		)
		val nonPreparing = readerLayoutReviewPreparationState(
			state = ready,
			layoutReviewHold = true,
			pageTurnCanvasEnabled = false
		)
		assertFalse(nonPreparing.layoutReviewPending)
		assertEquals(ReaderPagePreparationPresentation.Hidden, nonPreparing.presentation)

		val preparing = readerLayoutReviewPreparationState(
			state = ready,
			layoutReviewHold = true,
			pageTurnCanvasEnabled = true
		)
		assertTrue(preparing.layoutReviewPending)
		assertEquals(ReaderPagePreparationPresentation.Compact, preparing.presentation)
	}

	@Test
	fun stripModeLeavesTouchStreamToWebViewWhilePagedModesKeepHostIntercept() {
		// In strip modes without the cover, the WebView owns the touch stream for native scroll/fling.
		assertFalse(readerLegacyHostInterceptsPointerOnDown(shellCoverVisible = false, scrolledFlow = true))
		assertFalse(readerLegacyHostHandlesReadableSwipe(shellCoverVisible = false, scrolledFlow = true))

		// Shell cover still handles swipes even if the underlying flow is scrolled.
		assertFalse(readerLegacyHostInterceptsPointerOnDown(shellCoverVisible = true, scrolledFlow = true))
		assertTrue(readerLegacyHostHandlesReadableSwipe(shellCoverVisible = true, scrolledFlow = true))

		// Paged modes (LTR, RTL, vertical) keep their existing host intercept and swipe handling.
		assertTrue(readerLegacyHostInterceptsPointerOnDown(shellCoverVisible = false, scrolledFlow = false))
		assertTrue(readerLegacyHostHandlesReadableSwipe(shellCoverVisible = false, scrolledFlow = false))
	}

	@Test
	fun stripModeTouchesGoStraightToThePageUnderTheCurlSurface() {
		val host = File(
			"src/androidMain/kotlin/paige/navic/ui/screens/reader/KomikkuReaderNativeFrameHost.android.kt"
		).readText().replace("\r\n", "\n")
		val dispatch = host
			.substringAfter("override fun dispatchTouchEvent(event: MotionEvent): Boolean {")
			.substringBefore("private fun dispatchLegacyReaderPointerEvent(")
		assertContains(
			dispatch,
			"!readerLegacyHostHandlesReadableSwipe(shellCoverVisible, scrolledFlow) ->\n" +
				"\t\t\t\t\tReaderPagePhysicalDispatchMode.ScrolledContent"
		)
		val scrolled = host
			.substringAfter("private fun dispatchScrolledContentPointerEvent(")
			.substringBefore("private fun observeLegacyReaderPointerEvent(")
		assertContains(scrolled, "viewerContentContainer.dispatchTouchEvent(event)")
		assertFalse(scrolled.contains("super.dispatchTouchEvent"))
		// A page that declines DOWN must not end the stream: its UP would never arrive.
		assertContains(scrolled, "\n\t\treturn true\n")
	}

	@Test
	fun onlyReflowableBooksTakeTheScrollingModes() {
		val reflowable = setOf(
			ReaderPublicationFormat.Epub,
			ReaderPublicationFormat.Azw3,
			ReaderPublicationFormat.Mobi,
			ReaderPublicationFormat.Fb2
		)
		for (format in ReaderPublicationFormat.entries) {
			for (flow in listOf(ReaderFlowScrolled, ReaderFlowScrolledGaps)) {
				assertEquals(
					format in reflowable,
					readerScrolledFlowSupportedForFlow(format, flow, paged = false),
					"$format $flow"
				)
			}
			for (flow in listOf(ReaderFlowPaged, ReaderFlowPagedVertical)) {
				assertFalse(readerScrolledFlowSupportedForFlow(format, flow, paged = true), "$format $flow")
			}
		}
		val root = File("src/commonMain/kotlin/paige/navic/ui/screens/reader/ReaderRoot.kt").readText()
		assertContains(root, "scrolledFlow = readerScrolledFlowSupportedForFlow(")
	}
}
