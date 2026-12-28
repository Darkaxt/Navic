package paige.navic.ui.screens.reader

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.webkit.WebView
import paige.navic.reader.AndroidReaderIllustrationStorage
import kotlin.math.roundToInt
import android.widget.FrameLayout
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import karacken.curl.PageChange
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import java.util.UUID
import paige.navic.reader.ReaderBookPreparationProgress
import paige.navic.reader.ReaderLivingPlateLoopsPaused
import paige.navic.reader.ReaderPreparationOrientation
import paige.navic.reader.ReaderPageBitmapQuality
import paige.navic.reader.ReaderPublicationCachePathPrefix
import paige.navic.reader.ReaderPageDragPreviewPhase
import paige.navic.reader.ReaderPageGestureLifecycle
import paige.navic.reader.ReaderPageGestureTerminalOutcome
import paige.navic.reader.ReaderPageInteractionState
import paige.navic.reader.ReaderPageLifecycleCancellationReason
import paige.navic.reader.ReaderPageOperationPolicy
import paige.navic.reader.ReaderPagePointerOwnership
import paige.navic.reader.ReaderPagePointerRoute
import paige.navic.reader.ReaderPagePointerRouter
import paige.navic.reader.ReaderPagePreparationPresentation
import paige.navic.reader.ReaderPagePreparationPhase
import paige.navic.reader.ReaderPagePreparationState
import paige.navic.reader.ReaderPageTurnSettlementAck
import paige.navic.reader.ReaderPageReadinessState
import paige.navic.reader.ReaderPageRendererReadinessState
import paige.navic.reader.ReaderPageCurlTurnPhase
import paige.navic.reader.ReaderPageTurnDirection
import paige.navic.reader.ReaderPageTurnPhysicalDirection
import paige.navic.reader.ReaderRendererBusyFeedbackMaximumMillis
import paige.navic.reader.ReaderTapZoneAction
import paige.navic.reader.ReaderTextureDeckState
import paige.navic.reader.ReaderWebRuntime
import paige.navic.reader.ReaderWhispersyncAnchorReceipt
import paige.navic.reader.ReaderWordSyncFlowClock
import paige.navic.reader.ReaderWhispersyncCueMapHoldOutcome
import paige.navic.reader.ReaderWhispersyncCueMapState
import paige.navic.reader.ReaderWhispersyncHighlightPaint
import paige.navic.reader.normalizeReaderPageBitmapQuality
import paige.navic.reader.readerNativeReaderSwipeAction
import paige.navic.reader.readerPageGestureShouldShowBusyFeedback
import paige.navic.reader.readerPagePreparationState
import paige.navic.reader.readerPageOperationPolicy
import paige.navic.reader.readerPublicationCacheRoot
import paige.navic.reader.readerRendererBusyFeedbackCanStartMinimumTimer
import paige.navic.reader.readerRendererBusyFeedbackReadyDelayMillis
import paige.navic.reader.readerShellCoverSwipeAction
import paige.navic.reader.readerTapZonePageTurnDirectionFor
import paige.navic.reader.withRendererReadiness
import paige.navic.util.core.Logger
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private const val KomikkuReaderNativeFrameHostTag = "KomikkuReaderNativeFrameHost"
private const val PageTurnPrewarmRequiredStableFrames = 2
private const val AndroidGestureDoubleTapMinTimeMillis = 40L
private const val ShellCoverSwipeExitDurationMs = 180L
private val ReaderPageDiagnosticSessionIds = AtomicLong()

internal class ReaderPassiveRasterRendererLossFence {
	private var currentIdentity: Any? = null

	fun replace(identity: Any) {
		currentIdentity = identity
	}

	fun isCurrent(identity: Any): Boolean = currentIdentity === identity

	fun clear() {
		currentIdentity = null
	}
}

internal data class ReaderNativePresentationLayerVisibility(
	val shellCover: Boolean,
	val preparationShield: Boolean
)

internal class ReaderStartupShellHandoffGate {
	private var nextAttempt = 0L
	private var activeAttempt: Long? = null
	private var eligible = true
	private var preparedHandoff = false

	val attemptInFlight: Boolean
		get() = activeAttempt != null

	fun consumesCanvasShellPageAction(
		shellVisible: Boolean,
		canvasEnabled: Boolean
	): Boolean = (eligible || preparedHandoff) && shellVisible && canvasEnabled

	fun beginAttempt(
		shellVisible: Boolean,
		canvasEnabled: Boolean,
		rasterPhase: ReaderPagePreparationPhase,
		textureDeck: ReaderTextureDeckState
	): Long? {
		if (
			!eligible ||
			activeAttempt != null ||
			!shellVisible ||
			!canvasEnabled ||
			rasterPhase != ReaderPagePreparationPhase.Ready ||
			textureDeck != ReaderTextureDeckState.Ready
		) {
			return null
		}
		val attempt = Math.incrementExact(nextAttempt)
		nextAttempt = attempt
		activeAttempt = attempt
		return attempt
	}

	fun completeAttempt(
		attempt: Long,
		shellVisible: Boolean,
		canvasEnabled: Boolean,
		rasterPhase: ReaderPagePreparationPhase,
		textureDeck: ReaderTextureDeckState,
		presentationCommitted: Boolean = true,
		onPrepared: () -> Unit,
		onRejected: () -> Unit
	) {
		if (activeAttempt != attempt) return
		activeAttempt = null
		val current = presentationCommitted &&
			eligible &&
			shellVisible &&
			canvasEnabled &&
			rasterPhase == ReaderPagePreparationPhase.Ready &&
			textureDeck == ReaderTextureDeckState.Ready
		if (!current) {
			onRejected()
			return
		}
		eligible = false
		preparedHandoff = true
		onPrepared()
	}

	fun rejectAttempt(attempt: Long) {
		if (activeAttempt == attempt) activeAttempt = null
	}

	fun consumePreparedHandoff(): Boolean {
		eligible = false
		if (!preparedHandoff) return false
		preparedHandoff = false
		return true
	}

	fun resetForNewViewer() {
		activeAttempt = null
		eligible = true
		preparedHandoff = false
	}

	fun close() {
		activeAttempt = null
		eligible = false
		preparedHandoff = false
	}
}

internal class ReaderRetainedValidatedPresentationOwnership {
	private var retainedRendererPresentation = false

	fun onRendererReadinessChanged(textureDeck: ReaderTextureDeckState) {
		retainedRendererPresentation = when (textureDeck) {
			ReaderTextureDeckState.Ready -> true
			ReaderTextureDeckState.Preparing,
			ReaderTextureDeckState.Settling -> retainedRendererPresentation
			ReaderTextureDeckState.Empty,
			ReaderTextureDeckState.Failed -> false
		}
	}

	fun hasPresentation(staticRasterShieldOwnership: Boolean): Boolean =
		retainedRendererPresentation || staticRasterShieldOwnership
}

internal fun readerWhispersyncAuthorityRestorationRequested(
	previousActive: Boolean,
	previousAnchorAvailable: Boolean,
	active: Boolean,
	anchorAvailable: Boolean
): Boolean =
	active &&
		!anchorAvailable &&
		(!previousActive || previousAnchorAvailable)

internal fun readerMergedPagePreparationState(
	pageTurnCanvasEnabled: Boolean,
	pageTurnContentReady: Boolean,
	rasterState: ReaderPagePreparationState,
	rendererState: ReaderPageRendererReadinessState
): ReaderPagePreparationState = when {
	!pageTurnContentReady -> readerPagePreparationState(
		phase = ReaderPagePreparationPhase.Idle,
		requiredCount = 0,
		completedCount = 0,
		interactiveRequiredCount = 0,
		interactiveCompletedCount = 0,
		readiness = ReaderPageReadinessState(
			interaction = ReaderPageInteractionState.BlockingInitialPreparation
		)
	)
	pageTurnCanvasEnabled -> rasterState.withRendererReadiness(rendererState)
	else -> readerPagePreparationState(
		phase = ReaderPagePreparationPhase.Ready,
		requiredCount = 0,
		completedCount = 0,
		interactiveRequiredCount = 0,
		interactiveCompletedCount = 0,
		readiness = ReaderPageReadinessState(
			textureDeck = ReaderTextureDeckState.Ready,
			interaction = ReaderPageInteractionState.Ready
		)
	)
}

/**
 * While a settings change of a readable page is being applied, the live page stays visible (#50):
 * its intermediate relocations must not flash the preparation screen. Once applied, regenerating
 * pages blocks browsing and so shows the whole preparation screen. Failures keep their own presentation.
 */
internal fun readerLayoutRegenerationPreparationState(
	state: ReaderPagePreparationState,
	regeneratingReadableLayout: Boolean
): ReaderPagePreparationState =
	if (
		regeneratingReadableLayout &&
		state.presentation == ReaderPagePreparationPresentation.Cover &&
		state.phase != ReaderPagePreparationPhase.Failed &&
		state.readiness.interaction != ReaderPageInteractionState.Failed
	) {
		state.copy(presentation = ReaderPagePreparationPresentation.Compact)
	} else {
		state
	}

/**
 * While a layout change awaits review the live page stays visible with the "Keep layout" card
 * and no preparation runs; turns stay blocked until the reader keeps it.
 */
internal fun readerLayoutReviewPreparationState(
	state: ReaderPagePreparationState,
	layoutReviewHold: Boolean,
	pageTurnCanvasEnabled: Boolean = true
): ReaderPagePreparationState =
	if (layoutReviewHold && pageTurnCanvasEnabled && state.phase != ReaderPagePreparationPhase.Failed) {
		state.copy(
			presentation = ReaderPagePreparationPresentation.Compact,
			layoutReviewPending = true
		)
	} else {
		state
	}

internal fun readerNativePresentationLayerVisibility(
	shellCoverVisible: Boolean,
	pagePreparationCoverVisible: Boolean,
	hasValidatedRasterPresentation: Boolean
): ReaderNativePresentationLayerVisibility {
	// Opening preparation is its own screen between launch and the book: the neutral shield with
	// the centred progress card replaces the publication cover until the first pages are ready.
	val preparationShield = pagePreparationCoverVisible && !hasValidatedRasterPresentation
	return ReaderNativePresentationLayerVisibility(
		shellCover = shellCoverVisible && !preparationShield,
		preparationShield = preparationShield
	)
}

internal fun dispatchClaimedReaderPageCurlEvent(
	event: MotionEvent,
	dispatch: (MotionEvent) -> ReaderPageCurlDispatchResult
): ReaderPageCurlDispatchResult {
	if (event.actionMasked != MotionEvent.ACTION_UP) return dispatch(event)
	val moveEvent = MotionEvent.obtain(event)
	moveEvent.action = MotionEvent.ACTION_MOVE
	return try {
		when (val moveResult = dispatch(moveEvent)) {
			ReaderPageCurlDispatchResult.Accepted -> dispatch(event)
			ReaderPageCurlDispatchResult.TerminalPublished -> moveResult
		}
	} finally {
		moveEvent.recycle()
	}
}

@Composable
actual fun KomikkuReaderNativeFrameHost(
	navigator: KomikkuReaderNavigator,
	navigationOverlayVisible: Boolean,
	chromeOverlayVisible: Boolean,
	shellCoverVisible: Boolean,
	shellCoverUrl: String?,
	shellCoverTitle: String,
	coverBackdropEnabled: Boolean,
	backCoverTint: String?,
	viewerKey: ReaderViewerKey,
	grayscaleEnabled: Boolean,
	invertedColors: Boolean,
	verticalPageDragPreview: Boolean,
	scrolledFlow: Boolean,
	pageTurnCanvasEnabled: Boolean,
	livingPlatesEnabled: Boolean,
	livingAdvancedEnabled: Boolean,
	pageTurnReadingDirection: String?,
	pageTurnBitmapQuality: String?,
	pageCacheScope: String?,
	pageCacheLayouts: String?,
	pageTurnSnapshotKey: Int,
	pageTurnLayoutKey: Int,
	pageTurnContentReadyKey: String?,
	pageTurnPaginationStatus: String?,
	pageTurnVisualPageIndex: Int?,
	pageTurnVisualLocationReason: String?,
	pageTurnFoliateSessionId: String?,
	pageTurnSettlementAck: ReaderPageTurnSettlementAck?,
	whispersyncOverlayActive: Boolean,
	whispersyncAnchorReceipt: ReaderWhispersyncAnchorReceipt?,
	whispersyncFlowClock: ReaderWordSyncFlowClock?,
	whispersyncHighlight: ReaderWhispersyncHighlightPaint,
	whispersyncCueMapState: ReaderWhispersyncCueMapState,
	onWhispersyncCueMapHoldOutcome: (Int, ReaderWhispersyncCueMapHoldOutcome) -> Unit,
	onWhispersyncCueMapSeekRequested: (Int) -> Unit,
	pagePreparationCoverVisible: Boolean,
	pageOperationPolicy: ReaderPageOperationPolicy,
	pagePreparationRetryKey: Int,
	onPagePreparationStateChange: (ReaderPagePreparationState) -> Unit,
	bookPreparationActive: Boolean,
	bookPreparationRetryKey: Int,
	bookPreparationAlternate: ReaderPreparationOrientation?,
	onBookPreparationProgress: (ReaderBookPreparationProgress) -> Unit,
	onStartupShellPrepared: () -> Unit,
	onViewerAction: (KomikkuNavigationRegion) -> Unit,
	onPageTurnBoundary: (ReaderPageTurnDirection) -> Unit,
	onPageCurlTurnPhase: (ReaderPageCurlTurnPhase) -> Unit,
	onReadableDragPreview: (deltaX: Float, deltaY: Float, viewWidth: Int, viewHeight: Int, phase: ReaderPageDragPreviewPhase) -> Unit,
	onContentLongPress: (x: Float, y: Float, width: Int, height: Int) -> Unit,
	modifier: Modifier,
	viewerContent: @Composable () -> Unit,
	composeOverlay: @Composable () -> Unit
) {
	val currentViewerContent by rememberUpdatedState(viewerContent)
	val currentComposeOverlay by rememberUpdatedState(composeOverlay)
	val currentOnViewerAction by rememberUpdatedState(onViewerAction)
	val currentOnPageTurnBoundary by rememberUpdatedState(onPageTurnBoundary)
	val currentOnPageCurlTurnPhase by rememberUpdatedState(onPageCurlTurnPhase)
	val currentOnReadableDragPreview by rememberUpdatedState(onReadableDragPreview)
	val currentOnContentLongPress by rememberUpdatedState(onContentLongPress)
	val currentOnWhispersyncCueMapHoldOutcome by rememberUpdatedState(onWhispersyncCueMapHoldOutcome)
	val currentOnWhispersyncCueMapSeekRequested by rememberUpdatedState(onWhispersyncCueMapSeekRequested)
	val currentOnPagePreparationStateChange by rememberUpdatedState(onPagePreparationStateChange)
	val currentOnBookPreparationProgress by rememberUpdatedState(onBookPreparationProgress)
	val currentOnStartupShellPrepared by rememberUpdatedState(onStartupShellPrepared)
	var rendererBusyFeedbackToken by remember { mutableLongStateOf(0L) }
	var nativeFrameRoot by remember { mutableStateOf<KomikkuReaderNativeFrameRoot?>(null) }
	val hostedComposeOverlay: @Composable () -> Unit = {
		val rendererBusyFeedbackVisibility = remember { MutableTransitionState(false) }
		var fullyVisibleRejectionToken by remember { mutableLongStateOf(0L) }
		val currentNativeFrameRoot by rememberUpdatedState(nativeFrameRoot)
		val activeToken = rendererBusyFeedbackToken

		LaunchedEffect(activeToken) {
			if (activeToken == 0L) return@LaunchedEffect
			rendererBusyFeedbackVisibility.targetState = true
			while (
				activeToken == rendererBusyFeedbackToken &&
				(
					!rendererBusyFeedbackVisibility.isIdle ||
					!rendererBusyFeedbackVisibility.currentState ||
					!rendererBusyFeedbackVisibility.targetState
				)
			) {
				withFrameNanos { }
			}
			if (activeToken == rendererBusyFeedbackToken) {
				fullyVisibleRejectionToken = activeToken
			}
		}

		LaunchedEffect(activeToken, fullyVisibleRejectionToken) {
			if (!readerRendererBusyFeedbackCanStartMinimumTimer(
					activeRejectionToken = activeToken,
					fullyVisibleRejectionToken = fullyVisibleRejectionToken
				)
			) return@LaunchedEffect

			var elapsedMillis = 0L
			val readyDelayMillis = readerRendererBusyFeedbackReadyDelayMillis(elapsedMillis)
			delay(readyDelayMillis)
			elapsedMillis += readyDelayMillis
			while (
				activeToken == rendererBusyFeedbackToken &&
				fullyVisibleRejectionToken == activeToken &&
				rendererBusyFeedbackVisibility.targetState
			) {
				if (currentNativeFrameRoot?.canAcceptNewPointer() == true) {
					rendererBusyFeedbackVisibility.targetState = false
					return@LaunchedEffect
				}
				if (elapsedMillis >= ReaderRendererBusyFeedbackMaximumMillis) {
					rendererBusyFeedbackVisibility.targetState = false
					return@LaunchedEffect
				}
				val nextDelayMillis = minOf(
					50L,
					ReaderRendererBusyFeedbackMaximumMillis - elapsedMillis
				)
				delay(nextDelayMillis)
				elapsedMillis += nextDelayMillis
			}
		}

		Box(modifier = Modifier.fillMaxSize()) {
			currentComposeOverlay()
		}
		ReaderRendererBusyPopup(
			visibleState = rendererBusyFeedbackVisibility,
			bottomOffset = 96.dp
		)
	}
	val onRendererBusyGestureRejected = {
		rendererBusyFeedbackToken += 1L
	}
	// Window detach tears the native host down irreversibly. Navigation scene changes
	// (for example rotation) can move this content and reattach the same View, so a
	// reattached torn-down root is replaced by a fresh host instead of staying inert.
	var nativeHostGeneration by remember { mutableIntStateOf(0) }

	key(nativeHostGeneration) {
		AndroidView(
			modifier = modifier,
			factory = { context ->
				KomikkuReaderNativeFrameRoot(context).apply {
					nativeFrameRoot = this
					setOnTornDownHostReattached {
						Logger.i(
							KomikkuReaderNativeFrameHostTag,
							"Reader native host reattached after teardown; rebuilding generation=${nativeHostGeneration + 1}"
						)
						nativeHostGeneration += 1
					}
					setOnPagePreparationStateChange { state -> currentOnPagePreparationStateChange(state) }
					setOnStartupShellPrepared { currentOnStartupShellPrepared() }
					setPageOperationPolicy(pageOperationPolicy)
					setViewerContent(viewerKey) { currentViewerContent() }
					setComposeOverlay(hostedComposeOverlay)
					setOnRendererBusyGestureRejected(onRendererBusyGestureRejected)
					setChromeOverlayVisible(chromeOverlayVisible)
					setShellCover(shellCoverVisible, shellCoverUrl, shellCoverTitle, coverBackdropEnabled)
					setViewerLayerPaint(grayscaleEnabled, invertedColors)
					setVerticalPageDragPreview(verticalPageDragPreview)
					setScrolledFlow(scrolledFlow)
					setPageTurnBitmapQuality(pageTurnBitmapQuality)
					setBackCoverTint(backCoverTint)
					setBookPreparation(
						if (bookPreparationActive) { progress -> currentOnBookPreparationProgress(progress) } else null
					)
					setBookPreparationRetryKey(bookPreparationRetryKey)
					setBookPreparationAlternate(bookPreparationAlternate)
					setPageCacheOptions(pageCacheScope, pageCacheLayouts)
					setPageTurnCanvasEnabled(pageTurnCanvasEnabled)
					setLivingPlatesEnabled(livingPlatesEnabled, livingAdvancedEnabled)
					setPageTurnReadingDirection(pageTurnReadingDirection)
					setPageTurnSnapshotKey(pageTurnSnapshotKey, pageTurnLayoutKey)
					setPageTurnContentReadyKey(pageTurnContentReadyKey)
					setPageTurnPaginationStatus(pageTurnPaginationStatus)
					pageTurnFoliateSessionId?.let { sessionId ->
						setPageTurnVisualLocation(
							pageTurnVisualPageIndex,
							pageTurnVisualLocationReason,
							sessionId,
							pageTurnSettlementAck
						)
					}
					setWhispersyncOverlay(
						whispersyncOverlayActive,
						whispersyncAnchorReceipt,
						whispersyncHighlight
					)
					setWhispersyncFlowClock(whispersyncFlowClock)
					setWhispersyncCueMap(
						whispersyncCueMapState,
						onHoldOutcome = { sourceOrdinal, outcome ->
							currentOnWhispersyncCueMapHoldOutcome(sourceOrdinal, outcome)
						},
						onSeekRequested = { sourceOrdinal ->
							currentOnWhispersyncCueMapSeekRequested(sourceOrdinal)
						}
					)
					setPagePreparationCoverVisible(pagePreparationCoverVisible)
					setPagePreparationRetryKey(pagePreparationRetryKey)
					setOnViewerAction { action -> currentOnViewerAction(action) }
					setOnPageTurnBoundary { direction -> currentOnPageTurnBoundary(direction) }
					setOnPageCurlTurnPhase { phase -> currentOnPageCurlTurnPhase(phase) }
					setOnReadableDragPreview { deltaX, deltaY, width, height, phase ->
						currentOnReadableDragPreview(deltaX, deltaY, width, height, phase)
					}
					setOnContentLongPress { x, y, width, height -> currentOnContentLongPress(x, y, width, height) }
				}
			},
			update = { root ->
				root.setOnPagePreparationStateChange { state -> currentOnPagePreparationStateChange(state) }
				root.setOnStartupShellPrepared { currentOnStartupShellPrepared() }
				root.setPageOperationPolicy(pageOperationPolicy)
				root.setNavigation(navigator)
				root.setNavigationOverlayVisible(navigationOverlayVisible)
				root.setChromeOverlayVisible(chromeOverlayVisible)
				root.setShellCover(shellCoverVisible, shellCoverUrl, shellCoverTitle, coverBackdropEnabled)
				root.setViewerLayerPaint(grayscaleEnabled, invertedColors)
				root.setVerticalPageDragPreview(verticalPageDragPreview)
				root.setScrolledFlow(scrolledFlow)
				root.setPageTurnBitmapQuality(pageTurnBitmapQuality)
				root.setBackCoverTint(backCoverTint)
				root.setBookPreparation(
					if (bookPreparationActive) { progress -> currentOnBookPreparationProgress(progress) } else null
				)
				root.setBookPreparationRetryKey(bookPreparationRetryKey)
				root.setBookPreparationAlternate(bookPreparationAlternate)
				root.setPageCacheOptions(pageCacheScope, pageCacheLayouts)
				root.setPageTurnCanvasEnabled(pageTurnCanvasEnabled)
				root.setLivingPlatesEnabled(livingPlatesEnabled, livingAdvancedEnabled)
				root.setPageTurnReadingDirection(pageTurnReadingDirection)
				root.setPageTurnSnapshotKey(pageTurnSnapshotKey, pageTurnLayoutKey)
				root.setPageTurnContentReadyKey(pageTurnContentReadyKey)
				root.setPageTurnPaginationStatus(pageTurnPaginationStatus)
				pageTurnFoliateSessionId?.let { sessionId ->
					root.setPageTurnVisualLocation(
						pageTurnVisualPageIndex,
						pageTurnVisualLocationReason,
						sessionId,
						pageTurnSettlementAck
					)
				}
				root.setWhispersyncOverlay(
					whispersyncOverlayActive,
					whispersyncAnchorReceipt,
					whispersyncHighlight
				)
				root.setWhispersyncFlowClock(whispersyncFlowClock)
				root.setWhispersyncCueMap(
					whispersyncCueMapState,
					onHoldOutcome = { sourceOrdinal, outcome ->
						currentOnWhispersyncCueMapHoldOutcome(sourceOrdinal, outcome)
					},
					onSeekRequested = { sourceOrdinal ->
						currentOnWhispersyncCueMapSeekRequested(sourceOrdinal)
					}
				)
				root.setPagePreparationCoverVisible(pagePreparationCoverVisible)
				root.setPagePreparationRetryKey(pagePreparationRetryKey)
				root.setViewerContent(viewerKey) { currentViewerContent() }
				root.setComposeOverlay(hostedComposeOverlay)
				root.setOnRendererBusyGestureRejected(onRendererBusyGestureRejected)
				root.setOnViewerAction { action -> currentOnViewerAction(action) }
				root.setOnPageTurnBoundary { direction -> currentOnPageTurnBoundary(direction) }
				root.setOnPageCurlTurnPhase { phase -> currentOnPageCurlTurnPhase(phase) }
				root.setOnReadableDragPreview { deltaX, deltaY, width, height, phase ->
					currentOnReadableDragPreview(deltaX, deltaY, width, height, phase)
				}
				root.setOnContentLongPress { x, y, width, height -> currentOnContentLongPress(x, y, width, height) }
			},
			onRelease = { root ->
				if (nativeFrameRoot === root) nativeFrameRoot = null
				root.closeReader()
			}
		)
	}
}

private class ReaderNestedComposeDisposalQueue {
	private val handler = Handler(Looper.getMainLooper())
	private val pending = linkedSetOf<ComposeView>()

	fun enqueue(view: ComposeView?) {
		if (view == null || !pending.add(view)) return
		val accepted = handler.post {
			pending.remove(view)
			view.setViewCompositionStrategy(
				ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool
			)
			view.disposeComposition()
		}
		if (!accepted) pending.remove(view)
	}
}

private class KomikkuReaderNativeFrameRoot(context: Context) : FrameLayout(context) {
	private val readerContainer = FrameLayout(context)
	private val viewerContainer = KomikkuReaderNativeViewerContainer(context)
	private val shellCoverView = KomikkuReaderNativeShellCoverView(context)
	private val pagePreparationShieldView = View(context).apply {
		setBackgroundColor(Color.rgb(32, 35, 41))
		isClickable = false
		isFocusable = false
		visibility = GONE
	}
	private val navigationOverlay = KomikkuReaderNativeNavigationOverlayView(context)
	private val composeOverlay = ComposeView(context)
	private val nestedCompositionDisposalQueue = ReaderNestedComposeDisposalQueue()
	private var currentViewerKey: ReaderViewerKey? = null
	private var currentViewerComposeView: ComposeView? = null
	private var shellCoverVisible: Boolean = false
	private var pagePreparationCoverVisible: Boolean = false
	private var lastNativeCoverVisibilityTrace: String? = null
	private var onTornDownHostReattached: (() -> Unit)? = null

	init {
		setBackgroundColor(Color.rgb(32, 35, 41))

		viewerContainer.setShellCoverView(shellCoverView)
		readerContainer.addView(
			viewerContainer,
			LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
		)
		readerContainer.addView(
			pagePreparationShieldView,
			LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
		)

		navigationOverlay.isClickable = false
		navigationOverlay.isFocusable = false
		navigationOverlay.visibility = GONE
		shellCoverView.isClickable = false
		shellCoverView.isFocusable = false
		shellCoverView.visibility = GONE
		composeOverlay.setViewCompositionStrategy(
			ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
		)
		composeOverlay.isClickable = false
		composeOverlay.isFocusable = false
		composeOverlay.elevation = 32f
		composeOverlay.translationZ = 32f

		addView(
			readerContainer,
			LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
		)
		addView(
			navigationOverlay,
			LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
		)
		addView(
			composeOverlay,
			LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
		)
	}

	fun setNavigation(navigator: KomikkuReaderNavigator) {
		viewerContainer.navigator = navigator
		navigationOverlay.setNavigation(navigator)
	}

	fun setNavigationOverlayVisible(visible: Boolean) {
		navigationOverlay.visibility = if (visible) VISIBLE else GONE
	}

	fun setChromeOverlayVisible(visible: Boolean) {
		viewerContainer.chromeOverlayVisible = visible
		if (visible) viewerContainer.cancelWhispersyncCueMapForChrome()
	}

	fun setShellCover(visible: Boolean, coverUrl: String?, title: String, coverBackdropEnabled: Boolean) {
		shellCoverView.setShellCover(coverUrl = coverUrl, title = title, coverBackdropEnabled = coverBackdropEnabled)
		shellCoverVisible = visible
		viewerContainer.setShellCoverVisible(visible)
		updateNativeCoverVisibility()
	}

	fun setPagePreparationCoverVisible(visible: Boolean) {
		pagePreparationCoverVisible = visible
		updateNativeCoverVisibility()
	}

	private fun updateNativeCoverVisibility() {
		val layers = readerNativePresentationLayerVisibility(
			shellCoverVisible = shellCoverVisible,
			pagePreparationCoverVisible = pagePreparationCoverVisible,
			hasValidatedRasterPresentation =
				viewerContainer.hasValidatedRasterPresentation()
		)
		shellCoverView.visibility = if (layers.shellCover) VISIBLE else GONE
		shellCoverView.isClickable = layers.shellCover
		pagePreparationShieldView.visibility =
			if (layers.preparationShield) VISIBLE else GONE
		viewerContainer.setLivingPlatesCovered(layers.shellCover || layers.preparationShield)
		val trace =
			"shell=${layers.shellCover} preparationShield=${layers.preparationShield} " +
				"preparationRequested=$pagePreparationCoverVisible"
		if (lastNativeCoverVisibilityTrace != trace) {
			lastNativeCoverVisibilityTrace = trace
			Logger.i(
				KomikkuReaderNativeFrameHostTag,
				"Reader native presentation layers $trace"
			)
		}
	}

	fun setPageOperationPolicy(policy: ReaderPageOperationPolicy) {
		viewerContainer.setPageOperationPolicy(policy)
	}

	fun setPagePreparationRetryKey(retryKey: Int) {
		viewerContainer.setPagePreparationRetryKey(retryKey)
	}

	fun setOnPagePreparationStateChange(onChange: (ReaderPagePreparationState) -> Unit) {
		viewerContainer.onPagePreparationStateChange = { state ->
			updateNativeCoverVisibility()
			onChange(state)
		}
	}

	fun setOnStartupShellPrepared(onPrepared: () -> Unit) {
		viewerContainer.onStartupShellPrepared = onPrepared
	}

	fun setViewerLayerPaint(grayscaleEnabled: Boolean, invertedColors: Boolean) {
		val paint = if (grayscaleEnabled || invertedColors) {
			getCombinedReaderLayerPaint(grayscale = grayscaleEnabled, invertedColors = invertedColors)
		} else {
			null
		}
		viewerContainer.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
		composeOverlay.bringToFront()
	}

	fun setComposeOverlay(content: @Composable () -> Unit) {
		composeOverlay.setContent(content)
		composeOverlay.bringToFront()
	}

	fun setOnRendererBusyGestureRejected(onRejected: () -> Unit) {
		viewerContainer.onRendererBusyGestureRejected = onRejected
	}

	fun setOnTornDownHostReattached(onReattached: () -> Unit) {
		onTornDownHostReattached = onReattached
	}

	override fun onAttachedToWindow() {
		super.onAttachedToWindow()
		if (viewerContainer.hostResourcesTornDown) {
			post { onTornDownHostReattached?.invoke() }
		}
	}

	fun setOnViewerAction(onAction: (KomikkuNavigationRegion) -> Unit) {
		viewerContainer.onAction = onAction
	}

	fun setOnPageTurnBoundary(onBoundary: (ReaderPageTurnDirection) -> Unit) {
		viewerContainer.onPageTurnBoundary = onBoundary
	}

	fun setOnPageCurlTurnPhase(onPhase: (ReaderPageCurlTurnPhase) -> Unit) {
		viewerContainer.onPageCurlTurnPhase = onPhase
	}

	fun setVerticalPageDragPreview(verticalPageDragPreview: Boolean) {
		viewerContainer.setVerticalPageDragPreview(verticalPageDragPreview)
	}

	fun setScrolledFlow(scrolledFlow: Boolean) {
		viewerContainer.setScrolledFlow(scrolledFlow)
	}

	fun setPageTurnCanvasEnabled(enabled: Boolean) {
		viewerContainer.setPageTurnCanvasEnabled(enabled)
	}

	fun setLivingPlatesEnabled(enabled: Boolean, advanced: Boolean) {
		viewerContainer.setLivingPlatesEnabled(enabled, advanced)
	}

	fun setPageTurnReadingDirection(direction: String?) {
		viewerContainer.setPageTurnReadingDirection(direction)
	}

	fun setPageTurnBitmapQuality(value: String?) {
		viewerContainer.setPageTurnBitmapQuality(value)
	}

	fun setBackCoverTint(value: String?) {
		viewerContainer.setBackCoverTint(value)
	}

	fun setPageCacheOptions(scope: String?, layouts: String?) {
		viewerContainer.setPageCacheOptions(scope, layouts)
	}

	/** #66: the reader stays awake while it prepares the whole book. */
	fun setBookPreparation(listener: ((ReaderBookPreparationProgress) -> Unit)?) {
		keepScreenOn = listener != null
		viewerContainer.setBookPreparation(listener)
	}

	fun setBookPreparationRetryKey(retryKey: Int) {
		viewerContainer.setBookPreparationRetryKey(retryKey)
	}

	fun setBookPreparationAlternate(orientation: ReaderPreparationOrientation?) {
		viewerContainer.setBookPreparationAlternate(orientation)
	}

	fun setPageTurnSnapshotKey(snapshotKey: Int, layoutKey: Int) {
		viewerContainer.setPageTurnSnapshotKey(snapshotKey, layoutKey)
	}

	fun setPageTurnContentReadyKey(contentReadyKey: String?) {
		viewerContainer.setPageTurnContentReadyKey(contentReadyKey)
	}

	fun setPageTurnPaginationStatus(status: String?) {
		viewerContainer.setPageTurnPaginationStatus(status)
	}

	fun setPageTurnVisualLocation(
		pageIndex: Int?,
		reason: String?,
		foliateSessionId: String,
		acknowledgement: ReaderPageTurnSettlementAck?
	) {
		viewerContainer.setPageTurnVisualLocation(
			pageIndex,
			reason,
			foliateSessionId,
			acknowledgement
		)
	}

	fun setWhispersyncOverlay(
		active: Boolean,
		receipt: ReaderWhispersyncAnchorReceipt?,
		highlight: ReaderWhispersyncHighlightPaint
	) {
		viewerContainer.setWhispersyncOverlay(active, receipt, highlight)
	}

	fun setWhispersyncFlowClock(clock: ReaderWordSyncFlowClock?) {
		viewerContainer.setWhispersyncFlowClock(clock)
	}

	fun setWhispersyncCueMap(
		state: ReaderWhispersyncCueMapState,
		onHoldOutcome: (Int, ReaderWhispersyncCueMapHoldOutcome) -> Unit,
		onSeekRequested: (Int) -> Unit
	) {
		viewerContainer.setWhispersyncCueMap(state, onHoldOutcome, onSeekRequested)
	}

	fun setOnReadableDragPreview(
		onReadableDragPreview: (
			deltaX: Float,
			deltaY: Float,
			viewWidth: Int,
			viewHeight: Int,
			phase: ReaderPageDragPreviewPhase
		) -> Unit
	) {
		viewerContainer.onReadableDragPreview = onReadableDragPreview
	}

	fun setOnContentLongPress(onContentLongPress: (x: Float, y: Float, width: Int, height: Int) -> Unit) {
		viewerContainer.onContentLongPress = onContentLongPress
	}

	fun setViewerContent(viewerKey: ReaderViewerKey, content: @Composable () -> Unit) {
		if (currentViewerKey != viewerKey || currentViewerComposeView == null) {
			val previousViewer = currentViewerComposeView
			val viewerView = ComposeView(context).apply {
				setViewCompositionStrategy(
					ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
				)
				setContent(content)
			}
			viewerContainer.replaceViewerContent(viewerView)
			currentViewerComposeView = viewerView
			currentViewerKey = viewerKey
			nestedCompositionDisposalQueue.enqueue(previousViewer)
		} else {
			currentViewerComposeView?.setContent(content)
		}
	}

	fun canAcceptNewPointer(): Boolean = viewerContainer.canAcceptNewPointer()

	fun closeReader() {
		viewerContainer.closeReader()
		detachNestedCompositionViews()
		scheduleNestedCompositionDisposal()
	}

	override fun onDetachedFromWindow() {
		super.onDetachedFromWindow()
		scheduleNestedCompositionDisposal()
	}

	private fun detachNestedCompositionViews() {
		viewerContainer.detachViewerContent(currentViewerComposeView)
		(composeOverlay.parent as? ViewGroup)?.removeView(composeOverlay)
	}

	private fun scheduleNestedCompositionDisposal() {
		nestedCompositionDisposalQueue.enqueue(currentViewerComposeView)
		nestedCompositionDisposalQueue.enqueue(composeOverlay)
		currentViewerComposeView = null
		currentViewerKey = null
	}
}

private class KomikkuReaderNativeShellCoverView(context: Context) : View(context),
	ReaderClosedBookPageRenderer {
	private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
	private val backdropImagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
		alpha = 124
		colorFilter = ColorMatrixColorFilter(
			ColorMatrix().apply {
				setSaturation(0.78f)
			}
		)
	}
	private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		color = Color.argb(142, 6, 5, 4)
	}
	private val source = Rect()
	private val destination = RectF()
	private val backdropDestination = RectF()
	private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		color = Color.WHITE
		textAlign = Paint.Align.CENTER
		textSize = 42f
	}
	private var coverUrl: String? = null
	private var title: String = ""
	private var coverBackdropEnabled: Boolean = true
	private var bitmap: Bitmap? = null
	override var revision: Long = 0L
		private set

	fun setShellCover(coverUrl: String?, title: String, coverBackdropEnabled: Boolean) {
		if (this.coverUrl == coverUrl && this.title == title && this.coverBackdropEnabled == coverBackdropEnabled) return
		this.coverUrl = coverUrl
		this.title = title
		this.coverBackdropEnabled = coverBackdropEnabled
		bitmap = coverUrl
			?.let { context.readerShellCoverFileFor(it) }
			?.absolutePath
			?.let { path -> BitmapFactory.decodeFile(path) }
		revision += 1L
		invalidate()
	}

	// The curl's closed book is drawn from these exact shell-cover pixels, so landing on it and then
	// showing this view is seamless. The view fills its parent, which may not be laid out while the
	// cover is hidden, so the parent's geometry is used.
	override fun render(regionInWindow: Rect, width: Int, height: Int): Bitmap? {
		val currentBitmap = bitmap ?: return null
		val presentation = parent as? View ?: return null
		if (
			currentBitmap.width <= 0 || currentBitmap.height <= 0 ||
			presentation.width <= 0 || presentation.height <= 0 ||
			width <= 0 || height <= 0 || regionInWindow.isEmpty
		) {
			return null
		}
		val origin = IntArray(2)
		presentation.getLocationInWindow(origin)
		// Drawn 1:1 (translate only) and resampled afterwards, like every reader capture.
		val native = Bitmap.createBitmap(
			regionInWindow.width(),
			regionInWindow.height(),
			Bitmap.Config.ARGB_8888
		)
		val canvas = Canvas(native)
		canvas.translate(
			(origin[0] - regionInWindow.left).toFloat(),
			(origin[1] - regionInWindow.top).toFloat()
		)
		drawShellCover(canvas, currentBitmap, presentation.width, presentation.height)
		// drawShellCover fills every pixel opaquely; the curl renderer rejects page bitmaps that
		// still advertise alpha.
		native.setHasAlpha(false)
		if (native.width == width && native.height == height) return native
		return Bitmap.createScaledBitmap(native, width, height, true).also { scaled ->
			scaled.setHasAlpha(false)
			native.recycle()
		}
	}

	override fun onDraw(canvas: Canvas) {
		super.onDraw(canvas)
		val currentBitmap = bitmap
		if (currentBitmap == null || currentBitmap.width <= 0 || currentBitmap.height <= 0) {
			canvas.drawColor(Color.rgb(16, 14, 10))
			canvas.drawText(title.ifBlank { "Cover" }, width / 2f, height / 2f, titlePaint)
			return
		}
		drawShellCover(canvas, currentBitmap, width, height)
	}

	private fun drawShellCover(canvas: Canvas, currentBitmap: Bitmap, width: Int, height: Int) {
		canvas.drawColor(Color.rgb(16, 14, 10))
		if (currentBitmap.width > currentBitmap.height) {
			drawFullBleedNativeShellCover(canvas, currentBitmap, width, height)
			return
		}
		val shellGeometry = resolveNativeReaderShellCoverGeometry(
			viewWidth = width,
			viewHeight = height,
			bitmapWidth = currentBitmap.width,
			bitmapHeight = currentBitmap.height
		)
		if (coverBackdropEnabled) {
			drawDiffuseCoverBackdrop(canvas, currentBitmap, shellGeometry)
		}
		drawContainedNativeShellCover(canvas, currentBitmap, shellGeometry)
	}

	private fun drawDiffuseCoverBackdrop(
		canvas: Canvas,
		currentBitmap: Bitmap,
		shellGeometry: NativeReaderShellCoverGeometry
	) {
		val backdropRect = shellGeometry.backdropRect
		val scale = max(
			backdropRect.width() / currentBitmap.width.toFloat(),
			backdropRect.height() / currentBitmap.height.toFloat()
		)
		val drawWidth = currentBitmap.width * scale
		val drawHeight = currentBitmap.height * scale
		val left = backdropRect.centerX() - drawWidth / 2f
		val top = backdropRect.centerY() - drawHeight / 2f
		backdropDestination.set(left, top, left + drawWidth, top + drawHeight)
		source.set(0, 0, currentBitmap.width, currentBitmap.height)
		val checkpoint = canvas.save()
		canvas.clipRect(backdropRect)
		canvas.drawBitmap(currentBitmap, source, backdropDestination, backdropImagePaint)
		canvas.restoreToCount(checkpoint)
		canvas.drawRect(backdropRect, dimPaint)
	}

	// Expanded (CoverX) covers fill the screen, centre-cropped like Bindery's tablet viewports (#25).
	private fun drawFullBleedNativeShellCover(
		canvas: Canvas,
		currentBitmap: Bitmap,
		width: Int,
		height: Int
	) {
		val scale = max(width / currentBitmap.width.toFloat(), height / currentBitmap.height.toFloat())
		val drawWidth = currentBitmap.width * scale
		val drawHeight = currentBitmap.height * scale
		destination.set(
			(width - drawWidth) / 2f,
			(height - drawHeight) / 2f,
			(width + drawWidth) / 2f,
			(height + drawHeight) / 2f
		)
		canvas.drawBitmap(currentBitmap, null, destination, imagePaint)
	}

	private fun drawContainedNativeShellCover(
		canvas: Canvas,
		currentBitmap: Bitmap,
		shellGeometry: NativeReaderShellCoverGeometry
	) {
		destination.set(shellGeometry.foregroundImageRect)
		canvas.drawBitmap(currentBitmap, null, destination, imagePaint)
	}
}

private data class NativeReaderShellCoverGeometry(
	val backdropRect: RectF,
	val foregroundRect: RectF,
	val foregroundImageRect: RectF
)

private fun resolveNativeReaderShellCoverGeometry(
	viewWidth: Int,
	viewHeight: Int,
	bitmapWidth: Int,
	bitmapHeight: Int
): NativeReaderShellCoverGeometry {
	val resolvedWidth = max(1, viewWidth).toFloat()
	val resolvedHeight = max(1, viewHeight).toFloat()
	val foregroundRect = nativeShellCoverForegroundRect(
		viewWidth = resolvedWidth,
		viewHeight = resolvedHeight,
		bitmapWidth = max(1, bitmapWidth).toFloat(),
		bitmapHeight = max(1, bitmapHeight).toFloat()
	)
	return NativeReaderShellCoverGeometry(
		backdropRect = RectF(0f, 0f, resolvedWidth, resolvedHeight),
		foregroundRect = foregroundRect,
		foregroundImageRect = foregroundRect
	)
}

private fun nativeShellCoverForegroundRect(
	viewWidth: Float,
	viewHeight: Float,
	bitmapWidth: Float,
	bitmapHeight: Float
): RectF {
	val landscape = viewWidth > viewHeight
	val maxWidth = if (landscape) viewWidth * 0.38f else viewWidth * 0.72f
	val maxHeight = if (landscape) viewHeight * 0.86f else viewHeight * 0.78f
	val scale = min(
		maxWidth / bitmapWidth,
		maxHeight / bitmapHeight
	)
	val drawWidth = bitmapWidth * scale
	val drawHeight = bitmapHeight * scale
	val left = (viewWidth - drawWidth) / 2f
	val top = (viewHeight - drawHeight) / 2f
	return RectF(left, top, left + drawWidth, top + drawHeight)
}

private fun getCombinedReaderLayerPaint(grayscale: Boolean, invertedColors: Boolean): Paint =
	Paint().apply {
		colorFilter = ColorMatrixColorFilter(
			ColorMatrix().apply {
				if (grayscale) {
					setSaturation(0f)
				}
				if (invertedColors) {
					postConcat(
						ColorMatrix(
							floatArrayOf(
								-1f, 0f, 0f, 0f, 255f,
								0f, -1f, 0f, 0f, 255f,
								0f, 0f, -1f, 0f, 255f,
								0f, 0f, 0f, 1f, 0f
							)
						)
					)
				}
			}
		)
	}

private fun Context.readerShellCoverFileFor(coverUrl: String): File? {
	val expectedPrefix = "${ReaderWebRuntime.AssetLoaderOrigin}$ReaderPublicationCachePathPrefix"
	if (!coverUrl.startsWith(expectedPrefix)) return null
	val relativePath = coverUrl
		.removePrefix(expectedPrefix)
		.substringBefore("?")
		.substringBefore("#")
		.let { URLDecoder.decode(it, StandardCharsets.UTF_8.name()) }
	val file = File(readerPublicationCacheRoot(this), relativePath)
	return file.takeIf { it.isFile }
}

private data class ReaderPageGestureDiagnosticContext(
	val startedAtMillis: Long,
	val downX: Float,
	var owner: ReaderPagePointerOwnership,
	var physicalDirection: ReaderPagePhysicalDirection? = null,
	var logicalDirection: ReaderPageTurnDirection? = null
)

private enum class ReaderPagePhysicalDispatchMode {
	CueMap,
	Legacy,
	ScrolledContent,
	PlayLikeCurl
}

private class KomikkuReaderNativeViewerContainer(context: Context) :
	FrameLayout(context),
	ReaderSettingsWebViewMutationHost,
	ReaderJumpObserver {
	private val viewerContentContainer = FrameLayout(context)
	private val livingPlateOverlay = ReaderLivingPlateOverlay(context).also { overlay ->
		overlay.onPlatesStatic = { scenes -> releaseLivingPlateGrey(scenes) }
	}
	private val livingPlateStorage = AndroidReaderIllustrationStorage(context)
	private var livingPlatesEnabled = false
	private var livingPlatesCovered = false
	private var livingAdvancedEnabled = false
	private var livingPlateProbeAttempts = 0
	/** The plates last found on recent pages, so coming back puts them up before the curl lifts. */
	private val livingPlatePages = object : LinkedHashMap<Int, List<ReaderLivingPlateTarget>>(16, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, List<ReaderLivingPlateTarget>>?): Boolean =
			size > LivingPlatePageMemoryLimit
	}
	private val livingPlateProbe = Runnable { probeLivingPlates() }
	// A jump was sent: the page's plates belong to the page it leaves until its new location arrives.
	private var livingPlatesAwaitJumpLocation = false
	/** #82: the document figures on the settled page, in this view's pixels, for the tap that shows their text. */
	private var documentFigureTargets: List<Pair<String, android.graphics.Rect>> = emptyList()
	private var documentFigureRevealed = false
	private val whispersyncCueMapView = ReaderWhispersyncCueMapNativeView(context)
	private val touchSlopPx = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
	private val readablePageDragSlopPx = ViewConfiguration.get(context).scaledPagingTouchSlop.toFloat()
	private val shellCoverNavigator = KomikkuReaderNavigator(KomikkuRightAndLeftNavigation())
	var navigator: KomikkuReaderNavigator = KomikkuReaderNavigator(KomikkuDisabledNavigation())
	var onAction: (KomikkuNavigationRegion) -> Unit = {}
	var onStartupShellPrepared: () -> Unit = {}
	var onPageTurnBoundary: (ReaderPageTurnDirection) -> Unit = {}
	var onPageCurlTurnPhase: (ReaderPageCurlTurnPhase) -> Unit = {}
	/** The Frosted menu's backdrop: the page as it is on screen. */
	private val pageBackdropCapture: ((ReaderPageBackdropImage?) -> Unit) -> Unit = { onResult ->
		playLikeCurlController.let { controller -> readerCapturePageBackdrop(this, controller.surfaceView, onResult) }
	}
	/** The page changed under the open menu (a jump, a turned screen, a new layout): its glass recaptures. */
	private val pageBackdropRefresh = Runnable {
		ReaderPageBackdropSource.pageChanged()
		viewerContentContainer.findDescendantWebView()?.let { webView ->
			readerAfterWebViewDraws(webView) { ReaderPageBackdropSource.pageChanged() }
		}
	}

	private fun refreshPageBackdropWhenSettled() {
		removeCallbacks(pageBackdropRefresh)
		postDelayed(pageBackdropRefresh, LivingPlateSettleDelayMillis)
	}
	var onRendererBusyGestureRejected: () -> Unit = {}
	private var verticalPageDragPreview: Boolean = false
	private var scrolledFlow: Boolean = false
	var chromeOverlayVisible: Boolean = false
	var onReadableDragPreview: (
		deltaX: Float,
		deltaY: Float,
		viewWidth: Int,
		viewHeight: Int,
		phase: ReaderPageDragPreviewPhase
	) -> Unit = { _, _, _, _, _ -> }
	var onContentLongPress: (x: Float, y: Float, width: Int, height: Int) -> Unit = { _, _, _, _ -> }
	var onPagePreparationStateChange: (ReaderPagePreparationState) -> Unit = {}
	private var shellCoverView: View? = null
	// Set when a forward swipe on the shell cover dispatched NEXT: the cover slides off and stays
	// off-screen until the controller hides it, instead of snapping back over the revealed page.
	private var shellCoverSwipeExitPending: Boolean = false
	private var swipeStartX: Float = 0f
	private var swipeStartY: Float = 0f
	private var horizontalSwipeDispatched: Boolean = false
	private var shellCoverDragDiagnosticLogged: Boolean = false
	private var nativeDragPreviewDiagnosticLogged: Boolean = false
	private var nativeTapCandidate: Boolean = false
	private var nativeTapCancelledByDrag: Boolean = false
	private var nativeTapLongConfirmed: Boolean = false
	private var nativeSwipeIntercepted: Boolean = false
	private var playLikeCurlGestureOwned: Boolean = false
	private var retainedContentDown: MotionEvent? = null
	private var shouldDispatchToViewerContent: Boolean = false
	private val shouldSuppressViewerContentInput: Boolean
		get() = playLikeCurlController.shouldSuppressViewerContentInput ||
			pageRasterPreparationController.shouldSuppressViewerContentInput
	private var physicalDispatchMode: ReaderPagePhysicalDispatchMode? = null
	private var pageTurnCanvasEnabled: Boolean = false
	private var pageTurnReadingDirection: String? = null
	private var pageTurnBitmapQuality = ReaderPageBitmapQuality.Balanced
	private var pageTurnSnapshotKey: Int = Int.MIN_VALUE
	private var pageTurnContentReadyKey: String? = null
	private var pageTurnPaginationStatus: String? = null
	private var pageTurnVisualPageIndex: Int? = null
	private var pageTurnVisualLocationReason: String? = null
	private var pageTurnFoliateSessionId: String? = null
	private var pageTurnSettlementAck: ReaderPageTurnSettlementAck? = null
	private var preparedActiveDeck: ReaderPagePreparedActiveDeck? = null
	private var whispersyncOverlayActive = false
	private var whispersyncAnchorAvailable = false
	private var destinationDeckPrewarmPending = false
	private var shellCoverVisible: Boolean = false
	private val startupShellHandoff = ReaderStartupShellHandoffGate()
	private var pageOperationPolicy = readerPageOperationPolicy(ReaderPageReadinessState())
	private var pagePreparationRetryKey: Int = Int.MIN_VALUE
	private var pageTurnPrewarmLayoutListener: ViewTreeObserver.OnPreDrawListener? = null
	private var pageTurnPrewarmLayoutSignature: ReaderPageLayoutSignature? = null
	private var pageTurnPrewarmStableFrameCount: Int = 0
	private var observedEngineWebView = java.lang.ref.WeakReference<WebView?>(null)
	private var rasterProfileEpoch: Long? = null
	private var rasterPaginationReady = false
	private var latestRasterPreparationState = ReaderPagePreparationState()
	private var latestRendererReadinessState = ReaderPageRendererReadinessState()
	private val retainedValidatedPresentationOwnership =
		ReaderRetainedValidatedPresentationOwnership()
	private val ownershipMainHandler = Handler(Looper.getMainLooper())
	private val ownershipRetryPosted = AtomicBoolean()
	private val readerDiagnosticSession = ReaderPageDiagnosticSessionIds.incrementAndGet()
	private val readerRuntimeDiagnostics = ReaderPageRuntimeDiagnostics(
		readerSession = readerDiagnosticSession,
		emit = { message -> Logger.i(KomikkuReaderNativeFrameHostTag, message) }
	)
	private val gestureDiagnostics = mutableMapOf<Long, ReaderPageGestureDiagnosticContext>()
	private val pendingOwnershipDiagnosticPhases = linkedSetOf<ReaderPageOwnershipPhase>()
	private var ownershipDiagnosticInFlight = false
	private var ownershipDiagnosticRetryPending = false
	private var coldOwnershipAdmitted = false
	private val applicationOwnershipEpoch = ReaderPageApplicationOwnershipEpoch {
		scheduleApplicationOwnershipRetry()
	}
	private val qaFaultRegistry = ReaderPageQaFaultRegistry(
		eventSink = ReaderPageQaFaultEventSink { event ->
			Logger.i(
				"ReaderPageQaFault",
				ReaderPageDiagnostic.qaFault(readerDiagnosticSession, event)
			)
		},
		onOwnershipMutated = applicationOwnershipEpoch::ownerMutationCommitted
	)
	private val qaFaultRegistration = ReaderPageQaFaultControl.attach(qaFaultRegistry)
	private val pageTurnBundleSource = ReaderPageTurnBundleSource(
		diagnostics = readerRuntimeDiagnostics,
		qaFaultRegistry = qaFaultRegistry,
		onOwnershipMutated = applicationOwnershipEpoch::ownerMutationCommitted
	)
	private var passiveRasterPreparationGeometry: ReaderPassiveRasterGeometry? = null
	private var passiveRasterPreparationAdapter: ReaderPassiveRasterPreparationAdapter? = null
	private val passiveRasterRendererLossFence = ReaderPassiveRasterRendererLossFence()
	private var passiveRasterCaptureEpoch = 0L
	private val alternateLayoutPreparation = ReaderAlternateLayoutPreparation(
		activityProvider = { context as? Activity },
		liveWebViewProvider = { viewerContentContainer.findDescendantWebView() },
		bundleSource = pageTurnBundleSource,
		captureEpochProvider = { passiveRasterCaptureEpoch }
	)
	private val foregroundWebViewOwnership = ReaderForegroundWebViewOwnership(
		onPassiveMutationReleased = ::onForegroundWebViewPassiveMutationReleased
	)
	private val settingsWebViewMutationCoordinator =
		ReaderSettingsWebViewMutationCoordinator(
			ownership = foregroundWebViewOwnership,
			onSnapshotCommitted = ::setPageTurnSnapshotKey,
			onMutationStarted = ::onSettingsMutationStarted,
			onMutationFinished = ::onSettingsMutationFinished
		)
	private val pagePointerRouter = ReaderPagePointerRouter(
		lifecycle = ReaderPageGestureLifecycle(),
		onStarted = { gestureId, downX, _ ->
			check(
				gestureDiagnostics.put(
					gestureId,
					ReaderPageGestureDiagnosticContext(
						startedAtMillis = SystemClock.uptimeMillis(),
						downX = downX,
						owner = ReaderPagePointerOwnership.Pending
					)
				) == null
			) { "Gesture diagnostics already own gesture $gestureId" }
			ReaderPageQaInputControl.consume()?.let { requestId ->
				Logger.i(
					"ReaderPageQaInput",
					"reader-qa-input requestId=$requestId state=Admitted " +
						"accepted=true session=$readerDiagnosticSession gestureId=$gestureId"
				)
			}
		},
		publishTerminal = { gestureId, outcome ->
			emitGestureDiagnostic(gestureId, outcome)
		}
	)
	private val pageInputSettlementHostController: ReaderPageInputSettlementHostController =
		ReaderPageInputSettlementHostController(
		initialPolicy = pageOperationPolicy,
		pointerRouter = pagePointerRouter,
		cancellationPort = object : ReaderPageHostCancellationPort {
			override fun cancelForPointerInterruption(gestureId: Long) {
				dispatchContentCancel()
				if (playLikeCurlGestureOwned) {
					playLikeCurlController.cancelGestureAfterHostTerminal(gestureId)
				} else {
					cancelReadableViewerDragPreview()
				}
				playLikeCurlGestureOwned = false
				recycleRetainedContentDown()
				clearPlayLikeCurlPointerTapFlagsAfterUp()
			}

			override fun clearCompletedPointerOwnership(gestureId: Long) {
				playLikeCurlGestureOwned = false
				recycleRetainedContentDown()
				clearPlayLikeCurlPointerTapFlagsAfterUp()
			}

			override fun cancelActiveRendererGesture(reason: ReaderPageLifecycleCancellationReason) {
				playLikeCurlController.cancelActiveGesture(reason)
				playLikeCurlGestureOwned = false
			}

			override fun cancelReadableViewerDragPreview(reason: ReaderPageLifecycleCancellationReason) {
				this@KomikkuReaderNativeViewerContainer.cancelReadableViewerDragPreview()
			}

			override fun clearNativeTapState(reason: ReaderPageLifecycleCancellationReason) {
				clearPlayLikeCurlNativeTapState(reason)
			}

			override fun clearSwipeTouchState(reason: ReaderPageLifecycleCancellationReason) {
				this@KomikkuReaderNativeViewerContainer.clearSwipeTouchState()
			}
		},
		publishLifecycleCancellation = { gestureId, reason ->
			Logger.i(
				KomikkuReaderNativeFrameHostTag,
				ReaderPageDiagnostic.lifecycleCancellation(
					readerDiagnosticSession,
					gestureId,
					reason
				)
			)
		},
		admitPointerDuringSettlement = {
			playLikeCurlController.canQueueSwipeDuringSettlement()
		}
	)
	private val playLikeCurlController: ReaderPlayLikeCurlFoliateController =
		ReaderPlayLikeCurlFoliateController(
		host = this,
		webViewProvider = { viewerContentContainer.findDescendantWebView() },
		foregroundWebViewOwnership = foregroundWebViewOwnership,
		bundleSource = pageTurnBundleSource,
		diagnostics = readerRuntimeDiagnostics,
		qaFaultRegistry = qaFaultRegistry,
		hasStaticRasterShieldOwnership = {
			pageRasterPreparationController.hasStaticRasterShieldOwnership()
		},
		onRequestPrewarm = ::requestPageTurnPrewarmWhenReady,
		onCanonicalLiveCommitIssued = ::onCanonicalLiveCommitIssued,
		onCanonicalLiveCommitRecoveryFailed = ::onCanonicalLiveCommitRecoveryFailed,
		onAttachRasterRepairQaFault = ::attachPageRasterRepairQaFault,
		onRequestRasterRepair = ::requestPageRasterRepair,
		onGestureTerminal = { gestureId, outcome, detail ->
			completePageGesture(gestureId, outcome, detail)
		},
		onBoundaryTurn = { direction ->
			onPageTurnBoundary(direction)
		},
		onTurnPhase = { phase ->
			// A turn that falls back resumes the halted plates; one that leaves starts over.
			val resumed = phase == ReaderPageCurlTurnPhase.Abandoned && livingPlatesEnabled &&
				livingPlateOverlay.resumeHeld()
			if (!resumed) scheduleLivingPlateProbe()
			onPageCurlTurnPhase(phase)
		},
		onRasterProfileEpochChanged = ::onRasterProfileEpochChanged,
		onProtectedRasterSourcePageIndicesChanged = {
			pageRasterPreparationController.onProtectedRasterSourcePageIndicesChanged(it)
		},
		onPreparedActiveDeckChanged = ::onPreparedActiveDeckChanged,
		onPaginationReadinessChanged = ::onPaginationReadinessChanged,
		onProfileBootstrapFailed = {
			removePageTurnPrewarmLayoutListener()
			pageRasterPreparationController.onProfileBootstrapFailed()
		},
		onReadinessStateChange = ::onRendererReadinessChanged,
		onViewerContentInputSuppressed = ::suppressViewerContentPointerStream,
		onContentRejectedPage = { pageIndex ->
			pageRasterPreparationController.discardRejectedRasterPage(pageIndex)
		},
		onUnsafeLifecycleEvent = { event ->
			require(
				event == ReaderPageHostLifecycleEvent.UnsafeContextLost ||
					event == ReaderPageHostLifecycleEvent.GlFailed
			)
			dispatchPageHostLifecycleEvent(event)
			if (event == ReaderPageHostLifecycleEvent.GlFailed) {
				pageRasterPreparationController.onRendererFailed()
			}
		},
		onOwnershipMutated = applicationOwnershipEpoch::ownerMutationCommitted,
		onOwnershipAvailabilityEdge = ::retryOwnershipAdmission,
		onOwnershipDiagnosticRequested = ::requestOwnershipDiagnostic
	)
	private val ownershipProbe = ReaderPageOwnershipProbe(
		applicationSnapshot = ::captureApplicationOwnershipSnapshot,
		rendererHost = playLikeCurlController
	)
	private val coldOwnershipAdmission = ReaderPageColdOwnershipAdmission(
		ownershipProbe = ownershipProbe,
		rendererHost = playLikeCurlController,
		acceptsColdBaseline = { snapshot ->
			emitOwnershipDiagnostic(
				ReaderPageOwnershipPhase.ColdStartBaseline,
				snapshot
			)
			snapshot.withinBounds() && snapshot.isClosedBaseline()
		},
		onUnavailable = { reason ->
			emitOwnershipUnavailable(
				ReaderPageOwnershipPhase.ColdStartBaseline,
				reason
			)
		},
		onAdmitted = {
			coldOwnershipAdmitted = true
			requestPageTurnPrewarmWhenReady()
		},
		onCallbackCapacityAvailable = ::retryOwnershipDiagnostics
	)
	private val tapTurnController = ReaderPageTapTurnControllerFacade(
		port = playLikeCurlController,
		publishTerminal = ::completePageGesture
	)
	private val pageRasterPreparationController: ReaderPageRasterPreparationController =
		ReaderPageRasterPreparationController(
		host = this,
		webViewProvider = { viewerContentContainer.findDescendantWebView() },
		bundleSource = pageTurnBundleSource,
		diagnostics = readerRuntimeDiagnostics,
		qaFaultRegistry = qaFaultRegistry,
		passiveRasterPreparationPortProvider = { passiveRasterPreparationAdapter },
		onPassiveRasterMemoryPressure = ::onPassiveRasterMemoryPressure,
		onCurrentLayoutSettledChanged = { settled ->
			if (
				settled &&
				!task4ResourceTeardownStarted &&
				observedHostLifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true
			) {
				alternateLayoutPreparation.onCurrentLayoutSettled()
			} else if (!settled && !alternateLayoutPreparation.bookPreparationActive) {
				// #71: a whole-book run keeps going while the reader is used; its pages retry
				// after a page turn instead of the run being cancelled.
				alternateLayoutPreparation.cancel("current-layout-busy")
			}
		},
		fenceCallbacks = {
			ReaderPageQaFaultControl.detach(qaFaultRegistration)
			qaFaultRegistry.closeAndDrain()
		},
		closeRendererAndAdapter = {
			closePassiveRasterPreparationAdapter()
			playLikeCurlController.destroyAndJoin()
		},
		onRequestPrewarm = ::requestPageTurnPrewarmWhenReady,
		onPreparedWindowCurrent = playLikeCurlController::onPreparedWindowCurrent,
		canStartPreparation = { coldOwnershipAdmitted && rasterPaginationReady },
		pageNumberOfVisualIndex = { playLikeCurlController.printedPageNumber(it) },
		shouldPreserveCurrentPresentation = {
			shellCoverVisible ||
				latestRasterPreparationState.presentation ==
				ReaderPagePreparationPresentation.Cover
		},
		onAwaitHostEvent = { reason, deferredSessionId ->
			if (reason == ReaderPageRasterDeferralReason.LayoutUnstable) {
				pageRasterHostEventController.layoutStabilityInvalidated()
			}
			if (
				reason == ReaderPageRasterDeferralReason.LayoutUnstable ||
				reason == ReaderPageRasterDeferralReason.WebViewDetached ||
				reason == ReaderPageRasterDeferralReason.PassiveHostUnavailable
			) {
				requestPageTurnPrewarmWhenReady()
			}
			if (
				reason == ReaderPageRasterDeferralReason.CanonicalLiveCommitUnavailable
			) {
				playLikeCurlController.onPassiveManifestAuthorityUnavailable(deferredSessionId)
			}
		},
		onRasterProofReady = playLikeCurlController::onRasterProofReady,
		onPreparationStateChange = { state ->
			latestRasterPreparationState = state
			playLikeCurlController.onPreparationStateChanged(state)
			publishMergedPagePreparationState()
			commitStartupShellPresentationIfReady()
		}
	)
	private val pageRasterHostEventController: ReaderPageRasterHostEventController =
		ReaderPageRasterHostEventController(
			onRetryEvent = pageRasterPreparationController::onRetryEvent,
			cancelAllDeferredRetries = pageRasterPreparationController::cancelAllDeferredRetries,
			onWebViewAttachmentChanged = { attached ->
				pageRasterPreparationController.onWebViewAttachmentChanged(attached)
				playLikeCurlController.onWebViewAttachmentChanged(attached)
			}
		)

	private fun scheduleApplicationOwnershipRetry() {
		if (!ownershipRetryPosted.compareAndSet(false, true)) return
		val accepted = ownershipMainHandler.post {
			ownershipRetryPosted.set(false)
			retryOwnershipAdmission()
			retryOwnershipDiagnostics()
		}
		if (!accepted) ownershipRetryPosted.set(false)
	}

	private fun retryOwnershipAdmission() {
		if (
			task4ResourceTeardownStarted ||
			!pageTurnCanvasEnabled ||
			!isAttachedToWindow
		) return
		coldOwnershipAdmission.retryOnOwnershipEdge()
	}

	private fun requestOwnershipDiagnostic(phase: ReaderPageOwnershipPhase) {
		if (
			task4ResourceTeardownStarted ||
			phase == ReaderPageOwnershipPhase.ColdStartBaseline ||
			phase == ReaderPageOwnershipPhase.AfterClose
		) return
		pendingOwnershipDiagnosticPhases += phase
		retryOwnershipDiagnostics()
	}

	private fun retryOwnershipDiagnostics() {
		if (task4ResourceTeardownStarted || pendingOwnershipDiagnosticPhases.isEmpty()) {
			return
		}
		if (ownershipDiagnosticInFlight) {
			ownershipDiagnosticRetryPending = true
			return
		}
		val phase = pendingOwnershipDiagnosticPhases.first()
		ownershipDiagnosticInFlight = true
		ownershipDiagnosticRetryPending = false
		ownershipProbe.request { result ->
			ownershipDiagnosticInFlight = false
			result.fold(
				onSuccess = { snapshot ->
					pendingOwnershipDiagnosticPhases.remove(phase)
					emitOwnershipDiagnostic(phase, snapshot)
				},
				onFailure = { unavailable ->
					emitOwnershipUnavailable(
						phase,
						(unavailable as ReaderPageOwnershipUnavailableException).reason
					)
				}
			)
			if (
				ownershipDiagnosticRetryPending ||
					(result.isSuccess && pendingOwnershipDiagnosticPhases.isNotEmpty())
			) {
				ownershipDiagnosticRetryPending = false
				retryOwnershipDiagnostics()
			}
		}
	}

	private fun captureApplicationOwnershipSnapshot():
		ReaderPageApplicationOwnershipSnapshot? =
		applicationOwnershipEpoch.captureStable { ownershipEpoch ->
			val controller = playLikeCurlController.applicationOwnershipMetrics()
			val residency = controller.rasterResidency
			val bundle = pageTurnBundleSource.ownershipMetrics()
			val cache = bundle.rasterCache
			val relocation = controller.relocation
			val foreground = foregroundWebViewOwnership.snapshot()
			check(residency.pendingValueReleases <= residency.uniqueDecodedBitmaps)
			check(cache.pendingDecodedReleases <= cache.uniqueDecodedBitmaps)
			check(cache.activeEncodePins >= cache.encodePinnedIdentities)
			check(relocation.occupied == relocation.reserved + relocation.queued)
			ReaderPageApplicationOwnershipSnapshot(
				ownershipEpoch = ownershipEpoch,
				adapterResidents = residency.residentEntries,
				adapterResidentLimit = residency.residentEntryLimit,
				adapterDecodedBitmaps = residency.uniqueDecodedBitmaps,
				adapterDecodedBitmapLimit = residency.uniqueDecodedBitmapLimit,
				cacheDecodedBitmaps = cache.uniqueDecodedBitmaps,
				cacheDecodedBitmapLimit = cache.uniqueDecodedBitmapLimit,
				stagedPublications = bundle.stagedPublications,
				stagedPublicationLimit = bundle.stagedPublicationLimit,
				pendingCallbacks =
					bundle.pendingPublicationCallbacks +
						controller.pendingVisualCallbacks +
						qaFaultRegistry.pendingCallbackCount(),
				pendingCallbackLimit =
					bundle.pendingPublicationCallbackLimit +
						controller.pendingVisualCallbackLimit +
						qaFaultRegistry.pendingCallbackLimit,
				foregroundPassiveOwners = foreground.passiveOwners,
				foregroundPassiveOwnerLimit = 1,
				foregroundLiveClaims = foreground.liveClaims,
				foregroundLiveClaimLimit = relocation.capacity,
				foregroundRestorationCallbacks = foreground.restorationCallbacks,
				foregroundRestorationCallbackLimit = 1,
				relocationReservations = relocation.reserved,
				queuedRelocations = relocation.queued,
				relocationTokens = relocation.occupied,
				relocationTokenLimit = relocation.capacity
			)
		}

	private fun emitOwnershipDiagnostic(
		phase: ReaderPageOwnershipPhase,
		snapshot: ReaderPageOwnershipSnapshot
	) {
		val cacheMetrics = pageTurnBundleSource.rasterCacheMetrics()
		if (phase == ReaderPageOwnershipPhase.AfterClose) {
			check(cacheMetrics.activeEncodePins == 0)
			check(cacheMetrics.encodePinnedIdentities == 0)
		}
		Logger.i(
			KomikkuReaderNativeFrameHostTag,
			ReaderPageDiagnostic.ownership(readerDiagnosticSession, phase, snapshot)
		)
		Logger.i(
			KomikkuReaderNativeFrameHostTag,
			ReaderPageDiagnostic.residency(
				readerDiagnosticSession,
				playLikeCurlController.rasterResidencyMetrics()
			)
		)
		Logger.i(
			KomikkuReaderNativeFrameHostTag,
			ReaderPageDiagnostic.rasterCache(
				readerDiagnosticSession,
				phase,
				cacheMetrics
			)
		)
	}

	private fun emitOwnershipUnavailable(
		phase: ReaderPageOwnershipPhase,
		reason: ReaderPageOwnershipUnavailableReason
	) {
		Logger.i(
			KomikkuReaderNativeFrameHostTag,
			ReaderPageDiagnostic.ownershipUnavailable(
				readerDiagnosticSession,
				phase,
				reason
			)
		)
	}

	private fun onPaginationReadinessChanged(readiness: ReaderPagePaginationReadiness) {
		updateRasterPaginationReadiness(
			readerPageActivePaginationReadiness(
				profileAvailable = rasterProfileEpoch != null,
				readiness = readiness
			)
		)
	}

	private fun updateRasterPaginationReadiness(
		readiness: ReaderPagePaginationReadiness
	) {
		val wasReady = rasterPaginationReady
		rasterPaginationReady = readiness.isReadyForRasterization
		pageRasterHostEventController.paginationReadinessChanged(readiness)
		if (
			wasReady &&
			!rasterPaginationReady &&
			readiness != ReaderPagePaginationReadiness.Failed
		) {
			pageRasterPreparationController.onPaginationReadinessLost()
		}
		when {
			readiness == ReaderPagePaginationReadiness.Failed -> {
				removePageTurnPrewarmLayoutListener()
				pageRasterPreparationController.onPaginationBootstrapFailed()
			}
			rasterPaginationReady -> requestPageTurnPrewarmWhenReady()
		}
	}

	private fun clearDestinationDeckPrewarm() {
		destinationDeckPrewarmPending = false
		preparedActiveDeck = null
	}

	private fun onRasterProfileEpochChanged(epoch: Long?) {
		clearDestinationDeckPrewarm()
		if (epoch != rasterProfileEpoch) {
			// Another layout: where plates sit on pages and the curl's recordings belong to the old
			// one. The plates' own states stay (they are keyed by image and size).
			livingPlatePages.clear()
			playLikeCurlController.forgetLivingPlateRecordings()
		}
		rasterProfileEpoch = epoch
		val activeReadiness = readerPageActivePaginationReadiness(
			profileAvailable = epoch != null,
			readiness = readerPagePaginationReadiness(pageTurnPaginationStatus)
		)
		pageRasterPreparationController.onRasterProfileEpochChanged(epoch)
		updateRasterPaginationReadiness(activeReadiness)
		if (epoch == null && !task4ResourceTeardownStarted) {
			removePageTurnPrewarmLayoutListener()
			requestPageTurnPrewarmWhenReady()
		}
	}

	private fun attachPageRasterRepairQaFault(
		pageIndex: Int,
		correlation: ReaderPageQaFaultCorrelation
	) {
		pageRasterPreparationController.attachRasterRepairQaFault(
			pageIndex,
			correlation
		)
	}

	private fun requestPageRasterRepair(
		pageIndex: Int,
		onComplete: (ReaderPageRasterRepairResult) -> Unit
	) {
		pageRasterPreparationController.repairRasterPage(pageIndex, onComplete)
	}

	private fun onRendererReadinessChanged(state: ReaderPageRendererReadinessState) {
		retainedValidatedPresentationOwnership.onRendererReadinessChanged(state.textureDeck)
		latestRendererReadinessState = state
		publishMergedPagePreparationState()
		commitStartupShellPresentationIfReady()
	}

	private fun commitStartupShellPresentationIfReady() {
		val attempt = startupShellHandoff.beginAttempt(
			shellVisible = shellCoverVisible,
			canvasEnabled = pageTurnCanvasEnabled,
			rasterPhase = latestRasterPreparationState.phase,
			textureDeck = latestRendererReadinessState.textureDeck
		) ?: return
		val started = playLikeCurlController.presentStartupShellCurrentPage { committed ->
			startupShellHandoff.completeAttempt(
				attempt = attempt,
				shellVisible = shellCoverVisible,
				canvasEnabled = pageTurnCanvasEnabled,
				rasterPhase = latestRasterPreparationState.phase,
				textureDeck = latestRendererReadinessState.textureDeck,
				presentationCommitted = committed,
				onPrepared = { onStartupShellPrepared() },
				onRejected = {
					playLikeCurlController.dismissStartupShellPresentation()
				}
			)
		}
		if (!started) startupShellHandoff.rejectAttempt(attempt)
	}

	private fun consumeStartupShellPreparedHandoff(): Boolean =
		startupShellHandoff.consumePreparedHandoff()

	// #50: set by layout-only changes while the page was readable; cleared once readable again.
	private var regeneratingReadableLayout = false
	// A settings change of a readable page holds preparation until the reader keeps the layout.
	private var layoutReviewHold = false
	private var layoutReviewOriginSnapshotKey = Int.MIN_VALUE
	private var layoutReviewOriginLayoutKey = Int.MIN_VALUE
	// The page layout key that goes with pageTurnSnapshotKey (stored when the snapshot changes).
	private var pageTurnLayoutKey = Int.MIN_VALUE
	private var lastPublishedPagePreparationPresentation = ReaderPagePreparationPresentation.Cover

	// A settings mutation reflows the live page and posts relocations before it commits, so the
	// readable state is captured when it starts: those intermediate events must not hide the page
	// behind the cover, and no raster session may start against the half-applied layout.
	private var settingsMutationInFlight = false
	private var readableBeforeSettingsMutation = false

	private fun beginReadableLayoutRegeneration() {
		if (shellCoverVisible) return
		if (
			lastPublishedPagePreparationPresentation == ReaderPagePreparationPresentation.Hidden ||
			readableBeforeSettingsMutation
		) {
			regeneratingReadableLayout = true
		}
	}

	private fun onSettingsMutationStarted() {
		settingsMutationInFlight = true
		readableBeforeSettingsMutation = !shellCoverVisible &&
			lastPublishedPagePreparationPresentation == ReaderPagePreparationPresentation.Hidden
		if (readableBeforeSettingsMutation) regeneratingReadableLayout = true
		playLikeCurlController.setHostLayoutMutationInFlight(true)
		removePageTurnPrewarmLayoutListener()
	}

	private fun onSettingsMutationFinished() {
		settingsMutationInFlight = false
		playLikeCurlController.setHostLayoutMutationInFlight(false)
		readableBeforeSettingsMutation = false
		publishMergedPagePreparationState()
		requestPageTurnPrewarmWhenReady()
	}

	private fun publishMergedPagePreparationState() {
		val regenerated = readerLayoutRegenerationPreparationState(
			state = readerMergedPagePreparationState(
				pageTurnCanvasEnabled = pageTurnCanvasEnabled,
				pageTurnContentReady = pageTurnContentReadyKey != null,
				rasterState = latestRasterPreparationState,
				rendererState = latestRendererReadinessState
			),
			regeneratingReadableLayout = regeneratingReadableLayout && settingsMutationInFlight
		)
		val merged = readerLayoutReviewPreparationState(
			regenerated,
			layoutReviewHold,
			pageTurnCanvasEnabled = pageTurnCanvasEnabled
		)
		if (
			(merged.presentation == ReaderPagePreparationPresentation.Hidden && !settingsMutationInFlight) ||
			merged.phase == ReaderPagePreparationPhase.Failed
		) {
			regeneratingReadableLayout = false
		}
		lastPublishedPagePreparationPresentation = merged.presentation
		setPageOperationPolicy(merged.operationPolicy)
		onPagePreparationStateChange(merged)
	}

	init {
		descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
		addView(
			viewerContentContainer,
			LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
		)
		addView(
			playLikeCurlController.inlineRasterShieldView,
			LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
		)
		// Above the raster shield: a plate coming back is up while the shield still stands in for
		// the arriving page, which draws it grey. Below the curl, which carries its own recording.
		addView(
			livingPlateOverlay,
			LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
		)
		addView(
			playLikeCurlController.surfaceView,
			LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
		)
		addView(
			whispersyncCueMapView,
			LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
		)
	}

	fun hasValidatedRasterPresentation(): Boolean =
		retainedValidatedPresentationOwnership.hasPresentation(
			staticRasterShieldOwnership =
				pageRasterPreparationController.hasStaticRasterShieldOwnership()
		)

	fun setShellCoverView(shellCoverView: View) {
		this.shellCoverView = shellCoverView
		playLikeCurlController.closedBookPageRenderer =
			shellCoverView as? ReaderClosedBookPageRenderer
		(shellCoverView.parent as? ViewGroup)?.removeView(shellCoverView)
		addView(
			shellCoverView,
			LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
		)
	}

	fun replaceViewerContent(viewerView: View) {
		startupShellHandoff.resetForNewViewer()
		dispatchPageHostLifecycleEvent(
			ReaderPageHostLifecycleEvent.RendererReplaced
		)
		settingsMutationInFlight = false
		readableBeforeSettingsMutation = false
		playLikeCurlController.setHostLayoutMutationInFlight(false)
		regeneratingReadableLayout = false
		playLikeCurlController.invalidate("viewer-replaced")
		playLikeCurlController.onEngineWebViewReplaced()
		observedEngineWebView = java.lang.ref.WeakReference(null)
		pageRasterPreparationController.invalidate(
			reason = "viewer-replaced",
			clearVisualPageIndex = true
		)
		removePageTurnPrewarmLayoutListener()
		pageRasterHostEventController.webViewAttachmentChanged(false)
		viewerContentContainer.removeAllViews()
		viewerContentContainer.addView(
			viewerView,
			LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
		)
		pageRasterHostEventController.webViewAttachmentChanged(
			viewerContentContainer.findDescendantWebView()?.isAttachedToWindow == true
		)
		requestPageTurnPrewarmWhenReady()
	}

	fun detachViewerContent(viewerView: View?) {
		if (viewerView?.parent === viewerContentContainer) {
			viewerContentContainer.removeView(viewerView)
		}
	}

	fun setVerticalPageDragPreview(value: Boolean) {
		if (verticalPageDragPreview == value) return
		dispatchPageHostLifecycleEvent(
			ReaderPageHostLifecycleEvent.ReaderSettingsChanged
		)
		verticalPageDragPreview = value
	}

	fun setScrolledFlow(value: Boolean) {
		if (scrolledFlow == value) return
		dispatchPageHostLifecycleEvent(
			ReaderPageHostLifecycleEvent.ReaderSettingsChanged
		)
		scrolledFlow = value
	}

	fun setLivingPlatesEnabled(enabled: Boolean, advanced: Boolean) {
		if (livingPlatesEnabled == enabled && livingAdvancedEnabled == advanced) return
		livingPlatesEnabled = enabled
		livingAdvancedEnabled = advanced
		if (enabled) {
			scheduleLivingPlateProbe()
		} else {
			forgetLivingPlates()
			playLikeCurlController.setLivingPlateStills(null)
		}
	}

	/** Living plates off or the layout replaced: page positions are dropped; plates coloured in stay coloured. */
	private fun forgetLivingPlates() {
		removeCallbacks(livingPlateProbe)
		livingPlatePages.clear()
		livingPlateOverlay.forget()
	}

	/**
	 * Coming back to a page with plates: they continue under the curl as they were left, so the
	 * page never shows them grey when it lifts. The probe that follows confirms or replaces them.
	 */
	private fun showRememberedLivingPlates(pageIndex: Int?) {
		if (!livingPlatesEnabled || livingPlatesCovered || pageIndex == null) return
		val targets = livingPlatePages[pageIndex] ?: return
		livingPlateOverlay.show(targets)
	}

	private fun stopLivingPlates() {
		removeCallbacks(livingPlateProbe)
		livingPlateOverlay.clear()
	}

	override fun onReaderJumpDispatched() {
		playLikeCurlController.supersedeCatchUpForExplicitJump()
		livingPlatesAwaitJumpLocation = true
		stopLivingPlates()
		closeDocumentFigures()
	}

	/**
	 * The startup cover and the preparation panel hide the page without moving it, so lifting
	 * them is when a book opened onto a plate starts its living plate.
	 */
	fun setLivingPlatesCovered(covered: Boolean) {
		if (livingPlatesCovered == covered) return
		livingPlatesCovered = covered
		if (covered) stopLivingPlates() else scheduleLivingPlateProbe()
	}

	/** A page settles: probe for plates once the curl surface and any raster shield are gone. */
	private fun scheduleLivingPlateProbe() {
		stopLivingPlates()
		closeDocumentFigures()
		livingPlateProbeAttempts = 0
		postDelayed(livingPlateProbe, LivingPlateSettleDelayMillis)
	}

	private fun probeLivingPlates() {
		if (livingPlatesAwaitJumpLocation || livingPlatesCovered || !isAttachedToWindow || windowVisibility != VISIBLE || shellCoverVisible) return
		val curlVisible = playLikeCurlController.surfaceView.alpha != 0f
		if (curlVisible || playLikeCurlController.ownsInlineRasterShieldPresentation) {
			if (++livingPlateProbeAttempts < LivingPlateProbeAttemptLimit) {
				postDelayed(livingPlateProbe, LivingPlateSettleDelayMillis)
			} else {
				Logger.i(KomikkuReaderNativeFrameHostTag, "living-plates probe gave up curl=$curlVisible shield=true")
				// Fail open: no reveal will start, so no plate may stay grey.
				releaseLivingPlateGrey(null)
			}
			return
		}
		val webView = viewerContentContainer.findDescendantWebView() ?: return
		val probedPage = pageTurnVisualPageIndex
		webView.evaluateJavascript(
			"(window.NavicReaderBridge && NavicReaderBridge.livingPlateRects) ? NavicReaderBridge.livingPlateRects() : ''"
		) { raw ->
			if (probedPage != pageTurnVisualPageIndex || !webView.isAttachedToWindow) return@evaluateJavascript
			documentFigureTargets = parseDocumentFigureTargets(webView, raw)
			val probed = livingPlateProbeScenes(raw)
			if (!livingPlatesEnabled) {
				// Fail open: plates drawn grey for a reveal that cannot run here are shown in colour.
				if (probed.plates.isNotEmpty() || probed.pending.isNotEmpty()) releaseLivingPlateGrey(null)
				return@evaluateJavascript
			}
			// A plate on screen still decoding: look again rather than leave it static.
			if (livingPlateProbePending(raw)) {
				if (++livingPlateProbeAttempts < LivingPlateProbeAttemptLimit) {
					postDelayed(livingPlateProbe, LivingPlateSettleDelayMillis)
				} else {
					releaseLivingPlateGrey(probed.pending)
				}
			}
			val targets = livingPlateTargets(webView, raw)
			// Fail open: a plate on screen with no target (image missing, too small) cannot colour in.
			readerLivingPlatesWithoutReveal(probed.plates, targets.map { it.sceneId })
				.takeIf { it.isNotEmpty() }
				?.let(::releaseLivingPlateGrey)
			probedPage?.let { page -> if (targets.isEmpty()) livingPlatePages.remove(page) else livingPlatePages[page] = targets }
			livingPlateOverlay.show(targets)
			// A turn away carries the plate on: its touch records the plate as drawn onto this page.
			playLikeCurlController.setLivingPlateStills(livingPlateOverlay::renderCurrentPlates)
		}
	}

	private fun parseDocumentFigureTargets(webView: WebView, raw: String?): List<Pair<String, android.graphics.Rect>> = runCatching {
		val json = org.json.JSONTokener(raw ?: return emptyList()).nextValue() as? String ?: return emptyList()
		if (json.isBlank()) return emptyList()
		val root = org.json.JSONObject(json)
		val figures = root.optJSONArray("figures") ?: return emptyList()
		val dpr = root.optDouble("dpr", 1.0).toFloat().takeIf { it > 0f } ?: 1f
		val webLocation = IntArray(2).also(webView::getLocationInWindow)
		val ownLocation = IntArray(2).also(this::getLocationInWindow)
		val offsetX = webLocation[0] - ownLocation[0]
		val offsetY = webLocation[1] - ownLocation[1]
		(0 until figures.length()).mapNotNull { index ->
			val figure = figures.optJSONObject(index) ?: return@mapNotNull null
			val sceneId = figure.optString("sceneId").takeIf { it.isNotBlank() } ?: return@mapNotNull null
			val left = offsetX + (figure.optDouble("left") * dpr).roundToInt()
			val top = offsetY + (figure.optDouble("top") * dpr).roundToInt()
			sceneId to android.graphics.Rect(
				left,
				top,
				left + (figure.optDouble("width") * dpr).roundToInt(),
				top + (figure.optDouble("height") * dpr).roundToInt()
			)
		}
	}.getOrDefault(emptyList())

	/** #82: a tap on a document figure shows the text it replaces, or brings the figure back, instead of turning. */
	private fun toggleDocumentFigureAt(x: Float, y: Float): Boolean {
		if (shellCoverVisible || chromeOverlayVisible) return false
		val sceneId = documentFigureTargets
			.firstOrNull { (_, bounds) -> bounds.contains(x.roundToInt(), y.roundToInt()) }
			?.first ?: return false
		val webView = viewerContentContainer.findDescendantWebView() ?: return false
		documentFigureRevealed = true
		webView.evaluateJavascript(
			"(window.NavicReaderBridge && NavicReaderBridge.toggleDocumentFigure) ? " +
				"NavicReaderBridge.toggleDocumentFigure(${org.json.JSONObject.quote(sceneId)}) : false",
			null
		)
		Logger.i(KomikkuReaderNativeFrameHostTag, "Reader document figure toggled scene=$sceneId")
		return true
	}

	/** Any page movement brings document figures back, so the live page matches its rasters again. */
	private fun closeDocumentFigures() {
		documentFigureTargets = emptyList()
		if (!documentFigureRevealed) return
		documentFigureRevealed = false
		viewerContentContainer.findDescendantWebView()?.evaluateJavascript(
			"(window.NavicReaderBridge && NavicReaderBridge.closeDocumentFigures) ? NavicReaderBridge.closeDocumentFigures() : 0",
			null
		)
	}

	/** Drops the grey of these plates (all when null) on the live page: their reveal cannot run or is done. */
	private fun releaseLivingPlateGrey(sceneIds: List<String>?) {
		val webView = viewerContentContainer.findDescendantWebView() ?: return
		val ids = sceneIds?.let { org.json.JSONArray(it).toString() } ?: "null"
		webView.evaluateJavascript(
			"(window.NavicReaderBridge && NavicReaderBridge.releaseLivingPlateGrey) ? NavicReaderBridge.releaseLivingPlateGrey($ids) : 0"
		) { released ->
			if (released != null && released != "0") {
				Logger.i(KomikkuReaderNativeFrameHostTag, "living-plates grey released scenes=${sceneIds?.joinToString(",") ?: "all"} count=$released")
			}
		}
	}

	private fun livingPlateProbeScenes(raw: String?): ReaderLivingPlateProbeScenes = runCatching {
		val json = org.json.JSONTokener(raw ?: return ReaderLivingPlateProbeScenes()).nextValue() as? String
			?: return ReaderLivingPlateProbeScenes()
		if (json.isBlank()) return ReaderLivingPlateProbeScenes()
		val root = org.json.JSONObject(json)
		val plates = root.optJSONArray("plates")
		val pending = root.optJSONArray("pendingScenes")
		ReaderLivingPlateProbeScenes(
			plates = (0 until (plates?.length() ?: 0)).mapNotNull { plates?.optJSONObject(it)?.optString("sceneId")?.takeIf(String::isNotBlank) },
			pending = (0 until (pending?.length() ?: 0)).mapNotNull { pending?.optString(it)?.takeIf(String::isNotBlank) }
		)
	}.getOrDefault(ReaderLivingPlateProbeScenes())

	private fun livingPlateProbePending(raw: String?): Boolean = runCatching {
		val json = org.json.JSONTokener(raw ?: return false).nextValue() as? String ?: return false
		json.isNotBlank() && org.json.JSONObject(json).optBoolean("pending", false)
	}.getOrDefault(false)

	private fun livingPlateTargets(webView: WebView, raw: String?): List<ReaderLivingPlateTarget> = runCatching {
		val json = org.json.JSONTokener(raw ?: return emptyList()).nextValue() as? String ?: return emptyList()
		if (json.isBlank()) return emptyList()
		val root = org.json.JSONObject(json)
		val dpr = root.optDouble("dpr", 1.0).toFloat().takeIf { it > 0f } ?: 1f
		val webLocation = IntArray(2).also(webView::getLocationInWindow)
		val ownLocation = IntArray(2).also(livingPlateOverlay::getLocationInWindow)
		val offsetX = webLocation[0] - ownLocation[0]
		val offsetY = webLocation[1] - ownLocation[1]
		val plates = root.optJSONArray("plates") ?: return emptyList()
		(0 until plates.length()).mapNotNull { index ->
			val plate = plates.optJSONObject(index) ?: return@mapNotNull null
			val image = livingPlateStorage.imageFilePath(plate.optString("sha256")) ?: return@mapNotNull null
			// Magic plays the video-model loop when it is on disk; otherwise the warp loop with its reveal.
			// Loops paused: the plate only inks in from its static image, whatever loops are cached.
			val advancedLoop = if (livingAdvancedEnabled && !ReaderLivingPlateLoopsPaused) {
				livingPlateStorage.livingFilePath(plate.optString("advancedLoopSha256"), "mp4")
			} else {
				null
			}
			val loop = if (ReaderLivingPlateLoopsPaused) {
				null
			} else {
				advancedLoop
					?: livingPlateStorage.livingFilePath(plate.optString("loopSha256"), "mp4")
					?: return@mapNotNull null
			}
			val reveal = if (ReaderLivingPlateLoopsPaused) null else livingPlateStorage.livingFilePath(plate.optString("revealSha256"), "png")
			if (!ReaderLivingPlateLoopsPaused && reveal == null && advancedLoop == null) return@mapNotNull null
			val left = offsetX + (plate.optDouble("left") * dpr).roundToInt()
			val top = offsetY + (plate.optDouble("top") * dpr).roundToInt()
			val bounds = android.graphics.Rect(
				left,
				top,
				left + (plate.optDouble("width") * dpr).roundToInt(),
				top + (plate.optDouble("height") * dpr).roundToInt()
			)
			if (bounds.width() < 8 || bounds.height() < 8) return@mapNotNull null
			val paperRgb = plate.optJSONArray("paperRgb")?.takeIf { it.length() == 3 }
				?.let { rgb -> android.graphics.Color.rgb(rgb.optInt(0, 255), rgb.optInt(1, 255), rgb.optInt(2, 255)) }
				?: android.graphics.Color.WHITE
			ReaderLivingPlateTarget(
				plate.optString("sceneId"), bounds, image, loop, reveal,
				advanced = advancedLoop != null,
				paperRgb = paperRgb,
				paperInk = plate.optDouble("paperInk", 1.0).toFloat().coerceIn(0f, 1f),
				paperImage = plate.optString("paper").substringAfter("base64,", "").takeIf { it.isNotEmpty() }
			)
		}
	}.getOrElse { error ->
		Logger.w(KomikkuReaderNativeFrameHostTag, "living-plates probe unreadable", error)
		emptyList()
	}

	fun setPageTurnCanvasEnabled(enabled: Boolean) {
		val supported = enabled && pageTurnBundleSource.isAvailable
		if (pageTurnCanvasEnabled == supported) {
			publishMergedPagePreparationState()
			return
		}
		if (!supported) {
			layoutReviewHold = false
			dispatchPageHostLifecycleEvent(
				ReaderPageHostLifecycleEvent.CanvasDisabled
			)
		}
		pageTurnCanvasEnabled = supported
		playLikeCurlController.setEnabled(supported)
		publishMergedPagePreparationState()
		if (supported) {
			requestPageTurnPrewarmWhenReady()
			commitStartupShellPresentationIfReady()
		} else {
			removePageTurnPrewarmLayoutListener()
			pageRasterPreparationController.invalidate("canvas-disabled")
		}
	}

	fun setPageTurnReadingDirection(direction: String?) {
		val normalized = direction?.trim()?.lowercase()
		if (pageTurnReadingDirection == normalized) return
		dispatchPageHostLifecycleEvent(
			ReaderPageHostLifecycleEvent.ReaderSettingsChanged
		)
		beginReadableLayoutRegeneration()
		pageTurnReadingDirection = normalized
		playLikeCurlController.pageTurnRightToLeft = normalized == "rtl"
		playLikeCurlController.invalidate(
			reason = "reading-direction",
			profileRegeneration = true
		)
		pageRasterPreparationController.invalidate(
			reason = "reading-direction",
			layoutRegeneration = regeneratingReadableLayout
		)
		requestPageTurnPrewarmWhenReady()
	}

	/** The book's cover tint, so the curl paints the back-cover strips while a page turns. */
	fun setBackCoverTint(value: String?) {
		playLikeCurlController.updateBackCoverTint(value)
	}

	fun setPageTurnBitmapQuality(value: String?) {
		val normalized = normalizeReaderPageBitmapQuality(value)
		if (pageTurnBitmapQuality == normalized) return
		dispatchPageHostLifecycleEvent(
			ReaderPageHostLifecycleEvent.ReaderSettingsChanged
		)
		beginReadableLayoutRegeneration()
		pageTurnBitmapQuality = normalized
		playLikeCurlController.updateBitmapQuality(normalized.persistedValue)
		pageRasterPreparationController.updateBitmapQuality(
			normalized.persistedValue,
			layoutRegeneration = regeneratingReadableLayout
		)
	}

	/** Background-preparation options (#57); host-only, so they never regenerate the layout. */
	fun setPageCacheOptions(scope: String?, layouts: String?) {
		pageRasterPreparationController.updatePageCacheOptions(scope, layouts)
	}

	private var bookPreparationListener: ((ReaderBookPreparationProgress) -> Unit)? = null

	/** While the other orientation is prepared (#70), it alone reports the book's progress. */
	fun setBookPreparation(listener: ((ReaderBookPreparationProgress) -> Unit)?) {
		bookPreparationListener = listener
		pageRasterPreparationController.setBookPreparationListener(
			listener?.let { current ->
				{ progress: ReaderBookPreparationProgress ->
					if (!alternateLayoutPreparation.bookPreparationActive) current(progress)
				}
			}
		)
		if (listener == null) setBookPreparationAlternate(null)
	}

	private var bookPreparationRetryKey = 0

	fun setBookPreparationRetryKey(retryKey: Int) {
		if (retryKey == bookPreparationRetryKey) return
		bookPreparationRetryKey = retryKey
		if (!alternateLayoutPreparation.retryBook()) pageRasterPreparationController.retryBookPreparation()
	}

	private var bookPreparationAlternate: ReaderPreparationOrientation? = null

	/**
	 * #70 "Both layouts": once the current orientation is prepared, the other one is prepared in
	 * the background without rotating the device; null stops it.
	 */
	fun setBookPreparationAlternate(orientation: ReaderPreparationOrientation?) {
		val listener = bookPreparationListener
		val requested = orientation?.takeIf { listener != null }
		if (requested == bookPreparationAlternate) return
		bookPreparationAlternate = requested
		if (requested == null || listener == null) {
			alternateLayoutPreparation.stopBook()
		} else {
			alternateLayoutPreparation.prepareBook(requested) { progress -> bookPreparationListener?.invoke(progress) }
		}
	}

	override fun acquireSettingsMutation(
		requestId: Long,
		onReadiness: (ReaderSettingsWebViewMutationReadiness) -> Unit
	) {
		// The curl's live re-anchor holds the same exclusive WebView claim; a settings change from the
		// reader outranks it (two quick changes used to crash with "exclusive claim already exists").
		playLikeCurlController.yieldInitialLivePresentationAuthority()
		settingsWebViewMutationCoordinator.acquireSettingsMutation(
			requestId,
			onReadiness
		)
	}

	fun setPageTurnSnapshotKey(snapshotKey: Int, layoutKey: Int) {
		if (pageTurnSnapshotKey == snapshotKey) return
		dispatchPageHostLifecycleEvent(
			ReaderPageHostLifecycleEvent.ReaderSettingsChanged
		)
		beginReadableLayoutRegeneration()
		if (regeneratingReadableLayout) {
			if (!layoutReviewHold) {
				layoutReviewOriginSnapshotKey = pageTurnSnapshotKey
				layoutReviewOriginLayoutKey = pageTurnLayoutKey
			}
			// Settings put back to the layout the reader already had: nothing left to review. A
			// visual-only change (theme, paper, highlight) keeps the layout: it regenerates unasked.
			val wasHeld = layoutReviewHold
			layoutReviewHold = snapshotKey != layoutReviewOriginSnapshotKey &&
				layoutKey != layoutReviewOriginLayoutKey &&
				pageTurnCanvasEnabled
			if (wasHeld && !layoutReviewHold) publishMergedPagePreparationState()
		}
		pageTurnSnapshotKey = snapshotKey
		pageTurnLayoutKey = layoutKey
		playLikeCurlController.setSnapshotKey(snapshotKey)
		pageRasterPreparationController.invalidate(
			reason = "settings-changed",
			layoutRegeneration = regeneratingReadableLayout
		)
		requestPageTurnPrewarmWhenReady()
		// The vertical and strip modes report no new ready key after a settings change.
		refreshPageBackdropWhenSettled()
	}

	fun setPageTurnContentReadyKey(contentReadyKey: String?) {
		if (pageTurnContentReadyKey == contentReadyKey) {
			publishMergedPagePreparationState()
			return
		}
		pageTurnContentReadyKey = contentReadyKey
		pageRasterHostEventController.contentReadyKeyChanged(contentReadyKey)
		publishMergedPagePreparationState()
		if (contentReadyKey == null) return
		Logger.i(
			KomikkuReaderNativeFrameHostTag,
			"Page-turn pagination content ready key=${contentReadyKey.hashCode()}"
		)
		playLikeCurlController.onHostContentReady()
		refreshPageBackdropWhenSettled()
	}

	fun setPageTurnPaginationStatus(status: String?) {
		if (pageTurnPaginationStatus == status) return
		pageTurnPaginationStatus = status
		playLikeCurlController.updatePaginationReadiness(
			readerPagePaginationReadiness(status)
		)
	}

	fun setWhispersyncFlowClock(clock: ReaderWordSyncFlowClock?) {
		playLikeCurlController.setWhispersyncFlowClock(clock)
	}

	fun setWhispersyncOverlay(
		active: Boolean,
		receipt: ReaderWhispersyncAnchorReceipt?,
		highlight: ReaderWhispersyncHighlightPaint
	) {
		val anchorAvailable = receipt != null
		val requestAuthority = readerWhispersyncAuthorityRestorationRequested(
			previousActive = whispersyncOverlayActive,
			previousAnchorAvailable = whispersyncAnchorAvailable,
			active = active,
			anchorAvailable = anchorAvailable
		)
		whispersyncOverlayActive = active
		whispersyncAnchorAvailable = anchorAvailable
		playLikeCurlController.setWhispersyncOverlay(
			receipt,
			highlight
		)
		if (requestAuthority) {
			playLikeCurlController.onWhispersyncOverlayAnchorUnavailable()
		}
	}

	fun setWhispersyncCueMap(
		state: ReaderWhispersyncCueMapState,
		onHoldOutcome: (Int, ReaderWhispersyncCueMapHoldOutcome) -> Unit,
		onSeekRequested: (Int) -> Unit
	) {
		whispersyncCueMapView.onHoldOutcome = onHoldOutcome
		whispersyncCueMapView.onSeekRequested = onSeekRequested
		whispersyncCueMapView.setPresentation(state)
	}

	fun cancelWhispersyncCueMapForChrome() {
		whispersyncCueMapView.cancelForChrome()
	}

	fun setPageTurnVisualLocation(
		pageIndex: Int?,
		reason: String?,
		currentFoliateSessionId: String,
		acknowledgement: ReaderPageTurnSettlementAck?
	) {
		require(currentFoliateSessionId.isNotBlank())
		val normalized = pageIndex?.takeIf { it >= 0 }
		if (
			pageTurnVisualPageIndex == normalized &&
			pageTurnVisualLocationReason == reason &&
			pageTurnFoliateSessionId == currentFoliateSessionId &&
			pageTurnSettlementAck == acknowledgement
		) return

		val sessionChanged =
			pageTurnFoliateSessionId != null &&
				pageTurnFoliateSessionId != currentFoliateSessionId
		if (sessionChanged) {
			dispatchPageHostLifecycleEvent(
				ReaderPageHostLifecycleEvent.ExternalRelocation
			)
		}
		val visualLocationBecameKnown = pageTurnVisualPageIndex == null && normalized != null
		val jumpLanded = livingPlatesAwaitJumpLocation
		livingPlatesAwaitJumpLocation = false
		if (pageTurnVisualPageIndex != normalized || sessionChanged || jumpLanded) {
			scheduleLivingPlateProbe()
			refreshPageBackdropWhenSettled()
			if (sessionChanged) livingPlatePages.clear() else showRememberedLivingPlates(normalized)
		}
		pageTurnFoliateSessionId = currentFoliateSessionId
		playLikeCurlController.setFoliateSessionId(currentFoliateSessionId)
		val origin = if (sessionChanged) {
			ReaderPageVisualLocationOrigin.External
		} else {
			playLikeCurlController.visualLocationOrigin(
				normalized,
				acknowledgement
			)
		}
		if (!sessionChanged && origin == ReaderPageVisualLocationOrigin.External) {
			dispatchPageHostLifecycleEvent(
				ReaderPageHostLifecycleEvent.ExternalRelocation
			)
		}
		pageTurnVisualPageIndex = normalized
		pageTurnVisualLocationReason = reason
		pageTurnSettlementAck = acknowledgement
		playLikeCurlController.synchronizeVisualPageIndex(
			normalized,
			reason,
			acknowledgement
		)
		val settledPageAcknowledged = origin == ReaderPageVisualLocationOrigin.StaleAcknowledgement &&
			playLikeCurlController.acknowledgesSettledPage(normalized)
		if (origin == ReaderPageVisualLocationOrigin.StaleAcknowledgement) {
			Logger.i(
				KomikkuReaderNativeFrameHostTag,
				"reader-visual-location stale-acknowledgement page=$normalized reason=$reason " +
					"settledPage=$settledPageAcknowledged"
			)
		}
		if (
			origin != ReaderPageVisualLocationOrigin.StaleAcknowledgement ||
			settledPageAcknowledged
		) {
			pageRasterPreparationController.synchronizeVisualPageIndex(normalized, reason)
		}
		// Prewarm admission needs a visual page; readiness signals that arrived while it
		// was unknown (for example a rebuilt host mid-book) must not be lost.
		if (visualLocationBecameKnown) requestPageTurnPrewarmWhenReady()
		commitStartupShellPresentationIfReady()
	}

	fun setShellCoverVisible(visible: Boolean) {
		if (shellCoverVisible == visible) return
		val preservePreparedHandoff = !visible && consumeStartupShellPreparedHandoff()
		if (visible) {
			dispatchPageHostLifecycleEvent(
				ReaderPageHostLifecycleEvent.ShellCoverShown
			)
		}
		shellCoverVisible = visible
		if (!visible) resetShellCoverSwipeOffset()
		if (visible) {
			regeneratingReadableLayout = false
			layoutReviewHold = false
			removePageTurnPrewarmLayoutListener()
			playLikeCurlController.invalidate("shell-cover-visible")
			pageRasterPreparationController.invalidate("shell-cover-visible")
		} else if (!preservePreparedHandoff) {
			pageRasterPreparationController.invalidateCurrentVisualSnapshot("shell-cover-hidden")
		} else {
			playLikeCurlController.releaseStartupShellPresentation()
		}
		requestPageTurnPrewarmWhenReady()
		commitStartupShellPresentationIfReady()
	}

	fun setPageOperationPolicy(policy: ReaderPageOperationPolicy) {
		pageOperationPolicy = policy
		pageInputSettlementHostController.updateOperationPolicy(policy)
		playLikeCurlController.setPageOperationPolicy(policy)
	}

	fun setPagePreparationRetryKey(retryKey: Int) {
		if (pagePreparationRetryKey == retryKey) return
		val shouldRetry = pagePreparationRetryKey != Int.MIN_VALUE && retryKey > pagePreparationRetryKey
		pagePreparationRetryKey = retryKey
		if (!shouldRetry) return
		if (layoutReviewHold) {
			// "Keep layout": the relayout session starts now.
			layoutReviewHold = false
			publishMergedPagePreparationState()
			requestPageTurnPrewarmWhenReady()
			return
		}
		val webView = viewerContentContainer.findDescendantWebView()
		observeEngineWebView(webView)
		if (passiveRasterPreparationAdapter?.isAvailable != true && webView != null) {
			closePassiveRasterPreparationAdapter()
			replacePassiveRasterPreparationAdapter(webView)
		}
		val preparationGeneration =
			pageRasterPreparationController.retryPreparation() ?: return
		playLikeCurlController.retryPreparation(preparationGeneration)
	}

	// A replaced engine WebView (renderer loss rebuild) is reported as detach + attach so preparation
	// waits for the new runtime's location, and persistence is rebound to the live WebView.
	private fun observeEngineWebView(webView: WebView?) {
		val previous = observedEngineWebView.get()
		if (webView !== previous) {
			if (previous != null) {
				pageRasterHostEventController.webViewAttachmentChanged(false)
				playLikeCurlController.onEngineWebViewReplaced()
			}
			observedEngineWebView = java.lang.ref.WeakReference(webView)
			webView?.let(pageTurnBundleSource::bindForegroundWebView)
		}
		pageRasterHostEventController.webViewAttachmentChanged(webView?.isAttachedToWindow == true)
	}

	private fun onPreparedActiveDeckChanged(deck: ReaderPagePreparedActiveDeck?) {
		val previous = preparedActiveDeck
		val ownership = foregroundWebViewOwnership.snapshot()
		preparedActiveDeck = deck
		if (
			deck != null &&
			previous != null &&
			previous != deck &&
			(
				ownership.liveClaims > 0 ||
				ownership.restorationCallbacks > 0
			)
		) {
			destinationDeckPrewarmPending = true
		}
		pageRasterPreparationController.onPreparedActiveDeckChanged(deck)
		resumeDestinationDeckPrewarmIfReady()
	}

	private fun resumeDestinationDeckPrewarmIfReady() {
		if (!destinationDeckPrewarmPending) return
		if (preparedActiveDeck == null) return
		destinationDeckPrewarmPending = false
		requestPageTurnPrewarmWhenReady()
	}

	private fun onForegroundWebViewPassiveMutationReleased() {
		if (task4ResourceTeardownStarted) return
		playLikeCurlController.onForegroundWebViewPassiveMutationReleased()
	}

	private fun onPassiveRasterMemoryPressure(reason: String) {
		if (task4ResourceTeardownStarted) return
		closePassiveRasterPreparationAdapter()
		Logger.i(
			KomikkuReaderNativeFrameHostTag,
			"Passive raster session retired reason=$reason"
		)
	}

	private fun onPassiveRasterPreparationAvailable() {
		if (task4ResourceTeardownStarted) return
		pageRasterPreparationController.onPassiveRasterPreparationAvailable()
	}

	private fun onCanonicalLiveCommitIssued(): Boolean {
		if (task4ResourceTeardownStarted) return false
		return pageRasterPreparationController.onCanonicalLiveCommitIssued()
	}

	private fun onCanonicalLiveCommitRecoveryFailed(
		deferredSessionId: Long
	): Boolean {
		if (task4ResourceTeardownStarted) return false
		return pageRasterPreparationController.onCanonicalLiveCommitRecoveryFailed(
			deferredSessionId
		)
	}

	private fun replacePassiveRasterPreparationAdapter(webView: WebView): Boolean {
		if (webView.width <= 0 || webView.height <= 0) return true
		val geometry = ReaderPassiveRasterGeometry(
			viewportWidth = webView.width,
			viewportHeight = webView.height,
			captureLeft = 0,
			captureTop = 0,
			captureRight = webView.width,
			captureBottom = webView.height
		)
		if (
			passiveRasterPreparationGeometry == geometry &&
			passiveRasterPreparationAdapter?.isRetired == false
		) return true
		closePassiveRasterPreparationAdapter()
		val activity = context as? Activity ?: return false
		passiveRasterCaptureEpoch = if (passiveRasterCaptureEpoch == Long.MAX_VALUE) {
			0L
		} else {
			passiveRasterCaptureEpoch + 1L
		}
		val runtimeIdentity = Any()
		val runtime = ReaderPassiveRasterWebViewHost.openOrNull(
			activity = activity,
			passiveSessionId = UUID.randomUUID().toString(),
			viewportGeometry = geometry,
			onRendererGone = {
				post {
					if (!passiveRasterRendererLossFence.isCurrent(runtimeIdentity)) {
						return@post
					}
					closePassiveRasterPreparationAdapter()
					requestPageTurnPrewarmWhenReady()
				}
			}
		) ?: return false
		val session = ReaderPassiveRasterPrototypeSession(
			runtime = runtime,
			releaseRaster = { bitmap: Bitmap ->
				bitmap.takeUnless { it.isRecycled }?.recycle()
			}
		)
		passiveRasterPreparationAdapter = ReaderPassiveRasterPreparationAdapter(
			session = session,
			liveManifestPort = ReaderPageLivePassiveRasterManifestPort {
				viewerContentContainer.findDescendantWebView()
			},
			bundleSource = pageTurnBundleSource,
			initialCaptureEpoch = passiveRasterCaptureEpoch
		)
		passiveRasterRendererLossFence.replace(runtimeIdentity)
		passiveRasterPreparationGeometry = geometry
		if (observedHostLifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != true) {
			passiveRasterPreparationAdapter?.pause()
		} else if (passiveRasterPreparationAdapter?.isAvailable == true) {
			onPassiveRasterPreparationAvailable()
		}
		return true
	}

	private fun closePassiveRasterPreparationAdapter() {
		alternateLayoutPreparation.cancel("passive-host-closed")
		passiveRasterRendererLossFence.clear()
		passiveRasterPreparationAdapter?.close()
		passiveRasterPreparationAdapter = null
		passiveRasterPreparationGeometry = null
	}

	private fun requestPageTurnPrewarmWhenReady() {
		// One session per relayout: it starts when the settings mutation finishes.
		if (settingsMutationInFlight) return
		// The reader is still checking a new layout on the live page: nothing is prepared yet.
		if (layoutReviewHold) return
		if (pageRasterPreparationController.hasFailedPreparation()) return
		if (
			task4ResourceTeardownStarted ||
			!pageTurnCanvasEnabled ||
			!isAttachedToWindow
		) return
		if (!coldOwnershipAdmitted) {
			coldOwnershipAdmission.requestColdBaseline()
			return
		}
		if (!startPassiveRasterRuntimeEarly()) {
			removePageTurnPrewarmLayoutListener()
			pageRasterPreparationController.onPassiveRasterStartupFailed()
			return
		}
		if (
			pageTurnVisualPageIndex == null ||
			pageTurnPrewarmLayoutListener != null
		) return
		pageTurnPrewarmLayoutSignature = null
		pageTurnPrewarmStableFrameCount = 0
		val listener = ViewTreeObserver.OnPreDrawListener {
			if (
				task4ResourceTeardownStarted ||
				!pageTurnCanvasEnabled ||
				!isAttachedToWindow
			) {
				removePageTurnPrewarmLayoutListener()
				return@OnPreDrawListener true
			}
			val webView = viewerContentContainer.findDescendantWebView()
			observeEngineWebView(webView)
			if (
				webView == null ||
				!webView.isAttachedToWindow ||
				width <= 0 ||
				height <= 0 ||
				webView.width <= 0 ||
				webView.height <= 0 ||
				isLayoutRequested ||
				webView.isLayoutRequested
			) return@OnPreDrawListener true
			val profileEpoch = rasterProfileEpoch
			val signature = pageTurnPrewarmLayoutSignature(webView, profileEpoch ?: 0L)
			if (profileEpoch != null) {
				pageRasterHostEventController.layoutSignatureMeasured(signature)
			}
			if (signature == pageTurnPrewarmLayoutSignature) {
				pageTurnPrewarmStableFrameCount += 1
			} else {
				pageTurnPrewarmLayoutSignature = signature
				pageTurnPrewarmStableFrameCount = 1
			}
			if (pageTurnPrewarmStableFrameCount < PageTurnPrewarmRequiredStableFrames) {
				postInvalidateOnAnimation()
				return@OnPreDrawListener true
			}
			if (pageTurnPrewarmStableFrameCount == PageTurnPrewarmRequiredStableFrames) {
				playLikeCurlController.onHostContentReady()
			}
			if (!replacePassiveRasterPreparationAdapter(webView)) {
				removePageTurnPrewarmLayoutListener()
				pageRasterPreparationController.onPassiveRasterStartupFailed()
				return@OnPreDrawListener true
			}
			if (passiveRasterPreparationAdapter?.isAvailable != true) {
				postInvalidateOnAnimation()
				return@OnPreDrawListener true
			}
			onPassiveRasterPreparationAvailable()
			if (profileEpoch == null) {
				postInvalidateOnAnimation()
				return@OnPreDrawListener true
			}
			if (!rasterPaginationReady) {
				removePageTurnPrewarmLayoutListener()
				return@OnPreDrawListener true
			}
			if (pageRasterPreparationController.prewarmAdjacent()) {
				removePageTurnPrewarmLayoutListener()
			}
			true
		}
		pageTurnPrewarmLayoutListener = listener
		viewTreeObserver.addOnPreDrawListener(listener)
		postInvalidateOnAnimation()
	}

	// The prewarm listener below still (re)creates the runtime when geometry differs; this only lets
	// the offscreen runtime boot in parallel with the publication load on cold open.
	private fun startPassiveRasterRuntimeEarly(): Boolean {
		if (passiveRasterPreparationAdapter?.isRetired == false) return true
		if (observedHostLifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != true) return true
		val webView = viewerContentContainer.findDescendantWebView() ?: return true
		if (!webView.isAttachedToWindow || webView.isLayoutRequested) return true
		return replacePassiveRasterPreparationAdapter(webView)
	}

	private fun pageTurnPrewarmLayoutSignature(
		webView: WebView,
		profileEpoch: Long
	): ReaderPageLayoutSignature = ReaderPageLayoutSignature(
		widthPx = webView.width,
		heightPx = webView.height,
		layoutDirection = layoutDirection,
		rasterProfileEpoch = profileEpoch
	)

	private fun removePageTurnPrewarmLayoutListener() {
		val listener = pageTurnPrewarmLayoutListener ?: return
		pageTurnPrewarmLayoutListener = null
		pageTurnPrewarmLayoutSignature = null
		pageTurnPrewarmStableFrameCount = 0
		if (viewTreeObserver.isAlive) viewTreeObserver.removeOnPreDrawListener(listener)
	}

	private var finalHostLifecycleEvent: ReaderPageHostLifecycleEvent? = null
	private var physicalPointerDeliveryClosed = false
	private var task4ResourceTeardownStarted = false
	private var task4Teardown: Deferred<Unit>? = null
	val hostResourcesTornDown: Boolean
		get() = task4ResourceTeardownStarted
	private var observedHostLifecycle: Lifecycle? = null

	private val hostLifecycleObserver = object : DefaultLifecycleObserver {
		override fun onResume(owner: LifecycleOwner) {
			passiveRasterPreparationAdapter?.resume()
			pageRasterHostEventController.lifecycleResumedChanged(true)
			playLikeCurlController.onHostResumedChanged(true)
			requestPageTurnPrewarmWhenReady()
		}

		override fun onPause(owner: LifecycleOwner) {
			passiveRasterPreparationAdapter?.pause()
			alternateLayoutPreparation.cancel("paused")
			pageRasterHostEventController.lifecycleResumedChanged(false)
			playLikeCurlController.onHostResumedChanged(false)
		}

		override fun onStop(owner: LifecycleOwner) {
			passiveRasterPreparationAdapter?.pause()
			alternateLayoutPreparation.cancel("stopped")
			pageRasterHostEventController.lifecycleResumedChanged(false)
			playLikeCurlController.onHostResumedChanged(false)
		}

		override fun onDestroy(owner: LifecycleOwner) {
			closePassiveRasterPreparationAdapter()
			pageRasterHostEventController.lifecycleResumedChanged(false)
			playLikeCurlController.onHostResumedChanged(false)
			beginFinalHostLifecycle(ReaderPageHostLifecycleEvent.Destroyed)
		}
	}

	override fun onAttachedToWindow() {
		super.onAttachedToWindow()
		observedHostLifecycle = findViewTreeLifecycleOwner()?.lifecycle
			?.also { lifecycle ->
				lifecycle.addObserver(hostLifecycleObserver)
				val resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
				pageRasterHostEventController.lifecycleResumedChanged(resumed)
				playLikeCurlController.onHostResumedChanged(resumed)
			}
		pageRasterHostEventController.webViewAttachmentChanged(
			viewerContentContainer.findDescendantWebView()?.isAttachedToWindow == true
		)
		playLikeCurlController.onHostAttached()
		ReaderPageBackdropSource.capture = pageBackdropCapture
		requestPageTurnPrewarmWhenReady()
	}

	private val legacyGestureDetector = KomikkuGestureDetectorWithLongTap(
		context,
		object : KomikkuGestureDetectorWithLongTap.Listener() {
			override fun onDown(event: MotionEvent): Boolean = true

			override fun onSingleTapConfirmed(event: MotionEvent): Boolean =
				onLegacySingleTapConfirmed(event)

			override fun onDoubleTap(event: MotionEvent): Boolean =
				onLegacySingleTapConfirmed(event)

			override fun onDoubleTapEvent(event: MotionEvent): Boolean =
				if (event.actionMasked == MotionEvent.ACTION_UP) {
					onLegacySingleTapConfirmed(event)
				} else {
					true
				}

			override fun onLongTapConfirmed(event: MotionEvent) {
				nativeTapLongConfirmed = true
				logReaderLongTap()
				performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
				onContentLongPress(event.x, event.y, width, height)
			}
		}
	)

	private val playLikeCurlGestureDetector = KomikkuGestureDetectorWithLongTap(
		context,
		object : KomikkuGestureDetectorWithLongTap.Listener() {
			override fun onDown(event: MotionEvent): Boolean = true

			override fun onSingleTapConfirmed(event: MotionEvent): Boolean =
				onPlayLikeCurlSingleTapConfirmed(downTimeMillis = event.downTime)

			override fun onSingleTapSuperseded(event: MotionEvent): Boolean =
				onPlayLikeCurlSingleTapConfirmed(downTimeMillis = event.downTime)

			override fun onDoubleTap(event: MotionEvent): Boolean =
				onPlayLikeCurlFirstDoubleTapConfirmed()

			override fun onDoubleTapEvent(event: MotionEvent): Boolean =
				if (event.actionMasked == MotionEvent.ACTION_UP) {
					onPlayLikeCurlSingleTapConfirmed(downTimeMillis = event.downTime)
				} else {
					true
				}

			override fun onLongTapConfirmed(event: MotionEvent) {
				val dispatch = pageInputSettlementHostController.claimContentAction(
					downTimeMillis = event.downTime
				)
				if (dispatch.route != ReaderPagePointerRoute.Content) return
				nativeTapLongConfirmed = true
				revokeViewerContentPointerStreamIfSuppressed(event)
				if (shouldSuppressViewerContentInput) return
				logReaderLongTap()
				performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
				onContentLongPress(event.x, event.y, width, height)
			}
		}
	)

	private fun logReaderTapAction(action: KomikkuNavigationRegion) {
		Logger.i(
			KomikkuReaderNativeFrameHostTag,
			"Reader native tap action=$action"
		)
	}

	private fun logReaderLongTap() {
		Logger.i(
			KomikkuReaderNativeFrameHostTag,
			"Reader native long tap"
		)
	}

	private fun onLegacySingleTapConfirmed(event: MotionEvent): Boolean {
		if (width <= 0 || height <= 0) return false
		if (toggleDocumentFigureAt(event.x, event.y)) return true
		val point = KomikkuPoint(
			x = (event.x / width.toFloat()).coerceIn(0f, 1f),
			y = (event.y / height.toFloat()).coerceIn(0f, 1f)
		)
		val action = if (shellCoverVisible) {
			shellCoverNavigator.getAction(point)
		} else {
			navigator.getAction(point)
		}
		logReaderTapAction(action)
		if (chromeOverlayVisible && action != KomikkuNavigationRegion.MENU) return true
		dispatchLegacySingleTapAction(action)
		return true
	}

	private fun onPlayLikeCurlSingleTapConfirmed(downTimeMillis: Long): Boolean {
		val tap = pageInputSettlementHostController.takeDelayedTap(
			downTimeMillis = downTimeMillis
		) ?: return false
		return dispatchPlayLikeCurlDelayedTap(tap)
	}

	private fun onPlayLikeCurlFirstDoubleTapConfirmed(): Boolean {
		val tap = pageInputSettlementHostController.takeOldestDelayedTap()
			?: return false
		return dispatchPlayLikeCurlDelayedTap(tap)
	}

	private fun dispatchPlayLikeCurlDelayedTap(
		tap: ReaderPageContentGestureToken
	): Boolean {
		if (width <= 0 || height <= 0) {
			completeHostGesture(
				tap.gestureId,
				ReaderPageGestureTerminalOutcome.CancelledByUser
			)
			return false
		}
		if (toggleDocumentFigureAt(tap.x, tap.y)) {
			completeHostDelayedTap(
				tap.gestureId,
				ReaderPageGestureTerminalOutcome.CompletedTapAction
			)
			return true
		}
		val point = KomikkuPoint(
			x = (tap.x / width.toFloat()).coerceIn(0f, 1f),
			y = (tap.y / height.toFloat()).coerceIn(0f, 1f)
		)
		val action = navigator.getAction(point)
		logReaderTapAction(action)
		if (chromeOverlayVisible && action != KomikkuNavigationRegion.MENU) {
			completeHostDelayedTap(
				tap.gestureId,
				ReaderPageGestureTerminalOutcome.CompletedTapAction
			)
			return true
		}
		when (
			val result = dispatchPlayLikeCurlSingleTapAction(
				action = action,
				gestureId = tap.gestureId
			)
		) {
			ReaderPageTapDispatchResult.Settling,
			ReaderPageTapDispatchResult.TerminalPublished -> Unit
			is ReaderPageTapDispatchResult.CompleteInHost -> {
				completeHostDelayedTap(
					tap.gestureId,
					result.outcome
				)
			}
		}
		return true
	}

	private fun dispatchLegacySingleTapAction(action: KomikkuNavigationRegion) {
		if (
			canvasShellTransitionConsumesPageAction() &&
			action != KomikkuNavigationRegion.MENU
		) {
			return
		}
		if (action != KomikkuNavigationRegion.MENU) {
			onAction(action)
			return
		}
		if (shellCoverVisible) {
			onAction(action)
			return
		}
		onAction(KomikkuNavigationRegion.MENU)
	}

	private fun playLikeCurlPageChangeFor(action: KomikkuNavigationRegion): PageChange? {
		val direction = when (action) {
			KomikkuNavigationRegion.NEXT -> ReaderPageTurnDirection.Next
			KomikkuNavigationRegion.PREV -> ReaderPageTurnDirection.Previous
			KomikkuNavigationRegion.RIGHT -> readerTapZonePageTurnDirectionFor(
				ReaderTapZoneAction.Right,
				pageTurnReadingDirection
			)
			KomikkuNavigationRegion.LEFT -> readerTapZonePageTurnDirectionFor(
				ReaderTapZoneAction.Left,
				pageTurnReadingDirection
			)
			KomikkuNavigationRegion.MENU -> null
		}
		return when (direction) {
			ReaderPageTurnDirection.Next -> PageChange.NEXT
			ReaderPageTurnDirection.Previous -> PageChange.PREVIOUS
			null -> null
		}
	}

	private fun dispatchPlayLikeCurlSingleTapAction(
		action: KomikkuNavigationRegion,
		gestureId: Long
	): ReaderPageTapDispatchResult {
		val pageChange = playLikeCurlPageChangeFor(action)
		if (pageChange != null) {
			return when (tapTurnController.turn(gestureId, pageChange)) {
				ReaderPageTurnStartResult.Settling ->
					ReaderPageTapDispatchResult.Settling
				is ReaderPageTurnStartResult.TerminalPublished ->
					ReaderPageTapDispatchResult.TerminalPublished
			}
		}

		onAction(action)
		return ReaderPageTapDispatchResult.CompleteInHost(
			ReaderPageGestureTerminalOutcome.CompletedTapAction
		)
	}

	override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
		if (physicalDispatchMode == ReaderPagePhysicalDispatchMode.PlayLikeCurl) {
			return false
		}
		return interceptLegacyReaderPointerEvent(event)
	}

	private fun interceptLegacyReaderPointerEvent(event: MotionEvent): Boolean {
		when (event.actionMasked) {
			MotionEvent.ACTION_DOWN -> {
				nativeTapCandidate = true
				nativeTapCancelledByDrag = false
				nativeTapLongConfirmed = false
				nativeSwipeIntercepted = false
				swipeStartX = event.x
				swipeStartY = event.y
				if (readerLegacyHostInterceptsPointerOnDown(shellCoverVisible, scrolledFlow)) return true
				return false
			}
			MotionEvent.ACTION_MOVE -> {
				if (nativeTapMovedBeyondSlop(event.x, event.y)) {
					nativeTapCandidate = false
				}
				if (
					readerLegacyHostHandlesReadableSwipe(shellCoverVisible, scrolledFlow) &&
					!horizontalSwipeDispatched &&
					nativeHorizontalSwipeMovedBeyondSlop(event.x, event.y)
				) {
					nativeSwipeIntercepted = true
					return true
				}
				return false
			}
			MotionEvent.ACTION_UP -> return nativeSwipeIntercepted
			MotionEvent.ACTION_CANCEL,
			MotionEvent.ACTION_POINTER_DOWN -> {
				clearLegacyNativeTapState()
				return false
			}
			else -> return false
		}
	}

	override fun onTouchEvent(event: MotionEvent): Boolean = true

	private fun shouldUsePlayLikeCurlPointerRouter(): Boolean =
		pageTurnCanvasEnabled &&
			!verticalPageDragPreview &&
			!shellCoverVisible

	override fun dispatchTouchEvent(event: MotionEvent): Boolean {
		if (event.actionMasked == MotionEvent.ACTION_DOWN) {
			check(physicalDispatchMode == null) {
				"A physical pointer dispatch mode is already active"
			}
			physicalDispatchMode = when {
				whispersyncCueMapView.hitTest(event.x, event.y) != null ->
					ReaderPagePhysicalDispatchMode.CueMap
				shouldUsePlayLikeCurlPointerRouter() -> ReaderPagePhysicalDispatchMode.PlayLikeCurl
				!readerLegacyHostHandlesReadableSwipe(shellCoverVisible, scrolledFlow) ->
					ReaderPagePhysicalDispatchMode.ScrolledContent
				else -> ReaderPagePhysicalDispatchMode.Legacy
			}
			pageRasterPreparationController.onPointerInteractionChanged(true)
		}

		val handled = when (physicalDispatchMode) {
			ReaderPagePhysicalDispatchMode.CueMap ->
				whispersyncCueMapView.dispatchCuePointerEvent(event)
			ReaderPagePhysicalDispatchMode.PlayLikeCurl ->
				dispatchPlayLikeCurlPointerEvent(event)
			ReaderPagePhysicalDispatchMode.Legacy ->
				dispatchLegacyReaderPointerEvent(event)
			ReaderPagePhysicalDispatchMode.ScrolledContent ->
				dispatchScrolledContentPointerEvent(event)
			null -> super.dispatchTouchEvent(event)
		}

		if (
			event.actionMasked == MotionEvent.ACTION_UP ||
			event.actionMasked == MotionEvent.ACTION_CANCEL
		) {
			pageRasterPreparationController.onPointerInteractionChanged(false)
			physicalDispatchMode = null
		}
		return handled
	}

	private fun dispatchLegacyReaderPointerEvent(event: MotionEvent): Boolean {
		val handled = super.dispatchTouchEvent(event)
		return observeLegacyReaderPointerEvent(event, handled)
	}

	/**
	 * The curl surface lies above the page and takes every touch the view tree offers it, also while
	 * the scrolling modes don't use it: they give the page its touches directly. The host keeps the
	 * stream, also when the page declines it, so the UP or CANCEL that ends it always arrives.
	 */
	private fun dispatchScrolledContentPointerEvent(event: MotionEvent): Boolean {
		interceptLegacyReaderPointerEvent(event)
		observeLegacyReaderPointerEvent(event, viewerContentContainer.dispatchTouchEvent(event))
		return true
	}

	private fun observeLegacyReaderPointerEvent(event: MotionEvent, handled: Boolean): Boolean {
		handleSwipeTouchEvent(event)
		if (
			!horizontalSwipeDispatched &&
			!nativeSwipeIntercepted &&
			!nativeTapCancelledByDrag
		) {
			legacyGestureDetector.onTouchEvent(event)
		}
		val consumed = handled || nativeSwipeIntercepted || horizontalSwipeDispatched
		if (
			event.actionMasked == MotionEvent.ACTION_UP ||
			event.actionMasked == MotionEvent.ACTION_CANCEL
		) {
			clearLegacyNativeTapState()
		}
		return consumed
	}

	private fun dispatchPlayLikeCurlPointerEvent(event: MotionEvent): Boolean {
		val pointerEvent: ReaderPageHostPointerEvent? = when (event.actionMasked) {
			MotionEvent.ACTION_DOWN -> ReaderPageHostPointerEvent.Down(
				x = event.x,
				y = event.y,
				downTimeMillis = event.downTime
			)
			MotionEvent.ACTION_MOVE -> ReaderPageHostPointerEvent.Move(
				x = event.x,
				y = event.y,
				touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
			)
			MotionEvent.ACTION_UP -> ReaderPageHostPointerEvent.PositionedUp(
				x = event.x,
				y = event.y,
				touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
			)
			MotionEvent.ACTION_CANCEL -> ReaderPageHostPointerEvent.Cancel
			MotionEvent.ACTION_POINTER_DOWN ->
				ReaderPageHostPointerEvent.SecondaryPointerDown
			MotionEvent.ACTION_POINTER_UP ->
				ReaderPageHostPointerEvent.SecondaryPointerUp
			else -> null
		}
		val pointerDispatch = pointerEvent?.let(
			pageInputSettlementHostController::dispatchPointer
		)
		return if (pointerDispatch != null) {
			applyPointerRoute(event, pointerDispatch)
		} else if (shouldDispatchToViewerContent) {
			viewerContentContainer.dispatchTouchEvent(event)
		} else {
			true
		}
	}

	private fun applyPointerRoute(
		event: MotionEvent,
		dispatch: ReaderPageHostPointerDispatchResult
	): Boolean {
		updateGestureDiagnostic(event, dispatch)
		return when (val route = dispatch.route) {
		ReaderPagePointerRoute.Content -> {
			if (event.actionMasked == MotionEvent.ACTION_DOWN) {
				retainedContentDown?.recycle()
				retainedContentDown = MotionEvent.obtain(event)
				shouldDispatchToViewerContent =
					!shouldSuppressViewerContentInput
			}
			revokeViewerContentPointerStreamIfSuppressed(event)
			if (shouldDispatchToViewerContent) {
				viewerContentContainer.dispatchTouchEvent(event)
			}
			playLikeCurlGestureDetector.onTouchEvent(event)
			if (
				event.actionMasked == MotionEvent.ACTION_UP ||
				event.actionMasked == MotionEvent.ACTION_CANCEL
			) {
				recycleRetainedContentDown()
				clearPlayLikeCurlPointerTapFlagsAfterUp()
			}
			true
		}
		is ReaderPagePointerRoute.ContentTerminal -> {
			revokeViewerContentPointerStreamIfSuppressed(event)
			val handled = if (shouldDispatchToViewerContent) {
				viewerContentContainer.dispatchTouchEvent(event)
			} else {
				true
			}
			playLikeCurlGestureDetector.onTouchEvent(event)
			completeHostGesture(
				route.gestureId,
				route.outcome
			)
			recycleRetainedContentDown()
			clearPlayLikeCurlPointerTapFlagsAfterUp()
			handled
		}
		is ReaderPagePointerRoute.ClaimCurl -> {
			whispersyncCueMapView.cancelForCurl()
			dispatchContentCancel(event)
			val originalDown = checkNotNull(retainedContentDown) {
				"Curl claim has no retained content DOWN"
			}
			val downResult = playLikeCurlController.onPageTouchEvent(
				originalDown,
				route.gestureId
			)
			recycleRetainedContentDown()
			when (downResult) {
				ReaderPageCurlDispatchResult.Accepted -> {
					val moveResult = dispatchClaimedReaderPageCurlEvent(event) {
						dispatchedEvent ->
						playLikeCurlController.onPageTouchEvent(
							dispatchedEvent,
							route.gestureId
						)
					}
					when (moveResult) {
						ReaderPageCurlDispatchResult.Accepted -> {
							if (
								event.actionMasked == MotionEvent.ACTION_UP ||
								event.actionMasked == MotionEvent.ACTION_CANCEL
							) {
								playLikeCurlGestureOwned = false
								clearPlayLikeCurlPointerTapFlagsAfterUp()
							} else {
								playLikeCurlGestureOwned = true
							}
						}
						ReaderPageCurlDispatchResult.TerminalPublished -> {
							playLikeCurlGestureOwned = false
							clearPlayLikeCurlPointerTapFlagsAfterUp()
						}
					}
				}
				ReaderPageCurlDispatchResult.TerminalPublished -> {
					playLikeCurlGestureOwned = false
					clearPlayLikeCurlPointerTapFlagsAfterUp()
				}
			}
			true
		}
		is ReaderPagePointerRoute.Curl -> {
			playLikeCurlController.onPageTouchEvent(event, route.gestureId)
			if (
				event.actionMasked == MotionEvent.ACTION_UP ||
				event.actionMasked == MotionEvent.ACTION_CANCEL
			) {
				playLikeCurlGestureOwned = false
				clearPlayLikeCurlPointerTapFlagsAfterUp()
			}
			true
		}
		is ReaderPagePointerRoute.Terminal -> {
			dispatchContentCancel(event)
			recycleRetainedContentDown()
			playLikeCurlGestureOwned = false
			layoutReviewMenuTapDown = if (
				event.actionMasked == MotionEvent.ACTION_DOWN &&
				menuTapsWhileTurnsRejected() &&
				route.outcome == ReaderPageGestureTerminalOutcome.RejectedPreparing
			) {
				event.x to event.y
			} else {
				null
			}
			true
		}
		ReaderPagePointerRoute.Consume,
		ReaderPagePointerRoute.Ignore -> {
			trackLayoutReviewMenuTap(event)
			true
		}
		}
	}

	// The layout review, and a jump whose pages prepare behind the page it landed on (#90), keep the
	// live page up while turns are rejected; a tap still toggles the menu, so the menu a jump was
	// made from can be closed (and reopened) without waiting for the chapter.
	private var layoutReviewMenuTapDown: Pair<Float, Float>? = null

	private fun menuTapsWhileTurnsRejected(): Boolean =
		layoutReviewHold || lastPublishedPagePreparationPresentation == ReaderPagePreparationPresentation.Hidden

	private fun trackLayoutReviewMenuTap(event: MotionEvent) {
		val (downX, downY) = layoutReviewMenuTapDown ?: return
		val slop = ViewConfiguration.get(context).scaledTouchSlop
		val withinSlop = abs(event.x - downX) <= slop && abs(event.y - downY) <= slop
		when (event.actionMasked) {
			MotionEvent.ACTION_MOVE -> if (!withinSlop) layoutReviewMenuTapDown = null
			MotionEvent.ACTION_UP -> {
				layoutReviewMenuTapDown = null
				if (!withinSlop || !menuTapsWhileTurnsRejected() || width <= 0 || height <= 0) return
				val action = navigator.getAction(
					KomikkuPoint(
						x = (event.x / width.toFloat()).coerceIn(0f, 1f),
						y = (event.y / height.toFloat()).coerceIn(0f, 1f)
					)
				)
				logReaderTapAction(action)
				if (action == KomikkuNavigationRegion.MENU) onAction(action)
			}
			MotionEvent.ACTION_CANCEL,
			MotionEvent.ACTION_POINTER_DOWN -> layoutReviewMenuTapDown = null
		}
	}

	private fun updateGestureDiagnostic(
		event: MotionEvent,
		dispatch: ReaderPageHostPointerDispatchResult
	) {
		val gestureId = dispatch.gestureId ?: return
		val context = gestureDiagnostics[gestureId] ?: return
		when (dispatch.route) {
			ReaderPagePointerRoute.Content,
			is ReaderPagePointerRoute.ContentTerminal ->
				context.owner = ReaderPagePointerOwnership.Content
			is ReaderPagePointerRoute.ClaimCurl,
			is ReaderPagePointerRoute.Curl -> {
				context.owner = ReaderPagePointerOwnership.Curl
				if (context.physicalDirection == null && event.x != context.downX) {
					val physical = if (event.x < context.downX) {
						ReaderPagePhysicalDirection.Left
					} else {
						ReaderPagePhysicalDirection.Right
					}
					context.physicalDirection = physical
					context.logicalDirection = when {
						pageTurnReadingDirection == "rtl" &&
							physical == ReaderPagePhysicalDirection.Left ->
							ReaderPageTurnDirection.Previous
						pageTurnReadingDirection == "rtl" ->
							ReaderPageTurnDirection.Next
						physical == ReaderPagePhysicalDirection.Left ->
							ReaderPageTurnDirection.Next
						else -> ReaderPageTurnDirection.Previous
					}
				}
			}
			else -> Unit
		}
	}

	private fun revokeViewerContentPointerStreamIfSuppressed(source: MotionEvent) {
		if (!shouldSuppressViewerContentInput) return
		suppressViewerContentPointerStream(source)
	}

	private fun suppressViewerContentPointerStream() {
		suppressViewerContentPointerStream(source = null)
	}

	private fun suppressViewerContentPointerStream(source: MotionEvent?) {
		if (!shouldDispatchToViewerContent) return
		val retainedDown = retainedContentDown
		if (retainedDown == null) {
			shouldDispatchToViewerContent = false
			return
		}
		shouldDispatchToViewerContent = false
		val cancel = MotionEvent.obtain(source ?: retainedDown).apply {
			action = MotionEvent.ACTION_CANCEL
		}
		try {
			viewerContentContainer.dispatchTouchEvent(cancel)
		} finally {
			cancel.recycle()
		}
	}

	private fun dispatchContentCancel(source: MotionEvent? = null) {
		val retainedDown = retainedContentDown ?: return
		suppressViewerContentPointerStream(source)
		val cancel = MotionEvent.obtain(source ?: retainedDown).apply {
			action = MotionEvent.ACTION_CANCEL
		}
		try {
			playLikeCurlGestureDetector.cancelForDrag(cancel)
		} finally {
			cancel.recycle()
		}
	}

	private fun recycleRetainedContentDown() {
		retainedContentDown?.recycle()
		retainedContentDown = null
		shouldDispatchToViewerContent = false
	}

	private fun clearPlayLikeCurlPointerTapFlagsAfterUp() {
		nativeTapCandidate = false
		nativeTapLongConfirmed = false
	}

	private fun handleSwipeTouchEvent(event: MotionEvent) {
		when (event.actionMasked) {
			MotionEvent.ACTION_DOWN -> {
				// A new touch while the cover is still shown means the earlier NEXT did not dismiss it.
				if (shellCoverSwipeExitPending) resetShellCoverSwipeOffset()
				swipeStartX = event.x
				swipeStartY = event.y
				horizontalSwipeDispatched = false
				nativeTapCancelledByDrag = false
				shellCoverDragDiagnosticLogged = false
				nativeDragPreviewDiagnosticLogged = false
			}
			MotionEvent.ACTION_MOVE -> {
				if (!horizontalSwipeDispatched) {
					val dx = event.x - swipeStartX
					val dy = event.y - swipeStartY
					cancelPendingLongTapForDrag(dx, dy, event)
					if (!readerLegacyHostHandlesReadableSwipe(shellCoverVisible, scrolledFlow)) return
					logReaderDragCandidate(dx, dy)
					if (nativeHorizontalSwipeMovedBeyondSlop(event.x, event.y)) {
						nativeTapCancelledByDrag = true
						if (canvasShellTransitionConsumesPageAction()) {
						} else if (shellCoverVisible) {
							updateShellCoverDragOffset(dx)
						} else {
							updateReadableViewerDragOffset(dx, dy, ReaderPageDragPreviewPhase.Update)
							logReaderReadableDragPreview(dx, dy)
						}
					}
				}
			}
			MotionEvent.ACTION_UP -> {
				if (!horizontalSwipeDispatched) {
					val dx = event.x - swipeStartX
					val dy = event.y - swipeStartY
					cancelPendingLongTapForDrag(dx, dy, event)
					if (readerLegacyHostHandlesReadableSwipe(shellCoverVisible, scrolledFlow)) {
						logReaderDragCandidate(dx, dy)
						if (nativeTapCancelledByDrag || nativeHorizontalSwipeMovedBeyondSlop(event.x, event.y)) {
							if (canvasShellTransitionConsumesPageAction()) {
								dispatchHorizontalSwipeViewerAction(
									deltaX = dx,
									deltaY = dy
								)
							} else if (shellCoverVisible) {
								updateShellCoverDragOffset(dx)
								dispatchHorizontalSwipeViewerAction(
									deltaX = dx,
									deltaY = dy
								)
							} else {
								logReaderReadableDragPreview(dx, dy)
								val readableSwipeAction = readableSwipeAction(
									deltaX = dx,
									deltaY = dy,
									thresholdPx = readableDragActivationSlopPx()
								)
								updateReadableViewerDragOffset(
									deltaX = dx,
									deltaY = dy,
									phase = if (readableSwipeAction != null) {
										ReaderPageDragPreviewPhase.Release
									} else {
										ReaderPageDragPreviewPhase.Cancel
									}
								)
								dispatchHorizontalSwipeViewerAction(
									deltaX = dx,
									deltaY = dy
								)
							}
						}
					}
				}
				clearSwipeTouchState()
			}
			MotionEvent.ACTION_CANCEL,
			MotionEvent.ACTION_POINTER_DOWN -> {
				if (!shellCoverVisible && !scrolledFlow) {
					cancelReadableViewerDragPreview()
				}
				clearSwipeTouchState()
			}
		}
	}

	private fun canvasShellTransitionConsumesPageAction(): Boolean =
		startupShellHandoff.consumesCanvasShellPageAction(
			shellVisible = shellCoverVisible,
			canvasEnabled = pageTurnCanvasEnabled
		)

	private fun dispatchHorizontalSwipeViewerAction(deltaX: Float, deltaY: Float): Boolean {
		val thresholdPx = readerSwipeThresholdPx(shellCoverVisible)
		val action = if (shellCoverVisible) {
			readerShellCoverSwipeAction(deltaX, deltaY, thresholdPx)
		} else {
			readableSwipeAction(deltaX, deltaY, thresholdPx)
		} ?: return false
		horizontalSwipeDispatched = true
		nativeTapCandidate = false
		nativeTapCancelledByDrag = true
		nativeSwipeIntercepted = true
		if (canvasShellTransitionConsumesPageAction()) return true
		if (shellCoverVisible) {
			Logger.i(
				KomikkuReaderNativeFrameHostTag,
				"Reader shell cover swipe action=$action dx=$deltaX dy=$deltaY threshold=$thresholdPx"
			)
			Logger.i(
				KomikkuReaderNativeFrameHostTag,
				"Reader shell cover command action=$action"
			)
		} else {
			Logger.i(
				KomikkuReaderNativeFrameHostTag,
				"Reader native readable swipe action=$action dx=$deltaX dy=$deltaY threshold=$thresholdPx"
			)
		}
		if (shellCoverVisible) {
			when (action) {
				ReaderTapZoneAction.Right -> {
					animateShellCoverSwipeExit(deltaX)
					onAction(KomikkuNavigationRegion.NEXT)
				}
				ReaderTapZoneAction.Left -> onAction(KomikkuNavigationRegion.PREV)
				else -> return false
			}
		} else {
			when (action) {
				ReaderTapZoneAction.Right -> onAction(KomikkuNavigationRegion.RIGHT)
				ReaderTapZoneAction.Left -> onAction(KomikkuNavigationRegion.LEFT)
				else -> return false
			}
		}
		return true
	}

	private fun updateShellCoverDragOffset(deltaX: Float) {
		shellCoverView?.translationX = deltaX
	}

	private fun animateShellCoverSwipeExit(deltaX: Float) {
		val cover = shellCoverView ?: return
		shellCoverSwipeExitPending = true
		val exitX = if (deltaX < 0f) -width.toFloat() else width.toFloat()
		cover.animate().translationX(exitX).setDuration(ShellCoverSwipeExitDurationMs).start()
	}

	private fun resetShellCoverSwipeOffset() {
		shellCoverSwipeExitPending = false
		shellCoverView?.animate()?.cancel()
		shellCoverView?.translationX = 0f
	}

	private fun updateReadableViewerDragOffset(
		deltaX: Float,
		deltaY: Float,
		phase: ReaderPageDragPreviewPhase
	) {
		onReadableDragPreview(deltaX, deltaY, width, height, phase)
	}

	private fun cancelReadableViewerDragPreview() {
		onReadableDragPreview(0f, 0f, width, height, ReaderPageDragPreviewPhase.Cancel)
	}

	private fun logReaderDragCandidate(deltaX: Float, deltaY: Float) {
		val thresholdPx = readerSwipeThresholdPx(shellCoverVisible = shellCoverVisible)
		val magnitude = if (shellCoverVisible || !verticalPageDragPreview) {
			abs(deltaX)
		} else {
			abs(deltaY)
		}
		if (shellCoverDragDiagnosticLogged || magnitude <= thresholdPx) return
		shellCoverDragDiagnosticLogged = true
		val label = if (shellCoverVisible) {
			"Reader shell cover drag candidate"
		} else {
			"Reader native drag candidate"
		}
		Logger.i(
			KomikkuReaderNativeFrameHostTag,
			"$label dx=$deltaX dy=$deltaY threshold=$touchSlopPx"
		)
	}

	private fun logReaderReadableDragPreview(deltaX: Float, deltaY: Float) {
		val magnitude = if (verticalPageDragPreview) abs(deltaY) else abs(deltaX)
		if (nativeDragPreviewDiagnosticLogged || magnitude <= touchSlopPx) return
		nativeDragPreviewDiagnosticLogged = true
		Logger.i(
			KomikkuReaderNativeFrameHostTag,
			"Reader native drag preview dx=$deltaX dy=$deltaY threshold=$touchSlopPx"
		)
	}

	private fun dispatchPageHostLifecycleEvent(
		event: ReaderPageHostLifecycleEvent
	): List<Long> {
		clearDestinationDeckPrewarm()
		return pageInputSettlementHostController.onLifecycleEvent(event)
	}

	private fun completeHostGesture(
		gestureId: Long,
		outcome: ReaderPageGestureTerminalOutcome
	): Boolean = pageInputSettlementHostController.complete(
		gestureId,
		outcome
	)

	private fun emitGestureDiagnostic(
		gestureId: Long,
		outcome: ReaderPageGestureTerminalOutcome
	) {
		val context = gestureDiagnostics.remove(gestureId)
		Logger.i(
			KomikkuReaderNativeFrameHostTag,
			ReaderPageDiagnostic.gesture(
				readerSession = readerDiagnosticSession,
				gestureId = gestureId,
				outcome = outcome,
				owner = context?.owner ?: ReaderPagePointerOwnership.Terminal,
				rasterGeneration = playLikeCurlController.diagnosticRasterGeneration(),
				textureGeneration = playLikeCurlController.diagnosticTextureGeneration(),
				physicalDirection = context?.physicalDirection,
				logicalDirection = context?.logicalDirection,
				durationMs = context?.let {
					(SystemClock.uptimeMillis() - it.startedAtMillis).coerceAtLeast(0L)
				} ?: 0L
			)
		)
		if (readerPageGestureShouldShowBusyFeedback(outcome)) {
			onRendererBusyGestureRejected()
		}
	}

	private fun completeHostDelayedTap(
		gestureId: Long,
		outcome: ReaderPageGestureTerminalOutcome
	): Boolean = pageInputSettlementHostController.completeDelayedTap(
		gestureId,
		outcome
	)

	private fun completePageGesture(
		gestureId: Long,
		outcome: ReaderPageGestureTerminalOutcome,
		detail: ReaderPageGestureTerminalDetail
	): Boolean {
		val won = completeHostGesture(
			gestureId,
			outcome
		)
		logGestureTerminal(
			gestureId = gestureId,
			outcome = outcome,
			detail = detail,
			won = won
		)
		return won
	}

	private fun logGestureTerminal(
		gestureId: Long,
		outcome: ReaderPageGestureTerminalOutcome,
		detail: ReaderPageGestureTerminalDetail,
		won: Boolean
	) {
		val message = "Reader gesture terminal gestureId=$gestureId " +
			"outcome=$outcome won=$won detail=$detail"
		if (won) {
			Logger.i(KomikkuReaderNativeFrameHostTag, message)
		} else {
			Logger.w(
				KomikkuReaderNativeFrameHostTag,
				"Reader gesture terminal replay $message"
			)
		}
	}

	private fun cancelPendingLongTapForDrag(deltaX: Float, deltaY: Float, event: MotionEvent) {
		if (abs(deltaX) <= touchSlopPx && abs(deltaY) <= touchSlopPx) return
		if (!nativeTapCancelledByDrag) legacyGestureDetector.cancelForDrag(event)
		nativeTapCandidate = false
		nativeTapCancelledByDrag = true
	}

	private fun nativeTapMovedBeyondSlop(x: Float, y: Float): Boolean =
		abs(x - swipeStartX) > touchSlopPx || abs(y - swipeStartY) > touchSlopPx

	private fun nativeHorizontalSwipeMovedBeyondSlop(x: Float, y: Float): Boolean =
		if (shellCoverVisible) {
			readerShellCoverSwipeAction(
				deltaX = x - swipeStartX,
				deltaY = y - swipeStartY,
				thresholdPx = touchSlopPx
			) != null
		} else {
			readableSwipeAction(
				deltaX = x - swipeStartX,
				deltaY = y - swipeStartY,
				thresholdPx = readableDragActivationSlopPx()
			) != null
		}

	private fun readableDragActivationSlopPx(): Float = when {
		pageTurnCanvasEnabled && !verticalPageDragPreview -> touchSlopPx
		else -> readablePageDragSlopPx
	}

	private fun readableSwipeAction(
		deltaX: Float,
		deltaY: Float,
		thresholdPx: Float
	): ReaderTapZoneAction? =
		readerNativeReaderSwipeAction(
			deltaX = deltaX,
			deltaY = deltaY,
			thresholdPx = thresholdPx,
			verticalPageDragPreview = verticalPageDragPreview
		)

	private fun readerSwipeThresholdPx(shellCoverVisible: Boolean): Float =
		if (shellCoverVisible) {
			touchSlopPx
		} else {
			readablePageDragSlopPx
		}

	private fun clearLegacyNativeTapState(
		reason: ReaderPageLifecycleCancellationReason? = null
	) {
		if (reason == null) {
			legacyGestureDetector.cancelPendingLongTap()
		} else {
			legacyGestureDetector.cancel()
		}
		nativeTapCandidate = false
		nativeTapCancelledByDrag = false
		nativeTapLongConfirmed = false
		nativeSwipeIntercepted = false
	}

	private fun clearPlayLikeCurlNativeTapState(
		reason: ReaderPageLifecycleCancellationReason
	) {
		dispatchContentCancel()
		playLikeCurlGestureDetector.cancel()
		recycleRetainedContentDown()
		clearPlayLikeCurlPointerTapFlagsAfterUp()
		nativeTapCancelledByDrag = false
		nativeSwipeIntercepted = false
	}

	private fun clearSwipeTouchState() {
		if (!shellCoverSwipeExitPending) shellCoverView?.translationX = 0f
		horizontalSwipeDispatched = false
		swipeStartX = 0f
		swipeStartY = 0f
		nativeDragPreviewDiagnosticLogged = false
	}

	override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
		super.onSizeChanged(w, h, oldw, oldh)
		if (oldw <= 0 || oldh <= 0 || (w == oldw && h == oldh)) return
		// At once, as the old copy no longer covers the bars, and again when the page has settled.
		post { ReaderPageBackdropSource.pageChanged() }
		refreshPageBackdropWhenSettled()
		beginReadableLayoutRegeneration()
		closePassiveRasterPreparationAdapter()
		dispatchPageHostLifecycleEvent(
			ReaderPageHostLifecycleEvent.ViewportChanged
		)
		playLikeCurlController.onHostSizeChanged()
		pageRasterPreparationController.invalidate(
			reason = "size-changed",
			layoutRegeneration = regeneratingReadableLayout
		)
		requestPageTurnPrewarmWhenReady()
	}

	override fun onWindowVisibilityChanged(visibility: Int) {
		super.onWindowVisibilityChanged(visibility)
		if (visibility == VISIBLE) scheduleLivingPlateProbe() else stopLivingPlates()
		if (!pageTurnCanvasEnabled) return
		if (visibility == VISIBLE) {
			val resumed =
				observedHostLifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true
			if (resumed) passiveRasterPreparationAdapter?.resume()
			pageRasterHostEventController.lifecycleResumedChanged(resumed)
			playLikeCurlController.onHostResumedChanged(resumed)
			pageRasterPreparationController.onHostWindowVisible()
			requestPageTurnPrewarmWhenReady()
			return
		}
		// Captured before hiding restores the cover. Returning to a readable page is a relayout,
		// not a chapter entry: it releases once the window around the page is durable instead
		// of re-preparing the whole chapter behind a blank screen (#63).
		val readableWhenHidden = !shellCoverVisible &&
			lastPublishedPagePreparationPresentation == ReaderPagePreparationPresentation.Hidden
		passiveRasterPreparationAdapter?.pause()
		alternateLayoutPreparation.cancel("window-hidden")
		pageRasterHostEventController.lifecycleResumedChanged(false)
		playLikeCurlController.onHostResumedChanged(false)
		dispatchPageHostLifecycleEvent(
			ReaderPageHostLifecycleEvent.WindowHidden
		)
		regeneratingReadableLayout = false
		removePageTurnPrewarmLayoutListener()
		playLikeCurlController.onHostWindowHidden()
		pageRasterPreparationController.invalidate(
			reason = "window-hidden",
			layoutRegeneration = readableWhenHidden
		)
	}

	override fun onDetachedFromWindow() {
		if (ReaderPageBackdropSource.capture === pageBackdropCapture) ReaderPageBackdropSource.capture = null
		removeCallbacks(pageBackdropRefresh)
		stopLivingPlates()
		closePassiveRasterPreparationAdapter()
		pageRasterHostEventController.webViewAttachmentChanged(false)
		pageRasterHostEventController.lifecycleResumedChanged(false)
		playLikeCurlController.onHostResumedChanged(false)
		beginFinalHostLifecycle(ReaderPageHostLifecycleEvent.Detached)
		closePhysicalPointerDelivery()
		teardownTask4Resources()
		observedHostLifecycle?.removeObserver(hostLifecycleObserver)
		observedHostLifecycle = null
		super.onDetachedFromWindow()
	}

	fun canAcceptNewPointer(): Boolean = playLikeCurlController.isAvailable

	fun closeReader() {
		beginFinalHostLifecycle(ReaderPageHostLifecycleEvent.ReaderClosed)
		closePhysicalPointerDelivery()
		teardownTask4Resources()
	}

	private fun beginFinalHostLifecycle(event: ReaderPageHostLifecycleEvent) {
		require(event in readerPageFinalHostLifecycleEvents) {
			"Non-final host event passed to final lifecycle gate: $event"
		}
		if (finalHostLifecycleEvent != null) return
		finalHostLifecycleEvent = event
		startupShellHandoff.close()
		val reason = event.cancellationReason()
		dispatchPageHostLifecycleEvent(event)
		clearLegacyNativeTapState(reason)
	}

	private fun closePhysicalPointerDelivery() {
		if (physicalPointerDeliveryClosed) return
		physicalPointerDeliveryClosed = true
		val event = checkNotNull(finalHostLifecycleEvent)
		val reason = event.cancellationReason()
		pageInputSettlementHostController.abandonPhysicalPointerStream(reason)
		physicalDispatchMode = null
	}

	private fun teardownTask4Resources() {
		if (task4ResourceTeardownStarted) return
		task4ResourceTeardownStarted = true
		coldOwnershipAdmission.close()
		removePageTurnPrewarmLayoutListener()
		pageRasterHostEventController.close()
		val teardown = pageRasterPreparationController.destroy()
		task4Teardown = teardown
		teardown.invokeOnCompletion { failure ->
			val ownershipCloseFailure =
				runCatching(foregroundWebViewOwnership::close).exceptionOrNull()
			ownershipMainHandler.post {
				if (failure == null && ownershipCloseFailure == null) {
					ownershipProbe.request { result ->
						result.fold(
							onSuccess = { snapshot ->
								emitOwnershipDiagnostic(
									ReaderPageOwnershipPhase.AfterClose,
									snapshot
								)
							},
							onFailure = { unavailable ->
								emitOwnershipUnavailable(
									ReaderPageOwnershipPhase.AfterClose,
									(unavailable as
										ReaderPageOwnershipUnavailableException).reason
								)
							}
						)
					}
					return@post
				}
				val terminalFailure = failure ?: checkNotNull(ownershipCloseFailure)
				val typedFailure = terminalFailure as? ReaderPageTeardownException
					?: ReaderPageTeardownException(
						ReaderPageTeardownStage.BundleOwners,
						cause = terminalFailure
					)
				if (failure != null && ownershipCloseFailure != null && ownershipCloseFailure !== failure) {
					typedFailure.addSuppressed(ownershipCloseFailure)
				}
				Logger.e(
					KomikkuReaderNativeFrameHostTag,
					ReaderPageDiagnostic.teardownFailure(
						readerDiagnosticSession,
						typedFailure
					)
				)
			}
		}
	}
}

private const val LivingPlateSettleDelayMillis = 600L

/** The living plates a probe found on screen, and those still decoding. */
internal data class ReaderLivingPlateProbeScenes(
	val plates: List<String> = emptyList(),
	val pending: List<String> = emptyList()
)

/** Plates on screen the overlay was given no target for: they cannot colour in, so they fail open. */
internal fun readerLivingPlatesWithoutReveal(probed: List<String>, targeted: List<String>): List<String> =
	probed.filter { it !in targeted }.distinct()
private const val LivingPlateProbeAttemptLimit = 8
private const val LivingPlatePageMemoryLimit = 8

private fun View.findDescendantWebView(): WebView? {
	if (this is WebView) return this
	if (this !is ViewGroup) return null
	for (index in 0 until childCount) {
		getChildAt(index).findDescendantWebView()?.let { return it }
	}
	return null
}

internal class KomikkuGestureDetectorWithLongTap(
	context: Context,
	private val listener: Listener
) : GestureDetector(context, listener) {
	private val handler = Handler(Looper.getMainLooper())
	private val slop = ViewConfiguration.get(context).scaledTouchSlop
	private val doubleTapSlop = ViewConfiguration.get(context).scaledDoubleTapSlop.toFloat()
	private val longTapTime = ViewConfiguration.getLongPressTimeout().toLong()
	private val doubleTapTime = ViewConfiguration.getDoubleTapTimeout().toLong()
	private val doubleTapMinTime = AndroidGestureDoubleTapMinTimeMillis
	private var downX = 0f
	private var downY = 0f
	private var lastUp = 0L
	private var currentTapEligible = false
	private var previousTapEligible = false
	private var lastDownEvent: MotionEvent? = null
	private val longTapFn = Runnable {
		currentTapEligible = false
		lastDownEvent?.let(listener::onLongTapConfirmed)
	}

	fun cancelPendingLongTap() {
		handler.removeCallbacks(longTapFn)
	}

	fun cancel() {
		val event = lastDownEvent
		if (event == null) {
			resetTracking()
			return
		}
		cancelForDrag(event)
	}

	fun cancelForDrag(event: MotionEvent) {
		val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
		resetTracking()
		try {
			super.onTouchEvent(cancel)
		} finally {
			cancel.recycle()
		}
	}

	private fun resetTracking() {
		handler.removeCallbacks(longTapFn)
		currentTapEligible = false
		previousTapEligible = false
		lastDownEvent?.recycle()
		lastDownEvent = null
	}

	override fun onTouchEvent(ev: MotionEvent): Boolean {
		when (ev.actionMasked) {
			MotionEvent.ACTION_DOWN -> {
				val previousDown = lastDownEvent
				val elapsedSinceUp = ev.eventTime - lastUp
				val distanceX = previousDown?.let { ev.x - it.x } ?: 0f
				val distanceY = previousDown?.let { ev.y - it.y } ?: 0f
				val withinDoubleTapDistance =
					distanceX * distanceX + distanceY * distanceY <= doubleTapSlop * doubleTapSlop
				val isDoubleTapCandidate =
					previousTapEligible &&
						previousDown != null &&
						elapsedSinceUp in doubleTapMinTime..doubleTapTime &&
						withinDoubleTapDistance
				if (
					previousTapEligible &&
					previousDown != null &&
					elapsedSinceUp in 0L..doubleTapTime &&
					!isDoubleTapCandidate
				) {
					listener.onSingleTapSuperseded(previousDown)
				}
				previousDown?.recycle()
				lastDownEvent = MotionEvent.obtain(ev)
				currentTapEligible = true
				previousTapEligible = false
				if (!isDoubleTapCandidate) {
					downX = ev.x
					downY = ev.y
					handler.postDelayed(longTapFn, longTapTime)
				}
			}
			MotionEvent.ACTION_MOVE -> {
				if (abs(ev.x - downX) > slop || abs(ev.y - downY) > slop) {
					currentTapEligible = false
					handler.removeCallbacks(longTapFn)
				}
			}
			MotionEvent.ACTION_UP -> {
				lastUp = ev.eventTime
				previousTapEligible = currentTapEligible
				currentTapEligible = false
				handler.removeCallbacks(longTapFn)
			}
			MotionEvent.ACTION_CANCEL,
			MotionEvent.ACTION_POINTER_DOWN -> {
				currentTapEligible = false
				previousTapEligible = false
				handler.removeCallbacks(longTapFn)
			}
		}
		return super.onTouchEvent(ev)
	}

	open class Listener : SimpleOnGestureListener() {
		open fun onSingleTapSuperseded(event: MotionEvent): Boolean = false

		open fun onLongTapConfirmed(event: MotionEvent) {
		}
	}
}

private class KomikkuReaderNativeNavigationOverlayView(context: Context) : View(context) {
	private var navigator: KomikkuReaderNavigator? = null
	private val regionPaint = Paint()
	private val textPaint = Paint().apply {
		textAlign = Paint.Align.CENTER
		color = Color.WHITE
		textSize = 48f
	}
	private val textBorderPaint = Paint().apply {
		textAlign = Paint.Align.CENTER
		color = Color.BLACK
		textSize = 48f
		style = Paint.Style.STROKE
		strokeWidth = 6f
	}

	fun setNavigation(navigator: KomikkuReaderNavigator) {
		this.navigator = navigator
		invalidate()
	}

	override fun onDraw(canvas: Canvas) {
		super.onDraw(canvas)
		navigator?.getRegions()?.forEach { region ->
			val rect = region.rectF
			val left = width * rect.left
			val top = height * rect.top
			val right = width * rect.right
			val bottom = height * rect.bottom
			regionPaint.color = region.type.colorArgb.toLong().toInt()
			canvas.drawRect(left, top, right, bottom, regionPaint)

			val centerX = left + (width * abs(rect.left - rect.right) / 2f)
			val centerY = top + (height * abs(rect.top - rect.bottom) / 2f)
			canvas.drawText(region.type.label, centerX, centerY, textBorderPaint)
			canvas.drawText(region.type.label, centerX, centerY, textPaint)
		}
	}
}
