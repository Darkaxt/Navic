package paige.navic.ui.screens.reader

import paige.navic.reader.ReaderBookPreparationPhase
import paige.navic.reader.ReaderBookPreparationProgress
import paige.navic.reader.ReaderPreparationOrientation
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import paige.navic.reader.ReaderChapterRasterGenerationState
import paige.navic.reader.ReaderPageCacheLayouts
import paige.navic.reader.ReaderPageCacheScope
import paige.navic.reader.ReaderDecodedWorkingSetState
import paige.navic.reader.ReaderPageInteractionState
import paige.navic.reader.ReaderPagePreparationPhase
import paige.navic.reader.ReaderPagePreparationState
import paige.navic.reader.ReaderPageRasterPriority
import paige.navic.reader.ReaderPageReadinessState
import paige.navic.reader.ReaderPageTurnCaptureGeometry
import paige.navic.reader.ReaderTextureDeckState
import paige.navic.reader.normalizeReaderPageBitmapQuality
import paige.navic.reader.normalizeReaderPageCacheLayouts
import paige.navic.reader.normalizeReaderPageCacheScope
import paige.navic.reader.readerPagePreparationState
import paige.navic.util.core.Logger

private const val ReaderPageRasterPreparationControllerTag = "ReaderPageRasterPreparation"
private const val ReaderPageRasterMaxAutomaticRetries = 1
// A repair whose page keeps deferring hands the page back to its caller (one more repair, then
// the bounded prewarm) instead of re-arming forever behind the preparation screen (#86).
internal const val ReaderPageRasterMaxRepairDeferrals = 8

private data class ReaderPageRasterBackgroundPrefetch(
	val webView: WebView,
	val centerPageIndex: Int,
	val kind: ReaderPageTurnTransitionKind,
	val currentChapterIndex: Int,
	val currentChapterPageStartIndex: Int,
	val currentChapterPageCount: Int,
	val bookPageCount: Int,
	val bookChapterRanges: List<ReaderPageRasterPreparedChapterRange>,
	val chapters: List<ReaderPageAdjacentChapterPrefetchChapter>,
	val generation: Long,
	val preparationGeneration: Long,
	/** The plan's chapters for each page cache scope, so a scope change re-plans without a rebuild. */
	val scopedChapters: List<ReaderPageAdjacentChapterPrefetchChapter> = chapters,
	val wholeBookChapters: List<ReaderPageAdjacentChapterPrefetchChapter> = chapters
) {
	fun withWholeBook(wholeBook: Boolean): ReaderPageRasterBackgroundPrefetch =
		copy(chapters = if (wholeBook) wholeBookChapters else scopedChapters)

	fun qualifiedPlan(rasterProfileEpoch: Long): ReaderPageAdjacentChapterPrefetchPlan =
		ReaderPageAdjacentChapterPrefetchPlan(
			key = ReaderPageAdjacentChapterPrefetchKey(
				currentChapterIndex = currentChapterIndex,
				currentChapterPageStartIndex = currentChapterPageStartIndex,
				currentChapterPageCount = currentChapterPageCount,
				rasterProfileEpoch = rasterProfileEpoch,
				rasterEpoch = generation
			),
			chapters = chapters
		)
}

private data class ReaderPageRasterDeferredBackgroundPrefetchStart(
	val submission: ReaderPageAdjacentChapterPrefetchSubmission,
	val prefetch: ReaderPageRasterBackgroundPrefetch
)

private data class ReaderPageRasterRetryAttempt(
	val sessionId: Long,
	val retryCount: Int,
	val observedVersions: Map<ReaderPageRasterDeferralReason, Long>
) {
	fun observedVersion(reason: ReaderPageRasterDeferralReason): Long =
		checkNotNull(observedVersions[reason])
}

internal fun interface ReaderPageRasterPreparationPlanPort {
	fun query(
		webView: WebView,
		centerPageIndex: Int?,
		onPlan: (ReaderPageRasterPreparationPlan?) -> Unit
	)
}

private class ReaderPageWebViewRasterPreparationPlanPort :
	ReaderPageRasterPreparationPlanPort {
	override fun query(
		webView: WebView,
		centerPageIndex: Int?,
		onPlan: (ReaderPageRasterPreparationPlan?) -> Unit
	) {
		val centerExpression = centerPageIndex?.toString() ?: "null"
		webView.evaluateJavascript(
			"JSON.stringify(window.NavicReaderBridge?.pageTurnRasterPreparationPlan?.(" +
				"$centerExpression) ?? null)"
		) { encoded -> onPlan(readerPageRasterPreparationPlan(encoded)) }
	}
}

internal fun interface ReaderPageRasterCurrentReferencePort {
	fun captureFresh(
		webView: WebView,
		pageIndex: Int,
		kind: ReaderPageTurnTransitionKind,
		captureGeometry: ReaderPageTurnCaptureGeometry?,
		generation: Long,
		isCurrent: () -> Boolean,
		onResolved: (ReaderPageSlideSnapshot?) -> Unit
	)
}

private class ReaderPageBundleRasterCurrentReferencePort(
	private val bundleSource: ReaderPageTurnBundleSource
) : ReaderPageRasterCurrentReferencePort {
	override fun captureFresh(
		webView: WebView,
		pageIndex: Int,
		kind: ReaderPageTurnTransitionKind,
		captureGeometry: ReaderPageTurnCaptureGeometry?,
		generation: Long,
		isCurrent: () -> Boolean,
		onResolved: (ReaderPageSlideSnapshot?) -> Unit
	) {
		// #75: a page stored on disk is hydrated rather than drawn from the WebView, which blocks
		// the main thread for seconds after a jump away from the decoded pages.
		val geometryReference = bundleSource.retainedReferenceSnapshot(pageIndex, kind)
		if (geometryReference == null) {
			capture(webView, pageIndex, kind, captureGeometry, generation, isCurrent, onResolved)
			return
		}
		bundleSource.hydrateSnapshot(
			webView = webView,
			pageIndex = pageIndex,
			kind = kind,
			reference = geometryReference,
			publicationFence = isCurrent
		) { hydrated ->
			// The hydrated page counts only when it matches the WebView's current layout.
			val stored = if (
				hydrated != null &&
				generation == bundleSource.currentGeneration() &&
				isCurrent()
			) {
				bundleSource.retainedCurrentLayoutSnapshot(pageIndex, kind)
			} else {
				null
			}
			hydrated?.release()
			geometryReference.release()
			if (stored != null) {
				onResolved(stored)
			} else {
				capture(webView, pageIndex, kind, captureGeometry, generation, isCurrent, onResolved)
			}
		}
	}

	private fun capture(
		webView: WebView,
		pageIndex: Int,
		kind: ReaderPageTurnTransitionKind,
		captureGeometry: ReaderPageTurnCaptureGeometry?,
		generation: Long,
		isCurrent: () -> Boolean,
		onResolved: (ReaderPageSlideSnapshot?) -> Unit
	) {
		bundleSource.captureCurrentSurface(webView, generation, captureGeometry) { current ->
			if (
				current == null ||
				generation != bundleSource.currentGeneration() ||
				!isCurrent()
			) {
				current?.bitmap?.takeUnless { it.isRecycled }?.recycle()
				onResolved(null)
				return@captureCurrentSurface
			}
			val snapshot = bundleSource.cacheCurrentSnapshot(pageIndex, kind, current, generation)
			if (
				snapshot == null ||
				generation != bundleSource.currentGeneration() ||
				!isCurrent()
			) {
				onResolved(null)
				return@captureCurrentSurface
			}
			snapshot.retain()
			onResolved(snapshot)
		}
	}
}

internal fun readerPageTurnCanStartPassivePrewarm(
	destroyed: Boolean,
	sessionEnabled: Boolean,
	visualCommitPending: Boolean,
	idle: Boolean
): Boolean = !destroyed && sessionEnabled && !visualCommitPending && idle

internal fun readerPageCanReusePreparedWindow(
	reason: String?,
	requiredWindowDurable: Boolean,
	visualCenterChanging: Boolean,
	rasterRepairPending: Boolean,
	prewarmPending: Boolean
): Boolean = requiredWindowDurable && when (reason) {
	"page-turn:exact" -> !visualCenterChanging || (!rasterRepairPending && !prewarmPending)
	// #75: a jump (search, TOC, link) onto stored pages is presented by the curl deck like a
	// turn: no cover and no blocking session; the rest prepares in the background.
	"go-to" -> !rasterRepairPending && !prewarmPending
	else -> false
}

/**
 * Pages are prepared when a chapter is entered. Once a chapter is prepared, any visual
 * change inside it prepares in the background. The cover is only restored by a jump
 * (TOC, link, search) into another chapter; an exact turn is already presented by the
 * curl deck and missing pages are repaired behind it.
 */
/** Pages each side of the current one that the curl deck needs (readerPlayLikeCurlPreparedPageIndices). */
internal const val ReaderPageRasterRelayoutReleaseRadius = 2

internal fun readerPageVisualChangeRestoresCover(
	hasPreparedBefore: Boolean,
	insidePreparedChapter: Boolean,
	exactTurn: Boolean
): Boolean = hasPreparedBefore && !insidePreparedChapter && !exactTurn

internal fun readerPageRasterAcquisitionTrigger(
	hasPreparedBefore: Boolean,
	persistentRasterEntries: Int
): ReaderPageRasterAcquisitionTrigger {
	require(persistentRasterEntries >= 0)
	return when {
		hasPreparedBefore -> ReaderPageRasterAcquisitionTrigger.WorkingSetRefill
		persistentRasterEntries > 0 -> ReaderPageRasterAcquisitionTrigger.WarmReopen
		else -> ReaderPageRasterAcquisitionTrigger.InitialPreparation
	}
}

/**
 * Prepares immutable Foliate page rasters for PlayLikeCurl.
 *
 * This class intentionally has no gesture, deformation, shader, or settlement behavior. Those
 * responsibilities belong exclusively to the imported PlayLikeCurl library and its Foliate bridge.
 */
internal class ReaderPageRasterPreparationController(
	private val host: ViewGroup,
	private val webViewProvider: () -> WebView?,
	private val bundleSource: ReaderPageTurnBundleSource = ReaderPageTurnBundleSource(),
	private val diagnostics: ReaderPageRuntimeDiagnostics? = null,
	private val qaFaultRegistry: ReaderPageQaFaultRegistry? = null,
	private val fenceCallbacks: () -> Unit = {},
	private val fenceBundleOwners: () -> Unit = bundleSource::fenceForClose,
	private val closeRendererAndAdapter: suspend () -> Unit = {},
	private val closeBundleOwners: suspend () -> Unit = bundleSource::closeAndJoin,
	private val onRequestPrewarm: () -> Unit = {},
	private val onPreparedWindowCurrent: () -> Unit = {},
	private val canStartPreparation: () -> Boolean = { true },
	private val shouldPreserveCurrentPresentation: () -> Boolean = { false },
	/** Printed page number of a visual page index (a landscape spread holds two pages). */
	private val pageNumberOfVisualIndex: (Int) -> Int = { it + 1 },
	private val onAwaitHostEvent: (
		reason: ReaderPageRasterDeferralReason,
		deferredSessionId: Long
	) -> Unit = { _, _ -> },
	private val onPreparationStateChange: (ReaderPagePreparationState) -> Unit = {},
	private val onRasterProofReady: (Long) -> Unit = {},
	private val onPassiveRasterMemoryPressure: (String) -> Unit = {},
	/** #57 "Both layouts": true once the current layout's work drains, false when disturbed. */
	private val onCurrentLayoutSettledChanged: (Boolean) -> Unit = {},
	private val rasterBackgroundBatchController: ReaderPageRasterBatchPort =
		ReaderPageRasterBatchController(bundleSource, diagnostics),
	private val passiveRasterPreparationPortProvider: () -> ReaderPassiveRasterPreparationPort? =
		{ null },
	private val rasterPlanPort: ReaderPageRasterPreparationPlanPort =
		ReaderPageWebViewRasterPreparationPlanPort(),
	private val currentReferencePort: ReaderPageRasterCurrentReferencePort =
		ReaderPageBundleRasterCurrentReferencePort(bundleSource),
	private val currentLayoutSnapshot: (
		pageIndex: Int,
		kind: ReaderPageTurnTransitionKind
	) -> ReaderPageSlideSnapshot? = bundleSource::retainedCurrentLayoutSnapshot,
	private val initializeRasterCache: suspend (WebView) -> Unit =
		bundleSource::initializeRasterCache,
	private val retainedSnapshot: (
		pageIndex: Int,
		kind: ReaderPageTurnTransitionKind
	) -> ReaderPageSlideSnapshot? = bundleSource::retainedSnapshot
) {
	private val deferredRetryCoordinator = ReaderPageRasterDeferredRetryCoordinator()
	private val adjacentChapterPrefetchCoordinator =
		ReaderPageAdjacentChapterPrefetchCoordinator(
			onSubmit = ::scheduleBackgroundPrefetch,
			onCancel = ::cancelBackgroundPrefetchSubmission,
			onDrained = {
				if (
					pageCacheLayouts == ReaderPageCacheLayouts.Both &&
					!destroyed &&
					!prewarmInProgress
				) onCurrentLayoutSettledChanged(true)
				onBookPreparationDrained()
			},
			onDisturbed = {
				bookPreparationDrained = false
				bookPreparationCoverage = null
				onCurrentLayoutSettledChanged(false)
			}
		)
	private var backgroundPrefetchWebView: WebView? = null
	private val backgroundPrefetchAttachmentListener =
		object : View.OnAttachStateChangeListener {
			override fun onViewAttachedToWindow(view: View) {
				if (view === backgroundPrefetchWebView) {
					adjacentChapterPrefetchCoordinator.onHostAvailabilityChanged(true)
				}
			}

			override fun onViewDetachedFromWindow(view: View) {
				if (view === backgroundPrefetchWebView) {
					adjacentChapterPrefetchCoordinator.onHostAvailabilityChanged(false)
					removeBackgroundPrefetchShield()
				}
			}
		}
	private val rasterRepairCallbacks = linkedMapOf<
		Int,
		MutableList<(ReaderPageRasterRepairResult) -> Unit>
	>()
	private val rasterRepairDiagnostics =
		mutableMapOf<Int, ReaderPageDiagnosticOperation>()
	private val rasterRepairQaFaultCorrelations =
		mutableMapOf<Int, ReaderPageQaFaultCorrelation>()
	private val rasterRepairDeferrals = mutableMapOf<Int, Int>()
	private var activeRasterRepairPageIndex: Int? = null
	private var activeRasterRepairSessionId: Long? = null
	private var deferredRasterRepairPageIndex: Int? = null
	private var deferredRasterRepairSessionId: Long? = null
	private var resumePrewarmAfterRasterRepairs = false
	private var currentVisualPageIndex: Int? = null
	private var preparedChapterRange: ReaderPageRasterPreparedChapterRange? = null
	private var candidateChapterRange: ReaderPageRasterPreparedChapterRange? = null
	private var candidateBlockingPageIndices: Set<Int> = emptySet()
	private var preparedPageCount = 0
	private var candidatePageCount = 0
	private var preparedStep = 1
	private var candidateStep = 1
	private val durableRasterPageIndices = linkedSetOf<Int>()
	private var preparedRepairPageIndices: Set<Int> = emptySet()
	private var candidateRepairPageIndices: Set<Int> = emptySet()
	private var protectedRasterSourcePageIndices: Set<Int> = emptySet()
	private var candidateBackgroundPrefetch: ReaderPageRasterBackgroundPrefetch? = null
	private var durableBackgroundPrefetch: ReaderPageRasterBackgroundPrefetch? = null
	private var currentRasterProfileEpoch: Long? = null
	private var backgroundBatchSubmission: ReaderPageAdjacentChapterPrefetchSubmission? = null
	private val backgroundPrefetchDiagnosticStarts = mutableMapOf<Long, Long>()
	private var backgroundPrefetchShield: ReaderPageStaticWindowShield? = null
	private var backgroundPrefetchShieldSnapshot: ReaderPageSlideSnapshot? = null
	private var backgroundPrefetchShieldSessionId: Long? = null
	private var prewarmSession = 0L
	private var prewarmRetryAttempt: ReaderPageRasterRetryAttempt? = null
	private var activePrewarmDiagnostic: ReaderPageDiagnosticOperation? = null
	private var deferredPrewarmDiagnostic: ReaderPageDiagnosticOperation? = null
	private var pendingPrewarmRetryCount = 0
	private var deferredPrewarmSessionId: Long? = null
	private var nextDeferredRetrySessionId = 0L
	private var nextQaPreparationAttemptId = 0L
	private var prewarmInProgress = false
	private var rasterPreparationCompleted = 0
	private var rasterPreparationRequired = 0
	private var rasterInteractiveCompleted = 0
	private var rasterInteractiveRequired = 0
	private var activePreparationPageNumber: Int? = null
	private var lastPrewarmBoundary: String? = null
	private var lastPreparationStateTrace: String? = null
	private var hasPreparedBefore = false
	// #90: a jump left a readable page on screen; its preparation runs without the preparation screen.
	private var readableJumpPreparation = false
	// A layout-only change of a readable chapter, or a jump into another chapter (#63): turns
	// resume once the deck window is stored.
	private var relayoutEarlyRelease = false
	// Reopening a chapter whose pages are all stored: the cover lifts once the deck window is
	// hydrated from disk. The first page that must be captured restores the whole-chapter wait.
	private var storedPagesEarlyRelease = false
	private var prewarmAcquisitionTriggerClassified = false
	private var activeAcquisitionTrigger =
		ReaderPageRasterAcquisitionTrigger.InitialPreparation
	private var preparationShield: ReaderPageStaticWindowShield? = null
	private var preparationShieldSnapshot: ReaderPageSlideSnapshot? = null
	private var preparationShieldSession: Long? = null
	private var preparationShieldBatchLabel: String? = null
	private var timedOutPreparationShieldSession: Long? = null
	private var timedOutBackgroundPrefetchShieldSessionId: Long? = null
	private var passivePrewarmDeferral: ReaderPageRasterBatchOutcome.Deferred? = null
	private var preparationGeneration = 0L
	private var failedPreparationGeneration: Long? = null
	/** #85: a relocation already restarted a failed generation since the last Ready. */
	private var relocationRetryUsed = false
	private var rasterProofPreparationGeneration: Long? = null
	private var activeDeckPreparationGeneration: Long? = null
	private var readyPreparationGeneration: Long? = null
	private var retryPreparationInProgress = false
	private var passiveSessionRetiredForMemory = false
	private var memoryFailedPreparationGeneration: Long? = null
	private var pendingReadyBackgroundPrefetch: ReaderPageRasterBackgroundPrefetch? = null
	private val pendingVisualRestorations = linkedSetOf<CompletableDeferred<Unit>>()
	private var resumePreparationAfterVisualRestoration = false
	private var pointerInteractionActive = false
	private var deferredBackgroundPrefetchStart:
		ReaderPageRasterDeferredBackgroundPrefetchStart? = null
	private var destroyed = false
	private val applicationContext = host.context.applicationContext
	private val teardownJob = SupervisorJob()
	private val teardownScope = CoroutineScope(
		teardownJob + Dispatchers.Main.immediate
	)
	private val rasterCacheInitializationJobs = linkedSetOf<Job>()

	internal val shouldSuppressViewerContentInput: Boolean
		get() = pendingVisualRestorations.isNotEmpty()

	internal fun hasStaticRasterShieldOwnership(): Boolean =
		preparationShield != null ||
			preparationShieldSnapshot != null ||
			preparationShieldSession != null ||
			preparationShieldBatchLabel != null ||
			backgroundPrefetchShield != null ||
			backgroundPrefetchShieldSnapshot != null ||
			backgroundPrefetchShieldSessionId != null

	private fun deferPreparationForVisualRestoration(): Boolean {
		if (pendingVisualRestorations.isEmpty()) return false
		resumePreparationAfterVisualRestoration = true
		return true
	}

	private suspend fun awaitVisualRestorations() {
		while (pendingVisualRestorations.isNotEmpty()) {
			pendingVisualRestorations.toList().awaitAll()
		}
	}

	private val teardown = ReaderPageReaderTeardown(
		scope = teardownScope,
		fenceCallbacks = ::fenceForDestroy,
		fenceBundleOwners = fenceBundleOwners,
		closeRendererAndAdapter = {
			val initializationJobs = rasterCacheInitializationJobs.toList()
			rasterCacheInitializationJobs.clear()
			initializationJobs.forEach { job -> job.cancelAndJoin() }
			awaitVisualRestorations()
			removePreparationShield(reason = "destroy-restoration-drained")
			removeBackgroundPrefetchShield()
			closeRendererAndAdapter()
		},
		closeBundleOwners = closeBundleOwners,
		onFinished = { teardownJob.complete() }
	)
	private val memoryCallbacks = object : ComponentCallbacks2 {
		override fun onConfigurationChanged(newConfig: Configuration) = Unit

		/**
		 * [backgrounded] trims arrive while the window is hidden (plain HOME on API 34+
		 * delivers TRIM_MEMORY_BACKGROUND). They release work without failing the
		 * generation: the visible-window resume rebuilds the deck normally (#23).
		 */
		private fun retirePassiveRasterWork(reason: String, backgrounded: Boolean = false) {
			if (destroyed) return
			// A per-turn session clears readyPreparationGeneration while it runs; the
			// prepared chapter is still presented, so a trim must not fail it. A fresh
			// retry has not presented anything yet and still fails.
			val retainsPreparedPresentation = hasPreparedBefore && (
				readyPreparationGeneration == preparationGeneration || !retryPreparationInProgress
			)
			val failsGeneration = !retainsPreparedPresentation && !backgrounded
			if (failsGeneration) {
				failedPreparationGeneration = preparationGeneration
				memoryFailedPreparationGeneration = preparationGeneration
			}
			retryPreparationInProgress = false
			passiveSessionRetiredForMemory = true
			cancelPrewarm(reason = reason)
			cancelRasterRepairs(reason)
			cancelBackgroundPrefetch(reason)
			onPassiveRasterMemoryPressure(reason)
			bundleSource.trimMemory(reason)
			if (retainsPreparedPresentation) {
				publishPreparationState(phase = ReaderPagePreparationPhase.Ready)
			} else if (!failsGeneration) {
				hasPreparedBefore = false
				readableJumpPreparation = false
				publishPreparationState(phase = ReaderPagePreparationPhase.Idle)
			} else {
				publishPreparationState(
					phase = ReaderPagePreparationPhase.Failed,
					error = "Page preparation was released under memory pressure.",
					retryable = true
				)
			}
		}

		override fun onLowMemory() {
			retirePassiveRasterWork("on-low-memory")
		}

		override fun onTrimMemory(level: Int) {
			if (
				level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN &&
				level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
			) {
				retirePassiveRasterWork(
					reason = "on-trim-memory:$level",
					backgrounded = level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
				)
			}
		}
	}

	init {
		bundleSource.setPublicationCapacityAvailableListener(onRequestPrewarm)
		applicationContext.registerComponentCallbacks(memoryCallbacks)
	}

	private fun publishPreparationState(
		phase: ReaderPagePreparationPhase,
		error: String? = null,
		retryable: Boolean = false
	) {
		if (
			phase != ReaderPagePreparationPhase.Failed &&
			failedPreparationGeneration == preparationGeneration
		) return
		val interactiveRastersReady = rasterInteractiveRequired > 0 &&
			rasterInteractiveCompleted >= rasterInteractiveRequired
		val readiness = ReaderPageReadinessState(
			rasterGeneration = when (phase) {
				ReaderPagePreparationPhase.Idle -> if (hasPreparedBefore) {
					ReaderChapterRasterGenerationState.Ready
				} else {
					ReaderChapterRasterGenerationState.NotScheduled
				}
				ReaderPagePreparationPhase.Preparing ->
					ReaderChapterRasterGenerationState.Generating
				ReaderPagePreparationPhase.Ready -> ReaderChapterRasterGenerationState.Ready
				ReaderPagePreparationPhase.Failed -> ReaderChapterRasterGenerationState.Failed
			},
			decodedWorkingSet = when {
				phase == ReaderPagePreparationPhase.Failed && !hasPreparedBefore ->
					ReaderDecodedWorkingSetState.Failed
				phase == ReaderPagePreparationPhase.Preparing && !interactiveRastersReady ->
					ReaderDecodedWorkingSetState.Hydrating
				hasPreparedBefore || interactiveRastersReady -> ReaderDecodedWorkingSetState.Ready
				else -> ReaderDecodedWorkingSetState.Empty
			},
			textureDeck = if (hasPreparedBefore) {
				ReaderTextureDeckState.Ready
			} else {
				ReaderTextureDeckState.Empty
			},
			interaction = when {
				phase == ReaderPagePreparationPhase.Failed -> ReaderPageInteractionState.Failed
				phase == ReaderPagePreparationPhase.Preparing && !hasPreparedBefore ->
					ReaderPageInteractionState.BlockingInitialPreparation
				phase == ReaderPagePreparationPhase.Preparing -> ReaderPageInteractionState.BackgroundPrefetch
				phase == ReaderPagePreparationPhase.Ready -> ReaderPageInteractionState.Ready
				else -> ReaderPageInteractionState.BlockingInitialPreparation
			}
		)
		val state = readerPagePreparationState(
			phase = phase,
			preparationGeneration = preparationGeneration,
			requiredCount = rasterPreparationRequired,
			completedCount = rasterPreparationCompleted,
			interactiveRequiredCount = rasterInteractiveRequired,
			interactiveCompletedCount = rasterInteractiveCompleted,
			readiness = readiness,
			activePageNumber = activePreparationPageNumber,
			error = error,
			retryable = retryable,
			keepsPagePresented = readableJumpPreparation
		)
		val trace = buildString {
			append("generation=${state.preparationGeneration}")
			append(" phase=${state.phase}")
			append(" completed=${state.completedCount}/${state.requiredCount}")
			append(" interactive=${state.interactiveCompletedCount}/${state.interactiveRequiredCount}")
			append(" interactiveReady=${state.interactiveReady}")
			append(" raster=${state.readiness.rasterGeneration}")
			append(" decoded=${state.readiness.decodedWorkingSet}")
			append(" presentation=${state.presentation}")
			if (state.keepsPagePresented) append(" keepsPage=true")
			append(" gestures=${state.gestureDisposition}")
			state.activePageLabel?.let { append(" active=$it") }
			state.error?.takeIf { it.isNotBlank() }?.let { append(" error=$it") }
		}
		if (lastPreparationStateTrace != trace) {
			lastPreparationStateTrace = trace
			Logger.i(
				ReaderPageRasterPreparationControllerTag,
				"Page preparation state $trace"
			)
		}
		onPreparationStateChange(state)
	}

	private fun enterBlockingPreparation(reason: String, keepsPagePresented: Boolean = false) {
		// Already under the cover: keep an armed early release. A slow relayout loses pagination
		// readiness again when its profile lands, which must not cost the release (#63).
		if (!hasPreparedBefore) return
		relayoutEarlyRelease = false
		storedPagesEarlyRelease = false
		hasPreparedBefore = false
		readableJumpPreparation = keepsPagePresented
		logLoadingEvent(
			event = "cover-restored",
			detail = "reason=$reason visual=$currentVisualPageIndex " +
				"generation=${bundleSource.currentGeneration()}"
		)
		publishPreparationState(
			if (prewarmInProgress) {
				ReaderPagePreparationPhase.Preparing
			} else {
				ReaderPagePreparationPhase.Idle
			}
		)
	}

	fun updateBitmapQuality(value: String?, layoutRegeneration: Boolean = false) {
		if (!bundleSource.updateBitmapQuality(normalizeReaderPageBitmapQuality(value))) return
		cancelBackgroundPrefetch("bitmap-quality-changed")
		cancelRasterRepairs("bitmap-quality-changed")
		cancelPrewarm(reason = "bitmap-quality-changed")
		hasPreparedBefore = false
		readableJumpPreparation = false
		relayoutEarlyRelease = layoutRegeneration
		durableRasterPageIndices.clear()
		publishPreparationState(ReaderPagePreparationPhase.Idle)
		onRequestPrewarm()
	}

	/**
	 * Reader "page cache scope" setting (#57). "Whole book" adds every later chapter to the
	 * background batches of the next preparation; battery saver keeps it to the next chapter.
	 */
	var pageCacheScope: ReaderPageCacheScope = ReaderPageCacheScope.PerChapter
		private set

	private fun wholeBookPreparationAllowed(): Boolean =
		bookPreparationListener != null ||
		pageCacheScope == ReaderPageCacheScope.FullBook &&
			runCatching {
				host.context.getSystemService(android.os.PowerManager::class.java)?.isPowerSaveMode != true
			}.getOrDefault(false)

	/** Reader "layouts" setting (#57); "Both" also prefetches the other orientation when idle. */
	var pageCacheLayouts: ReaderPageCacheLayouts = ReaderPageCacheLayouts.Current
		private set

	/**
	 * "Prepare pages" (#66): while a listener is set, the background plan covers every chapter of
	 * the book (earlier ones too, even in battery saver) and its progress is reported. When the
	 * plan drains with every chapter durable, the pagination is recorded as prepared.
	 */
	private var bookPreparationListener: ((ReaderBookPreparationProgress) -> Unit)? = null
	private var bookPreparationDrained = false
	private var bookPreparationCoverage: ReaderBookRasterCoverage? = null
	private var bookPreparationRecording = false

	/**
	 * The layout (raster profile epoch and viewport orientation) the record above belongs to. A
	 * rotation or relayout plans a new layout, which is prepared and recorded on its own (#68).
	 */
	private var bookPreparationLayout: Pair<Long, ReaderPreparationOrientation>? = null

	fun setBookPreparationListener(listener: ((ReaderBookPreparationProgress) -> Unit)?) {
		bookPreparationListener = listener
		adjacentChapterPrefetchCoordinator.retainDurablePagesAcrossPlans = listener != null
		if (listener == null) lastBookPreparationProgress = null
	}

	/** Shown while a page turn re-plans (#71), so the progress never blanks or goes back to 0. */
	private var lastBookPreparationProgress: ReaderBookPreparationProgress? = null

	/** Lets an incomplete whole-book run try its missing chapters again. */
	fun retryBookPreparation() {
		if (bookPreparationListener == null) return
		val retained = bookPreparationCoverage?.durableOrdinals
		bookPreparationCoverage = null
		bookPreparationDrained = false
		adjacentChapterPrefetchCoordinator.retryBookPreparation(retained)
		reportBookPreparation()
	}

	private fun onBookPreparationDrained() {
		if (bookPreparationListener == null || destroyed) return
		bookPreparationDrained = true
		val layout = bookPreparationLayout
		val plan = durableBackgroundPrefetch
		if (layout != null && plan != null && bookPreparationCoverage == null && !bookPreparationRecording) {
			bookPreparationRecording = true
			val halted = adjacentChapterPrefetchCoordinator.haltedPageIndices()
			bundleSource.markBookPrepared(layout.second, plan.bookPageCount, halted) { coverage ->
				bookPreparationRecording = false
				if (bookPreparationLayout == layout && durableBackgroundPrefetch === plan && bookPreparationDrained) {
					bookPreparationCoverage = coverage
				} else if (bookPreparationDrained) {
					onBookPreparationDrained()
				}
				reportBookPreparation()
			}
		}
		reportBookPreparation()
	}

	private fun reportBookPreparation() {
		val listener = bookPreparationListener ?: return
		val progress = adjacentChapterPrefetchCoordinator.planProgress()
			?: return listener(lastBookPreparationProgress ?: ReaderBookPreparationProgress())
		val plan = durableBackgroundPrefetch
		val orientation = bookPreparationLayout?.second
		val reported = bookPreparationCoverage?.let { proof ->
			plan?.let { proof.toProgress(it.bookPageCount, it.bookChapterRanges, orientation) }
		} ?: ReaderBookPreparationProgress(
			phase = if (bookPreparationDrained && !bookPreparationRecording) {
				ReaderBookPreparationPhase.Incomplete
			} else {
				ReaderBookPreparationPhase.Preparing
			},
			preparedPages = progress.durablePages,
			plannedPages = progress.plannedPages,
			preparedChapters = progress.durableChapters,
			plannedChapters = progress.plannedChapters,
			orientation = orientation
		)
		lastBookPreparationProgress = reported
		listener(reported)
	}

	fun updatePageCacheOptions(scope: String?, layouts: String?) {
		val previousScope = pageCacheScope
		pageCacheScope = normalizeReaderPageCacheScope(scope)
		if (pageCacheScope != previousScope && !destroyed) {
			// The opening question (or the setting) changed the scope of an open book: the plans
			// already made take the new chapters now instead of at the next preparation.
			val wholeBook = wholeBookPreparationAllowed()
			candidateBackgroundPrefetch = candidateBackgroundPrefetch?.withWholeBook(wholeBook)
			pendingReadyBackgroundPrefetch = pendingReadyBackgroundPrefetch?.withWholeBook(wholeBook)
			durableBackgroundPrefetch?.withWholeBook(wholeBook)?.let(::publishDurableAdjacentChapterPlan)
		}
		pageCacheLayouts = normalizeReaderPageCacheLayouts(layouts)
		if (pageCacheLayouts != ReaderPageCacheLayouts.Both) onCurrentLayoutSettledChanged(false)
	}

	private fun failCurrentPreparationGeneration(error: String) {
		if (failedPreparationGeneration == preparationGeneration || destroyed) return
		failedPreparationGeneration = preparationGeneration
		retryPreparationInProgress = false
		relayoutEarlyRelease = false
		rasterProofPreparationGeneration = null
		activeDeckPreparationGeneration = null
		readyPreparationGeneration = null
		pendingReadyBackgroundPrefetch = null
		cancelPrewarm(reason = "terminal-failure:$preparationGeneration")
		cancelRasterRepairs("terminal-failure:$preparationGeneration")
		cancelBackgroundPrefetch("terminal-failure:$preparationGeneration")
		passiveRasterPreparationPortProvider()?.cancel()
		publishPreparationState(
			phase = ReaderPagePreparationPhase.Failed,
			error = error,
			retryable = true
		)
	}

	/**
	 * Escape hatch for #23: a generation failed by memory pressure gets one automatic
	 * fresh retry when the host window becomes visible again, instead of leaving a sticky
	 * Failed card. A second failure keeps the user-facing Retry path.
	 */
	fun onHostWindowVisible(): Long? {
		if (destroyed) return null
		val memoryFailed = memoryFailedPreparationGeneration
		if (memoryFailed == null || memoryFailed != failedPreparationGeneration) return null
		if (memoryFailed != preparationGeneration) return null
		memoryFailedPreparationGeneration = null
		logLoadingEvent(
			event = "memory-failure-resume-retry",
			detail = "generation=$memoryFailed"
		)
		return retryPreparation()
	}

	fun retryPreparation(): Long? {
		if (
			destroyed ||
				retryPreparationInProgress ||
				failedPreparationGeneration != preparationGeneration
		) return null
		startFreshGeneration(reason = "fresh-retry")
		onRequestPrewarm()
		return preparationGeneration
	}

	/** Retires the failed generation's work and opens a fresh one; the caller requests the prewarm. */
	private fun startFreshGeneration(reason: String) {
		retryPreparationInProgress = true
		cancelPrewarm(reason = reason)
		cancelRasterRepairs(reason)
		cancelBackgroundPrefetch(reason)
		if (!passiveSessionRetiredForMemory) {
			passiveRasterPreparationPortProvider()?.cancel()
		}
		preparationGeneration = Math.incrementExact(preparationGeneration)
		failedPreparationGeneration = null
		rasterProofPreparationGeneration = null
		activeDeckPreparationGeneration = null
		readyPreparationGeneration = null
		pendingReadyBackgroundPrefetch = null
		passiveSessionRetiredForMemory = false
	}

	/**
	 * The renderer rejected the deck it was presenting. Nothing else re-prepares it, so the
	 * preparation fails with Retry instead of leaving a bar that never finishes.
	 */
	fun onRendererFailed() {
		if (destroyed) return
		failCurrentPreparationGeneration("Page rendering failed.")
	}

	fun hasFailedPreparation(): Boolean = failedPreparationGeneration == preparationGeneration

	fun onPassiveRasterStartupFailed() {
		// A failed optional prewarm must not revoke a chapter already proved ready.
		if (readyPreparationGeneration == preparationGeneration) return
		failCurrentPreparationGeneration("Offscreen page preparation is unavailable.")
	}

	fun onProfileBootstrapFailed() {
		if (destroyed) return
		failCurrentPreparationGeneration(
			"Page preparation could not read the current layout."
		)
	}

	fun onPaginationReadinessLost() {
		if (destroyed) return
		cancelBackgroundPrefetch("pagination-not-ready")
		cancelRasterRepairs("pagination-not-ready")
		enterBlockingPreparation("pagination-not-ready")
		cancelPrewarm(reason = "pagination-not-ready")
	}

	fun onPaginationBootstrapFailed() {
		if (destroyed) return
		failCurrentPreparationGeneration(
			"Page preparation could not read pagination."
		)
	}

	fun onRetryEvent(event: ReaderPageRasterRetryEvent): Boolean =
		deferredRetryCoordinator.onRetryEvent(event)

	fun onPassiveRasterPreparationAvailable() {
		if (destroyed) return
		val passiveHostAvailable =
			passiveRasterPreparationPortProvider()?.isAvailable == true
		if (passivePrewarmDeferral != null && passiveHostAvailable) {
			passivePrewarmDeferral = null
			onRequestPrewarm()
			return
		}
		if (
			passiveHostAvailable &&
			deferredRetryCoordinator.onRetryEvent(
				ReaderPageRasterRetryEvent.PassiveHostAvailable
			)
		) {
			return
		}
		if (deferredBackgroundPrefetchStart != null) {
			resumeDeferredBackgroundPrefetchStart()
		}
		if (deferredRasterRepairPageIndex != null) {
			if (deferredRasterRepairSessionId == null) {
				deferredRasterRepairPageIndex = null
				startNextRasterRepair()
			}
			return
		}
		adjacentChapterPrefetchCoordinator.onPassiveAvailable()
	}

	fun onCanonicalLiveCommitIssued(): Boolean =
		deferredRetryCoordinator.onRetryEvent(
			ReaderPageRasterRetryEvent.CanonicalLiveCommitIssued
		)

	fun onCanonicalLiveCommitRecoveryFailed(deferredSessionId: Long): Boolean {
		if (
			destroyed ||
			!deferredRetryCoordinator.hasDeferred(
				sessionId = deferredSessionId,
				reason = ReaderPageRasterDeferralReason.CanonicalLiveCommitUnavailable
			)
		) {
			return false
		}
		failCurrentPreparationGeneration(
			"Page preparation could not establish live authority."
		)
		return true
	}

	fun onRasterProfileEpochChanged(epoch: Long?) {
		if (destroyed || currentRasterProfileEpoch == epoch) return
		val replacedProfile = currentRasterProfileEpoch != null && epoch != null
		currentRasterProfileEpoch = epoch
		if (replacedProfile) {
			cancelBackgroundPrefetch("raster-profile-replaced")
			cancelPrewarm(reason = "raster-profile-replaced")
			hasPreparedBefore = false
			readableJumpPreparation = false
				durableRasterPageIndices.clear()
			publishPreparationState(ReaderPagePreparationPhase.Idle)
			onRequestPrewarm()
			return
		}
		if (epoch == null) {
			durableBackgroundPrefetch = null
			adjacentChapterPrefetchCoordinator.clear()
			rasterBackgroundBatchController.resetRetryState()
			clearBackgroundPrefetchWebView()
			return
		}
		durableBackgroundPrefetch?.let(::publishDurableAdjacentChapterPlan)
	}

	fun onPreparedActiveDeckChanged(deck: ReaderPagePreparedActiveDeck?) {
		if (destroyed) return
		adjacentChapterPrefetchCoordinator.onPreparedActiveDeckChanged(deck)
		activeDeckPreparationGeneration = deck?.preparationGeneration
		publishReadyPreparationIfProven()
	}

	fun onProtectedRasterSourcePageIndicesChanged(pageIndices: Set<Int>) {
		if (destroyed) return
		protectedRasterSourcePageIndices = pageIndices.filterTo(linkedSetOf()) { it >= 0 }
	}

	fun onWebViewAttachmentChanged(attached: Boolean) {
		if (destroyed) return
		adjacentChapterPrefetchCoordinator.onHostAvailabilityChanged(attached)
		if (!attached) {
			cancelRasterRepairs("webview-detached")
			deferPrewarmForWebViewDetach()
		}
	}

	fun onPointerInteractionChanged(active: Boolean) {
		if (destroyed) return
		pointerInteractionActive = active
		adjacentChapterPrefetchCoordinator.onInteractionActiveChanged(active)
		if (
			!active &&
			pendingVisualRestorations.isEmpty() &&
			resumePreparationAfterVisualRestoration
		) {
			resumePreparationAfterVisualRestoration = false
			onRequestPrewarm()
		}
	}

	fun cancelAllDeferredRetries() {
		deferredRetryCoordinator.cancelAll()
		deferredPrewarmSessionId = null
		deferredRasterRepairSessionId = null
		deferredRasterRepairPageIndex = null
	}

	private fun newRetryAttempt(retryCount: Int = 0): ReaderPageRasterRetryAttempt =
		ReaderPageRasterRetryAttempt(
			sessionId = Math.incrementExact(nextDeferredRetrySessionId).also {
				nextDeferredRetrySessionId = it
			},
			retryCount = retryCount,
			observedVersions = ReaderPageRasterDeferralReason.entries.associateWith(
				deferredRetryCoordinator::observeVersion
			)
		)

	private fun isPreparationGenerationCurrent(candidate: Long): Boolean =
		candidate == preparationGeneration &&
			failedPreparationGeneration != candidate &&
			!destroyed

	private fun publishReadyPreparationIfProven() {
		if (!isPreparationGenerationCurrent(preparationGeneration)) return
		if (rasterProofPreparationGeneration != preparationGeneration) return
		if (
			retryPreparationInProgress &&
				activeDeckPreparationGeneration != preparationGeneration
		) {
			onRasterProofReady(preparationGeneration)
			return
		}
		if (readyPreparationGeneration == preparationGeneration) return
		readyPreparationGeneration = preparationGeneration
		retryPreparationInProgress = false
		publishPreparationState(ReaderPagePreparationPhase.Ready)
		pendingReadyBackgroundPrefetch?.let(::publishDurableAdjacentChapterPlan)
		pendingReadyBackgroundPrefetch = null
	}

	fun destroy(): Deferred<Unit> {
		if (!destroyed) destroyed = true
		return teardown.start()
	}

	private fun fenceForDestroy() {
		var failure: Throwable? = null
		fun capture(action: () -> Unit) {
			try {
				action()
			} catch (next: Throwable) {
				val first = failure
				if (first == null) failure = next
				else if (next !== first) first.addSuppressed(next)
			}
		}
		capture(fenceCallbacks)
		capture { cancelBackgroundPrefetch("destroy") }
		capture { cancelRasterRepairs("destroy") }
		capture { cancelPrewarm(reason = "destroy") }
		capture(::cancelAllDeferredRetries)
		capture { currentVisualPageIndex = null }
		capture {
			bundleSource.clearPublicationCapacityAvailableListener(onRequestPrewarm)
		}
		capture { applicationContext.unregisterComponentCallbacks(memoryCallbacks) }
		failure?.let { throw it }
	}

	suspend fun destroyAndJoin() {
		destroy().await()
	}

	fun invalidate(reason: String, clearVisualPageIndex: Boolean = false, layoutRegeneration: Boolean = false) {
		if (destroyed) return
		cancelBackgroundPrefetch("invalidate:$reason")
		cancelRasterRepairs("invalidate:$reason")
		cancelPrewarm(reason = "invalidate:$reason")
		bundleSource.invalidate(reason)
		hasPreparedBefore = false
		readableJumpPreparation = false
		// A follow-up invalidation (the relayout shell cover appearing) must not disarm a pending
		// relayout release; only a position reset does (#63).
		relayoutEarlyRelease = (layoutRegeneration || relayoutEarlyRelease) && !clearVisualPageIndex
		preparedChapterRange = null
		candidateChapterRange = null
		candidateBlockingPageIndices = emptySet()
		preparedPageCount = 0
		candidatePageCount = 0
		preparedStep = 1
		candidateStep = 1
		durableRasterPageIndices.clear()
		preparedRepairPageIndices = emptySet()
		candidateRepairPageIndices = emptySet()
		protectedRasterSourcePageIndices = emptySet()
		if (clearVisualPageIndex) currentVisualPageIndex = null
		publishPreparationState(ReaderPagePreparationPhase.Idle)
		logLoadingEvent(
			event = "invalidated",
			detail = "reason=$reason clearVisualPageIndex=$clearVisualPageIndex " +
				"visual=$currentVisualPageIndex generation=${bundleSource.currentGeneration()}"
		)
	}

	fun invalidateCurrentVisualSnapshot(reason: String) {
		if (destroyed) return
		cancelBackgroundPrefetch("invalidate-current:$reason")
		cancelRasterRepairs("invalidate-current:$reason")
		cancelPrewarm(reason = "invalidate-current:$reason")
		val pageIndex = currentVisualPageIndex
		// The invalidated raster is no longer stored, so the next session renders it again.
		if (pageIndex == null) {
			bundleSource.invalidate(reason)
			durableRasterPageIndices.clear()
		} else {
			bundleSource.invalidatePage(pageIndex, reason)
			durableRasterPageIndices -= pageIndex
		}
	}

	/** The live page rejected [pageIndex]'s stored raster: drop it so it is rendered again. */
	fun discardRejectedRasterPage(pageIndex: Int) {
		if (destroyed) return
		bundleSource.discardRejectedPage(pageIndex)
		durableRasterPageIndices -= pageIndex
	}

	fun synchronizeVisualPageIndex(pageIndex: Int?, reason: String?) {
		if (destroyed) return
		if (pageIndex == null) {
			cancelBackgroundPrefetch("visual-index-cleared:${reason ?: "unspecified"}")
			cancelRasterRepairs("visual-index-cleared:${reason ?: "unspecified"}")
			cancelPrewarm(reason = "visual-index-cleared:${reason ?: "unspecified"}")
			currentVisualPageIndex = null
			enterBlockingPreparation("visual-index-cleared:${reason ?: "unspecified"}")
			return
		}
		if (pageIndex < 0) return
		// #85: a failed generation refuses every later preparation, so a jump away from the page
		// that failed kept the Failed card at the new position. The move starts one fresh
		// generation; a second failure before any success keeps the Retry card.
		if (
			failedPreparationGeneration == preparationGeneration &&
			currentVisualPageIndex != pageIndex &&
			!relocationRetryUsed
		) {
			relocationRetryUsed = true
			memoryFailedPreparationGeneration = null
			logLoadingEvent(
				event = "failed-generation-relocated",
				detail = "page=$pageIndex from=$currentVisualPageIndex reason=$reason generation=$preparationGeneration"
			)
			startFreshGeneration(reason = "relocated-after-failure")
		}
		val visualCenterChanging = currentVisualPageIndex != pageIndex
		val requiredWindow = readerPageRasterBlockingWindow(
			centerPageIndex = pageIndex,
			step = preparedStep,
			pageCount = preparedPageCount
		)
		val requiredWindowDurable = requiredWindow.isNotEmpty() &&
			requiredWindow.all(durableRasterPageIndices::contains)
		val prewarmPending = prewarmInProgress || deferredPrewarmSessionId != null
		if (readerPageCanReusePreparedWindow(
				reason = reason,
				requiredWindowDurable = requiredWindowDurable,
				visualCenterChanging = visualCenterChanging,
				rasterRepairPending = rasterRepairCallbacks.isNotEmpty(),
				prewarmPending = prewarmPending
			)
		) {
			currentVisualPageIndex = pageIndex
			bundleSource.protectEncodedWindow(pageIndex, preparedStep, preparedPageCount)
			bundleSource.protectDecodedWindow(pageIndex, preparedStep, preparedPageCount)
			logLoadingEvent(
				event = "ordinary-turn-reused",
				detail = "page=$pageIndex blocking=${requiredWindow.sorted()} " +
					"generation=${bundleSource.currentGeneration()}"
			)
			if (visualCenterChanging && !prewarmPending) onRequestPrewarm()
			return
		}
		val exactTurn = reason == "page-turn:exact"
		val restoresCover = readerPageVisualChangeRestoresCover(
			hasPreparedBefore = hasPreparedBefore,
			insidePreparedChapter = preparedChapterRange?.contains(pageIndex) == true,
			exactTurn = exactTurn
		)
		// #63: a TOC jump may already be under the cover (pagination readiness is lost first),
		// so a jump out of a prepared chapter is recognised by the range, not by the cover.
		val jumpsOutOfPreparedChapter = !exactTurn &&
			preparedChapterRange?.contains(pageIndex) == false
		if (currentVisualPageIndex == pageIndex) {
			if (reason == "page-turn:exact" && !prewarmPending) onRequestPrewarm()
			return
		}
		if (restoresCover) {
			// The jump's page is already readable (the live page shows it); only the curl deck
			// waits for its pages, so the reader keeps reading instead of the preparation screen.
			enterBlockingPreparation("chapter-entry:${reason ?: "unspecified"}", keepsPagePresented = true)
		}
		beginBlockingBackgroundPrefetchSession()
		cancelRasterRepairs("visual-index-changed:${reason ?: "unspecified"}")
		cancelPrewarm(reason = "visual-index-changed:${reason ?: "unspecified"}")
		// #63: a jump into another chapter lifts the cover once the curl deck's window is
		// stored, like a relayout; the rest of the chapter prepares in the background.
		if (jumpsOutOfPreparedChapter) relayoutEarlyRelease = true
		deferPreparationForVisualRestoration()
		currentVisualPageIndex = pageIndex
		logLoadingEvent(
			event = "visual-index-synchronized",
			detail = "page=$pageIndex reason=$reason generation=${bundleSource.currentGeneration()} " +
				"blockingComplete=$requiredWindowDurable"
		)
		onRequestPrewarm()
	}

	private fun preparedWindowIsDurable(): Boolean {
		if (!hasPreparedBefore || retryPreparationInProgress) return false
		val pageIndex = currentVisualPageIndex ?: return false
		val window = readerPageRasterBlockingWindow(pageIndex, preparedStep, preparedPageCount)
		return window.isNotEmpty() && window.all(durableRasterPageIndices::contains)
	}

	fun attachRasterRepairQaFault(
		pageIndex: Int,
		correlation: ReaderPageQaFaultCorrelation
	) {
		if (destroyed || pageIndex < 0) return
		val activeCorrelation =
			rasterRepairQaFaultCorrelations.putIfAbsent(pageIndex, correlation) ?: correlation
		rasterRepairDiagnostics[pageIndex]?.let { operation ->
			if (operation.qaFaultCorrelation == null) {
				rasterRepairDiagnostics[pageIndex] =
					operation.copy(qaFaultCorrelation = activeCorrelation)
			}
		}
	}

	private fun eligibleRasterRepairPageIndices(): Set<Int> =
		readerPageRasterRepairPageIndices(
			preparedPageIndices = preparedRepairPageIndices,
			protectedSourcePageIndices = protectedRasterSourcePageIndices,
			pageCount = preparedPageCount
		)

	fun repairRasterPage(
		pageIndex: Int,
		onComplete: (ReaderPageRasterRepairResult) -> Unit
	) = repairRasterPage(pageIndex, null, onComplete)

	fun repairRasterPage(
		pageIndex: Int,
		qaFaultCorrelation: ReaderPageQaFaultCorrelation?,
		onComplete: (ReaderPageRasterRepairResult) -> Unit
	) {
		val repairPages = eligibleRasterRepairPageIndices()
		val immediateFailure = when {
			destroyed -> ReaderPageRasterRepairResult.Cancelled
			pageIndex < 0 || pageIndex !in repairPages ->
				ReaderPageRasterRepairResult.Failed("outside-prepared-window")
			else -> null
		}
		if (immediateFailure != null) {
			logLoadingEvent(
				event = "page-repair-failed",
				detail = "page=$pageIndex reason=outside-prepared-window pages=$repairPages"
			)
			onComplete(immediateFailure)
			return
		}
		// The loader proved this page is neither decoded nor stored; its durability claim is stale.
		durableRasterPageIndices -= pageIndex
		resumePrewarmAfterRasterRepairs = true
		val callbacks = rasterRepairCallbacks.getOrPut(pageIndex) { mutableListOf() }
		callbacks += onComplete
		qaFaultCorrelation?.let { correlation ->
			rasterRepairQaFaultCorrelations.putIfAbsent(pageIndex, correlation)
		}
		logLoadingEvent(
			event = "page-repair-requested",
			detail = "page=$pageIndex queued=${activeRasterRepairPageIndex != null} " +
				"pages=$repairPages generation=${bundleSource.currentGeneration()}"
		)
		startNextRasterRepair()
	}

	private fun clearActiveRasterRepair(pageIndex: Int, reason: String) {
		if (activeRasterRepairPageIndex != pageIndex) return
		activeRasterRepairPageIndex = null
		activeRasterRepairSessionId = null
		logLoadingEvent(
			event = "page-repair-released",
			detail = "page=$pageIndex reason=$reason generation=${bundleSource.currentGeneration()}"
		)
	}

	private fun startNextRasterRepair() {
		if (deferPreparationForVisualRestoration()) return
		if (
			activeRasterRepairPageIndex != null ||
				deferredRasterRepairPageIndex != null ||
				prewarmInProgress ||
				destroyed
		) return
		val pageIndex = rasterRepairCallbacks.keys.firstOrNull() ?: return
		if (pageIndex !in rasterRepairDiagnostics) {
			diagnostics?.startOperation(
				rasterGeneration = bundleSource.currentGeneration(),
				ordinal = currentVisualPageIndex ?: pageIndex,
				qaFaultCorrelation = rasterRepairQaFaultCorrelations[pageIndex]
			)?.let { operation ->
				rasterRepairDiagnostics[pageIndex] = operation
				diagnostics.repair(
					operation,
					ReaderPageRepairDiagnosticState.Started
				)
			}
		}
		deferredPrewarmSessionId?.let { sessionId ->
			if (deferredRetryCoordinator.cancel(sessionId)) {
				resumePrewarmAfterRasterRepairs = true
			}
		}
		adjacentChapterPrefetchCoordinator.suspendForForegroundWork()
		if (deferPreparationForVisualRestoration()) return
		val retryAttempt = newRetryAttempt()
		val webView = webViewProvider()?.takeIf { it.isAttachedToWindow }
		if (webView == null) {
			deferRasterRepair(
				pageIndex = pageIndex,
				reason = ReaderPageRasterDeferralReason.WebViewDetached,
				retryAttempt = retryAttempt,
				detail = "webview-unavailable"
			)
			return
		}
		val kind = if (expectedLayoutMode(webView) == "spread") {
			ReaderPageTurnTransitionKind.LandscapeSpreadSlide
		} else {
			ReaderPageTurnTransitionKind.PortraitSlide
		}
		val centerOrdinal = currentVisualPageIndex
		val reference = centerOrdinal?.let { index -> retainedSnapshot(index, kind) }
		if (reference == null) {
			deferRasterRepair(
				pageIndex = pageIndex,
				reason = ReaderPageRasterDeferralReason.ContentNotReady,
				retryAttempt = retryAttempt,
				detail = "reference-unavailable:$centerOrdinal"
			)
			onRequestPrewarm()
			return
		}
		val passiveRasterPreparationPort = passiveRasterPreparationPortProvider()
			?.takeIf { it.isAvailable }
		if (passiveRasterPreparationPort == null) {
			reference.release()
			deferRasterRepair(
				pageIndex = pageIndex,
				reason = ReaderPageRasterDeferralReason.PassiveHostUnavailable,
				retryAttempt = retryAttempt,
				detail = "passive-raster-unavailable"
			)
			return
		}
		activeRasterRepairPageIndex = pageIndex
		activeRasterRepairSessionId = retryAttempt.sessionId
		val generation = bundleSource.currentGeneration()
		val preparationGeneration = preparationGeneration
		val repairPages = eligibleRasterRepairPageIndices()
		val started = passiveRasterPreparationPort.start(
			kind = kind,
			reference = reference,
			targets = listOf(
				ReaderPageRasterBatchTarget(
					pageIndex = pageIndex,
					priority = ReaderPageRasterPriority.CurrentChapter,
					authority = ReaderPageRasterTargetAuthority.OffscreenPassive
				)
			),
			rasterGeneration = generation,
			preparationGeneration = preparationGeneration,
			isPreparationGenerationCurrent = ::isPreparationGenerationCurrent,
			isStillCurrent = {
				activeRasterRepairPageIndex == pageIndex &&
					activeRasterRepairSessionId == retryAttempt.sessionId &&
					generation == bundleSource.currentGeneration() &&
					isPreparationGenerationCurrent(preparationGeneration) &&
					!destroyed
			},
			trigger = ReaderPageRasterAcquisitionTrigger.Repair,
			onComplete = completed@{ outcome ->
				if (
					activeRasterRepairPageIndex != pageIndex ||
						activeRasterRepairSessionId != retryAttempt.sessionId
				) return@completed
				when {
					!isPreparationGenerationCurrent(preparationGeneration) ||
						generation != bundleSource.currentGeneration() -> finishRasterRepair(
						pageIndex,
						ReaderPageRasterRepairResult.Cancelled,
						outcome.toString()
					)
					outcome == ReaderPageRasterBatchOutcome.Ready -> finishRasterRepair(
						pageIndex,
						readerPageRasterRepairedResult(
							repairedPageIndices = repairPages,
							centerOrdinal = centerOrdinal,
							rasterEpoch = generation,
							diagnosticOperation = rasterRepairDiagnostics[pageIndex]
						),
						outcome.toString()
					)
					outcome == ReaderPageRasterBatchOutcome.Cancelled -> finishRasterRepair(
						pageIndex,
						ReaderPageRasterRepairResult.Cancelled,
						outcome.toString()
					)
					outcome is ReaderPageRasterBatchOutcome.Deferred -> deferRasterRepair(
						pageIndex = pageIndex,
						reason = readerPageRasterDeferralReason(outcome),
						retryAttempt = retryAttempt,
						detail = outcome.toString()
					)
					outcome is ReaderPageRasterBatchOutcome.Failed -> finishRasterRepair(
						pageIndex,
						ReaderPageRasterRepairResult.Failed(outcome.diagnostic),
						outcome.toString()
					)
				}
			}
		)
		if (!started && activeRasterRepairSessionId == retryAttempt.sessionId) {
			deferRasterRepair(
				pageIndex = pageIndex,
				reason = ReaderPageRasterDeferralReason.PassiveHostUnavailable,
				retryAttempt = retryAttempt,
				detail = "passive-raster-unavailable"
			)
		}
	}

	private fun deferRasterRepair(
		pageIndex: Int,
		reason: ReaderPageRasterDeferralReason,
		retryAttempt: ReaderPageRasterRetryAttempt,
		detail: String
	) {
		if (rasterRepairCallbacks[pageIndex].isNullOrEmpty()) return
		val deferrals = (rasterRepairDeferrals[pageIndex] ?: 0) + 1
		if (deferrals > ReaderPageRasterMaxRepairDeferrals) {
			finishRasterRepair(
				pageIndex,
				ReaderPageRasterRepairResult.Deferred(reason),
				"deferral-limit:$detail"
			)
			return
		}
		rasterRepairDeferrals[pageIndex] = deferrals
		clearActiveRasterRepair(pageIndex, "repair-deferred:$reason")
		deferredRasterRepairPageIndex = pageIndex
		deferredRasterRepairSessionId = retryAttempt.sessionId
		rasterRepairDiagnostics[pageIndex]?.let { operation ->
			diagnostics?.repair(
				operation = operation,
				state = ReaderPageRepairDiagnosticState.Deferred,
				reason = reason
			)
		}
		logLoadingEvent(
			event = "page-repair-deferred",
			detail = "page=$pageIndex reason=$reason detail=$detail " +
				"generation=${bundleSource.currentGeneration()}"
		)
		deferredRetryCoordinator.defer(
			sessionId = retryAttempt.sessionId,
			reason = reason,
			observedVersion = retryAttempt.observedVersion(reason),
			retry = retry@{
				if (deferredRasterRepairSessionId != retryAttempt.sessionId || destroyed) {
					return@retry
				}
				deferredRasterRepairSessionId = null
				deferredRasterRepairPageIndex = null
				startNextRasterRepair()
			},
			cancel = {
				if (deferredRasterRepairSessionId == retryAttempt.sessionId) {
					deferredRasterRepairSessionId = null
					deferredRasterRepairPageIndex = null
				}
			}
		)
		if (
			reason == ReaderPageRasterDeferralReason.LayoutUnstable ||
			reason == ReaderPageRasterDeferralReason.WebViewDetached ||
			reason == ReaderPageRasterDeferralReason.PassiveHostUnavailable ||
			reason == ReaderPageRasterDeferralReason.CanonicalLiveCommitUnavailable
		) {
			onAwaitHostEvent(reason, retryAttempt.sessionId)
		}
	}

	private fun finishRasterRepair(
		pageIndex: Int,
		result: ReaderPageRasterRepairResult,
		detail: String
	) {
		val callbacks = rasterRepairCallbacks.remove(pageIndex) ?: return
		rasterRepairQaFaultCorrelations.remove(pageIndex)
		rasterRepairDeferrals.remove(pageIndex)
		val repairDiagnostic = rasterRepairDiagnostics.remove(pageIndex)
		repairDiagnostic?.let { operation ->
			when (result) {
				is ReaderPageRasterRepairResult.Repaired -> diagnostics?.repair(
					operation,
					ReaderPageRepairDiagnosticState.Ready
				)
				is ReaderPageRasterRepairResult.Deferred -> diagnostics?.repair(
					operation,
					ReaderPageRepairDiagnosticState.Deferred,
					result.reason
				)
				is ReaderPageRasterRepairResult.Failed -> diagnostics?.repair(
					operation,
					ReaderPageRepairDiagnosticState.Failed
				)
				ReaderPageRasterRepairResult.Cancelled -> diagnostics?.repair(
					operation,
					ReaderPageRepairDiagnosticState.Cancelled
				)
			}
		}
		clearActiveRasterRepair(pageIndex, "repair-finished:$result")
		if (deferredRasterRepairPageIndex == pageIndex) {
			deferredRasterRepairSessionId?.let(deferredRetryCoordinator::cancel)
			deferredRasterRepairPageIndex = null
			}
		val completed = result is ReaderPageRasterRepairResult.Repaired
		logLoadingEvent(
			event = if (completed) "page-repair-completed" else "page-repair-failed",
			detail = "page=$pageIndex detail=$detail generation=${bundleSource.currentGeneration()}"
		)
		callbacks.forEach { callback -> callback(result) }
		if (rasterRepairCallbacks.isEmpty()) {
			adjacentChapterPrefetchCoordinator.resumeAfterForegroundWork()
		}
		if (rasterRepairCallbacks.isEmpty() && resumePrewarmAfterRasterRepairs) {
			resumePrewarmAfterRasterRepairs = false
			onRequestPrewarm()
		} else {
			startNextRasterRepair()
		}
	}

	private fun readerPageRasterDeferralReason(
		outcome: ReaderPageRasterBatchOutcome.Deferred
	): ReaderPageRasterDeferralReason {
		val diagnostic = "${outcome.stage}:${outcome.reason}".lowercase()
		return when {
			diagnostic == "passive-host:capture-unavailable" ||
				diagnostic == "passive-host:passive-raster-unavailable" ||
				diagnostic.startsWith("passive-host:passive-raster-unavailable:") ->
				ReaderPageRasterDeferralReason.PassiveHostUnavailable
			diagnostic == "passive-manifest:canonical-live-commit-unavailable" ||
				diagnostic == "passive-manifest:canonical-rendered-destination-absent" ||
				diagnostic == "passive-admission:canonical-destination-recommitted" ||
				diagnostic == "passive-admission:canonical-rendered-destination-absent" ->
				ReaderPageRasterDeferralReason.CanonicalLiveCommitUnavailable
			"detach" in diagnostic || "webview" in diagnostic ->
				ReaderPageRasterDeferralReason.WebViewDetached
			"layout" in diagnostic -> ReaderPageRasterDeferralReason.LayoutUnstable
			"pagination" in diagnostic || "plan" in diagnostic ->
				ReaderPageRasterDeferralReason.PaginationNotReady
			"paused" in diagnostic -> ReaderPageRasterDeferralReason.ReaderPaused
			else -> ReaderPageRasterDeferralReason.ContentNotReady
		}
	}

	private fun cancelRasterRepairs(reason: String) {
		val callbacks = rasterRepairCallbacks.values.flatten()
		val pages = rasterRepairCallbacks.keys.toList()
		rasterRepairDiagnostics.values.forEach { operation ->
			diagnostics?.repair(
				operation,
				ReaderPageRepairDiagnosticState.Cancelled
			)
		}
		rasterRepairDiagnostics.clear()
		rasterRepairQaFaultCorrelations.clear()
		rasterRepairDeferrals.clear()
		rasterRepairCallbacks.clear()
		val hadActiveRepair = activeRasterRepairPageIndex != null
		activeRasterRepairPageIndex = null
		activeRasterRepairSessionId = null
		deferredRasterRepairSessionId?.let(deferredRetryCoordinator::cancel)
		deferredRasterRepairSessionId = null
		deferredRasterRepairPageIndex = null
		resumePrewarmAfterRasterRepairs = false
		if (hadActiveRepair) passiveRasterPreparationPortProvider()?.cancel()
		if (pages.isNotEmpty()) {
			logLoadingEvent(
				event = "page-repair-failed",
				detail = "pages=${pages.joinToString(",")} reason=cancelled:$reason"
			)
		}
		callbacks.forEach { callback -> callback(ReaderPageRasterRepairResult.Cancelled) }
	}

	private fun beginBlockingBackgroundPrefetchSession() {
		adjacentChapterPrefetchCoordinator.beginBlockingSession()
		rasterBackgroundBatchController.resetRetryState()
		candidateBackgroundPrefetch = null
		durableBackgroundPrefetch = null
	}

	fun prewarmAdjacent(): Boolean {
		if (!canStartPreparation() || destroyed) return false
		if (failedPreparationGeneration == preparationGeneration) return true
		if (prewarmInProgress) return true
		if (deferPreparationForVisualRestoration()) return true
		if (
			activeRasterRepairPageIndex == null &&
			deferredRasterRepairPageIndex == null &&
			rasterRepairCallbacks.isNotEmpty()
		) {
			startNextRasterRepair()
		}
		if (activeRasterRepairPageIndex != null) {
			resumePrewarmAfterRasterRepairs = true
			return true
		}
		if (preparedWindowIsDurable()) {
			// Every page of the current window is already stored for this generation:
			// a new session would only re-render them and gate the curl meanwhile.
			logLoadingEvent(
				event = "prepared-window-current",
				detail = "page=$currentVisualPageIndex generation=${bundleSource.currentGeneration()}"
			)
			onPreparedWindowCurrent()
			bundleSource.retireRasterChaptersBehindCurrent()
			adjacentChapterPrefetchCoordinator.onViewSettled()
			return true
		}
		val passiveRasterPreparationPort = passiveRasterPreparationPortProvider()
			?.takeIf { it.isAvailable }
		if (!readerPageTurnCanStartPassivePrewarm(
			destroyed = destroyed,
			sessionEnabled = passiveRasterPreparationPort != null,
			visualCommitPending = false,
			idle = true
		)) {
			if (passiveRasterPreparationPort == null) {
				passivePrewarmDeferral = ReaderPageRasterBatchOutcome.Deferred(
					stage = "passive-host",
					pageIndex = currentVisualPageIndex,
					reason = "passive-raster-unavailable"
				)
				failedPreparationGeneration = preparationGeneration
				retryPreparationInProgress = false
				cancelRasterRepairs("passive-raster-unavailable")
				cancelBackgroundPrefetch("passive-raster-unavailable")
				publishPreparationState(
					phase = ReaderPagePreparationPhase.Failed,
					error = "The passive page preparation session is unavailable.",
					retryable = true
				)
				return true
			}
			return false
		}
		val webView = webViewProvider()?.takeIf { it.isAttachedToWindow } ?: return false
		deferredPrewarmSessionId?.let(deferredRetryCoordinator::cancel)
		beginBlockingBackgroundPrefetchSession()
		if (deferPreparationForVisualRestoration()) return true
		cancelRasterRepairs("blocking-session-started")
		val session = ++prewarmSession
		passivePrewarmDeferral = null
		val resumedDiagnostic = deferredPrewarmDiagnostic
		if (resumedDiagnostic == null) {
			prewarmAcquisitionTriggerClassified = false
		}
		var preparationDiagnostic = if (resumedDiagnostic == null) {
			diagnostics?.startOperation(
				rasterGeneration = bundleSource.currentGeneration(),
				ordinal = currentVisualPageIndex ?: -1
			)
		} else {
			diagnostics?.startRetryOperation(
				root = resumedDiagnostic,
				rasterGeneration = bundleSource.currentGeneration(),
				ordinal = currentVisualPageIndex ?: -1
			)
		}
		var qaDeferralReason: ReaderPageRasterDeferralReason? = null
		if (resumedDiagnostic == null) {
			val preparationAttemptId = preparationDiagnostic?.attempt
				?: Math.incrementExact(nextQaPreparationAttemptId).also {
					nextQaPreparationAttemptId = it
				}
			consumeQaDeferral(preparationAttemptId)?.let { (reason, applied) ->
				qaDeferralReason = reason
				preparationDiagnostic = preparationDiagnostic?.copy(
					qaFaultCorrelation = applied.correlation()
				)
			}
		}
		deferredPrewarmDiagnostic = null
		activePrewarmDiagnostic = preparationDiagnostic
		preparationDiagnostic?.let { operation ->
			diagnostics?.preparation(
				operation,
				ReaderPagePreparationDiagnosticState.Attempted
			)
		}
		prewarmRetryAttempt = newRetryAttempt(pendingPrewarmRetryCount)
		pendingPrewarmRetryCount = 0
		prewarmInProgress = true
		storedPagesEarlyRelease = !hasPreparedBefore && !relayoutEarlyRelease && !retryPreparationInProgress
		rasterProofPreparationGeneration = null
		readyPreparationGeneration = null
		pendingReadyBackgroundPrefetch = null
		candidateChapterRange = null
		candidateBlockingPageIndices = emptySet()
		candidatePageCount = 0
		candidateStep = 1
		candidateRepairPageIndices = emptySet()
		candidateBackgroundPrefetch = null
		rasterPreparationCompleted = 0
		rasterPreparationRequired = 0
		rasterInteractiveCompleted = 0
		rasterInteractiveRequired = 0
		activePreparationPageNumber = currentVisualPageIndex?.let(pageNumberOfVisualIndex)
		publishPreparationState(ReaderPagePreparationPhase.Preparing)
		logLoadingEvent(
			event = "session-started",
			detail = "session=$session visual=$currentVisualPageIndex " +
				"generation=${bundleSource.currentGeneration()} preparedBefore=$hasPreparedBefore"
		)
		logPrewarmBoundary(
			event = "started",
			detail = "session=$session visual=$currentVisualPageIndex " +
				"webView=${webView.width}x${webView.height}"
		)
		qaDeferralReason?.let { reason ->
			finishPrewarm(
				ReaderPageRasterBatchOutcome.Deferred(
					stage = "qa-deferral",
					pageIndex = currentVisualPageIndex,
					reason = qaDeferralDiagnostic(reason)
				)
			)
			return true
		}
		initializeRasterCacheAndQueryPlan(
			webView = webView,
			session = session
		)
		return true
	}

	private fun initializeRasterCacheAndQueryPlan(
		webView: WebView,
		session: Long
	) {
		val initializationJob = teardownScope.launch {
			val cacheStartedAt = android.os.SystemClock.elapsedRealtime()
			try {
				initializeRasterCache(webView)
				logPrewarmBoundary(
					"cache-initialized",
					"session=$session elapsedMs=${android.os.SystemClock.elapsedRealtime() - cacheStartedAt}"
				)
			} catch (failure: CancellationException) {
				throw failure
			} catch (failure: Throwable) {
				Logger.w(
					ReaderPageRasterPreparationControllerTag,
					"Page raster cache initialization failed " +
						"failureClass=${failure::class.simpleName ?: "unknown"}"
				)
			}
			if (!isPrewarmSessionActive(session)) return@launch
			if (!webView.isAttachedToWindow) {
				finishPrewarm(
					ReaderPageRasterBatchOutcome.Deferred(
						stage = "raster-cache",
						pageIndex = currentVisualPageIndex,
						reason = "webview-detached"
					)
				)
				return@launch
			}
			if (!prewarmAcquisitionTriggerClassified) {
				activeAcquisitionTrigger = readerPageRasterAcquisitionTrigger(
					hasPreparedBefore = hasPreparedBefore,
					persistentRasterEntries = bundleSource.rasterCacheMetrics().diskEntries
				)
				prewarmAcquisitionTriggerClassified = true
			}
			queryRasterPreparationPlan(webView, session)
		}
		rasterCacheInitializationJobs += initializationJob
		initializationJob.invokeOnCompletion {
			rasterCacheInitializationJobs -= initializationJob
		}
	}

	private fun consumeQaDeferral(
		preparationAttemptId: Long
	): Pair<ReaderPageRasterDeferralReason, ReaderPageQaAppliedFault>? {
		val registry = qaFaultRegistry ?: return null
		val seams = listOf(
			ReaderPageQaFault.DeferContentNotReady to
				ReaderPageRasterDeferralReason.ContentNotReady,
			ReaderPageQaFault.DeferLayoutUnstable to
				ReaderPageRasterDeferralReason.LayoutUnstable,
			ReaderPageQaFault.DeferPaginationNotReady to
				ReaderPageRasterDeferralReason.PaginationNotReady,
			ReaderPageQaFault.DeferWebViewDetached to
				ReaderPageRasterDeferralReason.WebViewDetached,
			ReaderPageQaFault.DeferReaderPaused to
				ReaderPageRasterDeferralReason.ReaderPaused
		)
		seams.forEach { (fault, reason) ->
			val applied = registry.consumeAndApply(
				fault,
				ReaderPageQaFaultOperationContext(
					preparationAttemptId = preparationAttemptId
				)
			)
			if (applied != null) return reason to applied
		}
		return null
	}

	private fun qaDeferralDiagnostic(reason: ReaderPageRasterDeferralReason): String =
		when (reason) {
			ReaderPageRasterDeferralReason.ContentNotReady -> "content-not-ready"
			ReaderPageRasterDeferralReason.LayoutUnstable -> "layout-unstable"
			ReaderPageRasterDeferralReason.PaginationNotReady -> "pagination-not-ready"
			ReaderPageRasterDeferralReason.WebViewDetached -> "webview-detached"
			ReaderPageRasterDeferralReason.ReaderPaused -> "reader-paused"
			ReaderPageRasterDeferralReason.PassiveHostUnavailable ->
				"passive-host-unavailable"
			ReaderPageRasterDeferralReason.CanonicalLiveCommitUnavailable ->
				"canonical-live-commit-unavailable"
		}

	private fun queryRasterPreparationPlan(webView: WebView, session: Long) {
		if (!isPrewarmActive(webView, session)) return
		val queryStartedAt = android.os.SystemClock.elapsedRealtime()
		rasterPlanPort.query(webView, currentVisualPageIndex) plan@{ plan ->
			logPrewarmBoundary(
				"plan-returned",
				"session=$session elapsedMs=${android.os.SystemClock.elapsedRealtime() - queryStartedAt}"
			)
			if (!isPrewarmActive(webView, session)) return@plan
			if (plan == null) {
				logPrewarmBoundary("plan-unavailable", "session=$session")
				finishPrewarm(
					ReaderPageRasterBatchOutcome.Deferred(
						stage = "raster-plan",
						pageIndex = currentVisualPageIndex,
						reason = "pagination-not-ready"
					)
				)
				return@plan
			}
			val expectedLayout = expectedLayoutMode(webView)
			if (plan.layoutMode != expectedLayout) {
				logPrewarmBoundary(
					event = "layout-mismatch",
					detail = "session=$session actual=${plan.layoutMode} expected=$expectedLayout " +
						"center=${plan.centerPageIndex}"
				)
				finishPrewarm(
					ReaderPageRasterBatchOutcome.Deferred(
						stage = "raster-layout",
						pageIndex = plan.centerPageIndex,
						reason = "layout-unstable"
					)
				)
				return@plan
			}
			val visualPageIndex = currentVisualPageIndex
			if (visualPageIndex == null) {
				currentVisualPageIndex = plan.centerPageIndex
			} else if (visualPageIndex != plan.centerPageIndex) {
				logPrewarmBoundary(
					event = "center-mismatch",
					detail = "session=$session current=$visualPageIndex plan=${plan.centerPageIndex}"
				)
				finishPrewarm(
					ReaderPageRasterBatchOutcome.Deferred(
						stage = "raster-center",
						pageIndex = plan.centerPageIndex,
						reason = "content-not-ready"
					)
				)
				return@plan
			}
			logPrewarmBoundary(
				event = "plan-accepted",
				detail = "session=$session layout=${plan.layoutMode} center=${plan.centerPageIndex} " +
					"targets=${plan.targets.size}"
			)
			// A plan read while a relayout's new pagination profile is still landing has no chapter
			// for the current page. That is "not ready yet", not a broken chapter: defer it to the
			// pagination-ready retry (bounded by the automatic retry limit) instead of failing the
			// relayout behind a Retry dialog.
			if (plan.preparedChapterRange() == null) {
				logPrewarmBoundary(
					event = "chapter-range-absent",
					detail = "session=$session center=${plan.centerPageIndex} " +
						"chapter=${plan.currentChapterIndex} pages=${plan.pageCount}"
				)
				finishPrewarm(
					ReaderPageRasterBatchOutcome.Deferred(
						stage = "raster-plan",
						pageIndex = plan.centerPageIndex,
						reason = "pagination-not-ready"
					)
				)
				return@plan
			}
			val blockingTargets = plan.blockingTargetsOrNull()
			if (blockingTargets == null) {
				finishPrewarm(
					ReaderPageRasterBatchOutcome.Failed(
						stage = "blocking-window-plan",
						pageIndex = plan.centerPageIndex,
						reason = "incomplete-current-plus-minus-five"
					)
				)
				return@plan
			}
			candidateChapterRange = plan.preparedChapterRange()
			candidateBlockingPageIndices = blockingTargets
				.mapTo(linkedSetOf()) { target -> target.pageIndex }
			candidatePageCount = plan.pageCount
			candidateStep = plan.step
			candidateRepairPageIndices = plan.preparedRepairPageIndices()
			bundleSource.protectEncodedWindow(
				centerPageIndex = plan.centerPageIndex,
				step = plan.step,
				pageCount = plan.pageCount
			)
			bundleSource.protectDecodedWindow(
				centerPageIndex = plan.centerPageIndex,
				step = plan.step,
				pageCount = plan.pageCount
			)
			val kind = if (plan.layoutMode == "spread") {
				ReaderPageTurnTransitionKind.LandscapeSpreadSlide
			} else {
				ReaderPageTurnTransitionKind.PortraitSlide
			}
			candidateBackgroundPrefetch = ReaderPageRasterBackgroundPrefetch(
				webView = webView,
				centerPageIndex = plan.centerPageIndex,
				kind = kind,
				currentChapterIndex = plan.currentChapterIndex,
				currentChapterPageStartIndex = plan.currentChapterPageStartIndex,
				currentChapterPageCount = plan.currentChapterPageCount,
				bookPageCount = plan.pageCount,
				bookChapterRanges = plan.chapterRanges,
				chapters = plan.adjacentChapterPrefetchChapters(
					wholeBook = wholeBookPreparationAllowed(),
					earlierChapters = bookPreparationListener != null
				),
				generation = bundleSource.currentGeneration(),
				preparationGeneration = preparationGeneration,
				scopedChapters = plan.adjacentChapterPrefetchChapters(
					wholeBook = false,
					earlierChapters = bookPreparationListener != null
				),
				wholeBookChapters = plan.adjacentChapterPrefetchChapters(
					wholeBook = true,
					earlierChapters = bookPreparationListener != null
				)
			)
			val calibrationTargets = readerPageRasterCalibrationTargets(plan.targets)
			obtainRasterReference(
				webView,
				session,
				plan.centerPageIndex,
				kind,
				plan.captureGeometry
			) { reference ->
				if (!isPrewarmActive(webView, session)) {
					reference?.release()
					return@obtainRasterReference
				}
				if (reference == null || calibrationTargets.isEmpty()) {
					logPrewarmBoundary(
						event = "reference-unavailable",
						detail = "session=$session reference=${reference != null} " +
							"targets=${calibrationTargets.size}"
					)
					finishPrewarm(
						if (reference == null) {
							ReaderPageRasterBatchOutcome.Deferred(
								stage = "raster-reference",
								pageIndex = plan.centerPageIndex,
								reason = "layout-unstable-current-surface"
							)
						} else {
							ReaderPageRasterBatchOutcome.Failed(
								stage = "calibration-plan",
								pageIndex = plan.centerPageIndex,
								reason = "no-calibration-targets"
							)
						}
					)
					return@obtainRasterReference
				}
				startRasterCalibration(webView, session, plan, kind, reference, calibrationTargets)
			}
		}
	}

	private fun expectedLayoutMode(webView: WebView): String =
		if (webView.width >= webView.height * 1.12f) "spread" else "single"

	private fun startRasterCalibration(
		webView: WebView,
		session: Long,
		plan: ReaderPageRasterPreparationPlan,
		kind: ReaderPageTurnTransitionKind,
		reference: ReaderPageSlideSnapshot,
		calibrationTargets: List<ReaderPageRasterBatchTarget>
	) {
		rasterPreparationCompleted = 0
		rasterPreparationRequired = calibrationTargets.size
		rasterInteractiveCompleted = 0
		rasterInteractiveRequired = calibrationTargets.size
		activePreparationPageNumber = calibrationTargets.firstOrNull()?.pageIndex?.let(pageNumberOfVisualIndex)
		publishPreparationState(ReaderPagePreparationPhase.Preparing)
		startRasterBatch(
			webView = webView,
			session = session,
			batchLabel = "calibration",
			kind = kind,
			reference = reference,
			targets = calibrationTargets,
			completedOffset = 0,
			totalRequired = calibrationTargets.size
		) { outcome ->
			if (!isPrewarmActive(webView, session)) return@startRasterBatch
			if (outcome != ReaderPageRasterBatchOutcome.Ready) {
				finishPrewarm(outcome)
				return@startRasterBatch
			}
			rasterInteractiveCompleted = rasterInteractiveRequired
			publishPreparationState(ReaderPagePreparationPhase.Preparing)
			startRasterFollowUp(webView, session, plan, kind, calibrationTargets)
		}
	}

	private fun startRasterFollowUp(
		webView: WebView,
		session: Long,
		plan: ReaderPageRasterPreparationPlan,
		kind: ReaderPageTurnTransitionKind,
		calibrationTargets: List<ReaderPageRasterBatchTarget>
	) {
		val calibratedPages = calibrationTargets.mapTo(mutableSetOf()) { target -> target.pageIndex }
		val blockingTargets = checkNotNull(plan.blockingTargetsOrNull()) {
			"Accepted raster preparation plan lost its blocking window"
		}
		// Pages already stored for this generation are not rendered again. A relayout renders the
		// deck window first so turns can resume before the rest of the chapter.
		val releaseWindow = if (relayoutEarlyRelease || storedPagesEarlyRelease) {
			readerPageRasterBlockingWindow(
				centerPageIndex = plan.centerPageIndex,
				step = plan.step,
				pageCount = plan.pageCount,
				radius = ReaderPageRasterRelayoutReleaseRadius
			).toSet()
		} else {
			emptySet()
		}
		val followUpTargets = blockingTargets.filterNot { target ->
			target.pageIndex in calibratedPages || target.pageIndex in durableRasterPageIndices
		}.sortedBy { target -> target.pageIndex !in releaseWindow }
		if (followUpTargets.isEmpty()) {
			finishPrewarm(ReaderPageRasterBatchOutcome.Ready)
			return
		}
		val reference = retainedSnapshot(plan.centerPageIndex, kind) ?: run {
			finishPrewarm(
				ReaderPageRasterBatchOutcome.Deferred(
					stage = "follow-up-reference",
					pageIndex = plan.centerPageIndex,
					reason = "retained-snapshot-unavailable"
				)
			)
			return
		}
		val totalRequired = blockingTargets.size
		val completedOffset = totalRequired - followUpTargets.size
		rasterPreparationRequired = totalRequired
		publishPreparationState(ReaderPagePreparationPhase.Preparing)
		startRasterBatch(
			webView = webView,
			session = session,
			batchLabel = "follow-up",
			kind = kind,
			reference = reference,
			targets = followUpTargets,
			completedOffset = completedOffset,
			totalRequired = totalRequired
		) { outcome -> finishPrewarm(outcome) }
	}

	private fun startRasterBatch(
		webView: WebView,
		session: Long,
		batchLabel: String,
		kind: ReaderPageTurnTransitionKind,
		reference: ReaderPageSlideSnapshot,
		targets: List<ReaderPageRasterBatchTarget>,
		completedOffset: Int,
		totalRequired: Int,
		onComplete: (ReaderPageRasterBatchOutcome) -> Unit
	) {
		val generation = bundleSource.currentGeneration()
		val preparationGeneration = preparationGeneration
		val isBatchCurrent = {
			isPrewarmActive(webView, session) &&
				generation == bundleSource.currentGeneration() &&
				isPreparationGenerationCurrent(preparationGeneration)
		}
		val passiveRasterPreparationPort = passiveRasterPreparationPortProvider()
			?.takeIf { it.isAvailable }
		if (passiveRasterPreparationPort == null) {
			reference.release()
			onComplete(
				ReaderPageRasterBatchOutcome.Deferred(
					stage = "passive-host",
					pageIndex = targets.firstOrNull()?.pageIndex,
					reason = "passive-raster-unavailable:$batchLabel"
				)
			)
			return
		}
		val started = passiveRasterPreparationPort.start(
			kind = kind,
			reference = reference,
			targets = targets,
			rasterGeneration = generation,
			preparationGeneration = preparationGeneration,
			isPreparationGenerationCurrent = ::isPreparationGenerationCurrent,
			isStillCurrent = isBatchCurrent,
			trigger = activeAcquisitionTrigger,
			onActiveTarget = { target ->
				if (isBatchCurrent()) {
					activePreparationPageNumber = pageNumberOfVisualIndex(target.pageIndex)
					publishPreparationState(ReaderPagePreparationPhase.Preparing)
				}
			},
			onHydrationMiss = {
				if (isBatchCurrent()) storedPagesEarlyRelease = false
			},
			onTargetDurable = { target ->
				if (isBatchCurrent()) {
					durableRasterPageIndices += target.pageIndex
					releaseRelayoutOnceDeckWindowIsDurable()
				}
			},
			onProgress = { completedCount, _ ->
				if (isBatchCurrent()) {
					rasterPreparationCompleted = completedOffset + completedCount
					rasterPreparationRequired = totalRequired
					rasterInteractiveCompleted = minOf(
						rasterPreparationCompleted,
						rasterInteractiveRequired
					)
					publishPreparationState(ReaderPagePreparationPhase.Preparing)
				}
			},
			onComplete = { outcome ->
				if (!isBatchCurrent()) {
					return@start
				}
				onComplete(outcome)
			}
		)
		if (!started && isBatchCurrent()) {
			onComplete(
				ReaderPageRasterBatchOutcome.Deferred(
					stage = "passive-host",
					pageIndex = targets.firstOrNull()?.pageIndex,
					reason = "passive-raster-unavailable:$batchLabel"
				)
			)
		}
	}

	private fun obtainRasterReference(
		webView: WebView,
		session: Long,
		pageIndex: Int,
		kind: ReaderPageTurnTransitionKind,
		captureGeometry: ReaderPageTurnCaptureGeometry?,
		onResolved: (ReaderPageSlideSnapshot?) -> Unit
	) {
		val generation = bundleSource.currentGeneration()
		val isCurrent = {
			generation == bundleSource.currentGeneration() &&
				isPrewarmActive(webView, session)
		}
		currentLayoutSnapshot(pageIndex, kind)?.let { reference ->
			if (isCurrent()) {
				onResolved(reference)
			} else {
				reference.release()
				onResolved(null)
			}
			return
		}
		currentReferencePort.captureFresh(
			webView = webView,
			pageIndex = pageIndex,
			kind = kind,
			captureGeometry = captureGeometry,
			generation = generation,
			isCurrent = isCurrent,
			onResolved = onResolved
		)
	}

	/**
	 * Early release: a chapter that was readable before a layout-only change (font, size,
	 * direction, quality, rotation), or a chapter entered by a jump from a readable one (TOC,
	 * link, search; #63), becomes turnable as soon as the curl deck's window is stored. The
	 * session continues as background preparation for the rest of the chapter. A first open
	 * takes this path only while every page comes from disk; a page that must be captured
	 * keeps the whole-chapter preparation.
	 */
	private fun releaseRelayoutOnceDeckWindowIsDurable() {
		if (
			(!relayoutEarlyRelease && !storedPagesEarlyRelease) ||
			hasPreparedBefore ||
			retryPreparationInProgress
		) return
		val centerPageIndex = currentVisualPageIndex ?: return
		val window = readerPageRasterBlockingWindow(
			centerPageIndex = centerPageIndex,
			step = candidateStep,
			pageCount = candidatePageCount,
			radius = ReaderPageRasterRelayoutReleaseRadius
		)
		if (window.isEmpty() || !window.all(durableRasterPageIndices::contains)) return
		val releaseSource = if (relayoutEarlyRelease) "relayout" else "stored-pages"
		relayoutEarlyRelease = false
		storedPagesEarlyRelease = false
		hasPreparedBefore = true
		preparedChapterRange = candidateChapterRange ?: preparedChapterRange
		preparedPageCount = candidatePageCount
		preparedStep = candidateStep
		preparedRepairPageIndices = candidateRepairPageIndices
		logLoadingEvent(
			event = "relayout-released",
			detail = "page=$centerPageIndex window=${window.sorted()} source=$releaseSource " +
				"generation=${bundleSource.currentGeneration()}"
		)
		publishPreparationState(ReaderPagePreparationPhase.Preparing)
	}

	private fun isPrewarmSessionActive(session: Long): Boolean =
		prewarmInProgress &&
			prewarmSession == session &&
			!destroyed

	private fun isPrewarmActive(webView: WebView, session: Long): Boolean =
		isPrewarmSessionActive(session) && webView.isAttachedToWindow

	private fun finishPrewarm(outcome: ReaderPageRasterBatchOutcome) {
		// Sessions started over an already-prepared chapter are background work: their
		// failure keeps the chapter readable and any missing page goes through repair.
		val backgroundSession = hasPreparedBefore && !retryPreparationInProgress
		relayoutEarlyRelease = false
		storedPagesEarlyRelease = false
		fun failUnlessBackground(error: String) {
			if (!backgroundSession) {
				failCurrentPreparationGeneration(error)
				return
			}
			logLoadingEvent(event = "background-session-failed", detail = "error=$error")
			publishPreparationState(ReaderPagePreparationPhase.Ready)
		}
		val retryAttempt = prewarmRetryAttempt
		val preparationDiagnostic = activePrewarmDiagnostic
		prewarmRetryAttempt = null
		activePrewarmDiagnostic = null
		prewarmInProgress = false
		logLoadingEvent(
			event = "session-finished",
			detail = "session=$prewarmSession outcome=$outcome " +
				"completed=$rasterPreparationCompleted/$rasterPreparationRequired " +
				"interactive=$rasterInteractiveCompleted/$rasterInteractiveRequired"
		)
		logPrewarmBoundary(
			event = "batch-complete",
			detail = "outcome=$outcome completed=$rasterPreparationCompleted/$rasterPreparationRequired"
		)
		when (outcome) {
			ReaderPageRasterBatchOutcome.Ready -> {
				preparationDiagnostic?.let { operation ->
					diagnostics?.preparation(
						operation,
						ReaderPagePreparationDiagnosticState.Ready
					)
				}
				val backgroundPrefetch = candidateBackgroundPrefetch
				rasterPreparationCompleted = rasterPreparationRequired
				rasterInteractiveCompleted = rasterInteractiveRequired
				hasPreparedBefore = candidateBlockingPageIndices.isNotEmpty()
				preparedChapterRange = candidateChapterRange ?: preparedChapterRange
				preparedPageCount = candidatePageCount
				preparedStep = candidateStep
				durableRasterPageIndices += candidateBlockingPageIndices
				preparedRepairPageIndices = candidateRepairPageIndices
				rasterProofPreparationGeneration = preparationGeneration
				pendingReadyBackgroundPrefetch = backgroundPrefetch
				relocationRetryUsed = false
				publishReadyPreparationIfProven()
				bundleSource.retireRasterChaptersBehindCurrent()
			}
			ReaderPageRasterBatchOutcome.Cancelled -> {
				preparationDiagnostic?.let { operation ->
					diagnostics?.preparation(
						operation,
						ReaderPagePreparationDiagnosticState.Cancelled
					)
				}
				publishPreparationState(
					if (hasPreparedBefore) ReaderPagePreparationPhase.Ready
					else ReaderPagePreparationPhase.Idle
				)
			}
			is ReaderPageRasterBatchOutcome.Deferred -> {
				logPrewarmBoundary(
					event = "deferred",
					detail = "stage=${outcome.stage} pageIndex=${outcome.pageIndex ?: "none"} " +
						"reason=${outcome.reason}"
				)
				val attempt = checkNotNull(retryAttempt) {
					"Deferred prewarm completed without a retry attempt"
				}
				val reason = readerPageRasterDeferralReason(outcome)
				preparationDiagnostic?.let { operation ->
					diagnostics?.preparation(
						operation = operation,
						state = ReaderPagePreparationDiagnosticState.Deferred,
						reason = reason,
						eventVersion = attempt.observedVersion(reason)
					)
				}
				if (attempt.retryCount >= ReaderPageRasterMaxAutomaticRetries) {
					preparationDiagnostic?.let { operation ->
						diagnostics?.preparation(
							operation,
							ReaderPagePreparationDiagnosticState.Failed,
							reason
						)
					}
					failUnlessBackground("Page preparation did not become ready.")
				} else {
					deferredPrewarmDiagnostic = preparationDiagnostic
					publishPreparationState(ReaderPagePreparationPhase.Preparing)
					deferPrewarm(
						reason = reason,
						retryAttempt = attempt
					)
				}
			}
			is ReaderPageRasterBatchOutcome.CapacityReached -> {
				preparationDiagnostic?.let { operation ->
					diagnostics?.preparation(
						operation,
						ReaderPagePreparationDiagnosticState.Failed
					)
				}
				failUnlessBackground("Page ${outcome.pageIndex + 1} could not be stored.")
			}
			is ReaderPageRasterBatchOutcome.Failed -> {
				preparationDiagnostic?.let { operation ->
					diagnostics?.preparation(
						operation,
						ReaderPagePreparationDiagnosticState.Failed
					)
				}
				Logger.e(
					ReaderPageRasterPreparationControllerTag,
					"Page raster preparation failed ${outcome.diagnostic}"
				)
				failUnlessBackground(outcome.userMessage)
			}
		}
		if (outcome != ReaderPageRasterBatchOutcome.Ready) {
			candidateChapterRange = null
			candidateBlockingPageIndices = emptySet()
			candidatePageCount = 0
			candidateStep = 1
			candidateRepairPageIndices = emptySet()
		}
		candidateBackgroundPrefetch = null
		rasterPreparationCompleted = 0
		rasterPreparationRequired = 0
		rasterInteractiveCompleted = 0
		rasterInteractiveRequired = 0
		activePreparationPageNumber = null
		removePreparationShield(reason = "session-finished:$outcome")
		startNextRasterRepair()
	}

	private fun deferPrewarm(
		reason: ReaderPageRasterDeferralReason,
		retryAttempt: ReaderPageRasterRetryAttempt
	) {
		deferredPrewarmSessionId = retryAttempt.sessionId
		deferredRetryCoordinator.defer(
			sessionId = retryAttempt.sessionId,
			reason = reason,
			observedVersion = retryAttempt.observedVersion(reason),
			onResumed = { eventVersion ->
				deferredPrewarmDiagnostic?.let { operation ->
					diagnostics?.preparation(
						operation = operation,
						state = ReaderPagePreparationDiagnosticState.Resumed,
						reason = reason,
						eventVersion = eventVersion
					)
				}
			},
			retry = retry@{
				if (deferredPrewarmSessionId != retryAttempt.sessionId || destroyed) {
					return@retry
				}
				deferredPrewarmSessionId = null
				pendingPrewarmRetryCount = retryAttempt.retryCount + 1
				onRequestPrewarm()
			},
			cancel = {
				if (deferredPrewarmSessionId == retryAttempt.sessionId) {
					deferredPrewarmSessionId = null
				}
			}
		)
		if (
			reason == ReaderPageRasterDeferralReason.LayoutUnstable ||
			reason == ReaderPageRasterDeferralReason.WebViewDetached ||
			reason == ReaderPageRasterDeferralReason.PassiveHostUnavailable ||
			reason == ReaderPageRasterDeferralReason.CanonicalLiveCommitUnavailable
		) {
			onAwaitHostEvent(reason, retryAttempt.sessionId)
		}
	}

	private fun observeBackgroundPrefetchWebView(webView: WebView) {
		if (backgroundPrefetchWebView !== webView) {
			backgroundPrefetchWebView?.removeOnAttachStateChangeListener(
				backgroundPrefetchAttachmentListener
			)
			backgroundPrefetchWebView = webView
			webView.addOnAttachStateChangeListener(backgroundPrefetchAttachmentListener)
		}
		adjacentChapterPrefetchCoordinator.onHostAvailabilityChanged(
			webView.isAttachedToWindow
		)
	}

	private fun clearBackgroundPrefetchWebView() {
		backgroundPrefetchWebView?.removeOnAttachStateChangeListener(
			backgroundPrefetchAttachmentListener
		)
		backgroundPrefetchWebView = null
	}

	private fun publishDurableAdjacentChapterPlan(
		prefetch: ReaderPageRasterBackgroundPrefetch
	) {
		durableBackgroundPrefetch = prefetch
		val profileEpoch = currentRasterProfileEpoch ?: return
		// A chapter with no adjacent work still drains, so "Both layouts" can start (#57).
		// Only a page outside every chapter has no plan at all.
		if (
			prefetch.chapters.isEmpty() &&
			(prefetch.currentChapterIndex < 0 ||
				prefetch.currentChapterPageStartIndex < 0 ||
				prefetch.currentChapterPageCount <= 0)
		) {
			adjacentChapterPrefetchCoordinator.clear()
			clearBackgroundPrefetchWebView()
			return
		}
		observeBackgroundPrefetchWebView(prefetch.webView)
		val layout = profileEpoch to prefetch.preparationOrientation
		if (bookPreparationLayout != layout) {
			bookPreparationLayout = layout
			bookPreparationCoverage = null
			bookPreparationDrained = false
		}
		adjacentChapterPrefetchCoordinator.replaceDurablePlan(
			prefetch.qualifiedPlan(profileEpoch)
		)
		reportBookPreparation()
	}

	private fun emitPrefetchDiagnostic(
		submission: ReaderPageAdjacentChapterPrefetchSubmission,
		state: ReaderPagePrefetchDiagnosticState
	) {
		val runtime = diagnostics ?: return
		val startedAt = if (state == ReaderPagePrefetchDiagnosticState.Queued) {
			backgroundPrefetchDiagnosticStarts.getOrPut(submission.sessionId, runtime::now)
		} else {
			backgroundPrefetchDiagnosticStarts[submission.sessionId] ?: return
		}
		runtime.prefetch(
			prefetchSession = submission.sessionId,
			rasterEpoch = submission.key.rasterEpoch,
			state = state,
			targetCount = submission.targets.size,
			startedAtMs = startedAt
		)
		if (
			state == ReaderPagePrefetchDiagnosticState.Completed ||
			state == ReaderPagePrefetchDiagnosticState.CapacityReached ||
			state == ReaderPagePrefetchDiagnosticState.Cancelled ||
			state == ReaderPagePrefetchDiagnosticState.Failed
		) {
			backgroundPrefetchDiagnosticStarts.remove(submission.sessionId)
		}
	}

	private fun scheduleBackgroundPrefetch(
		submission: ReaderPageAdjacentChapterPrefetchSubmission
	) {
		emitPrefetchDiagnostic(submission, ReaderPagePrefetchDiagnosticState.Queued)
		val prefetch = durableBackgroundPrefetch
		val profileEpoch = currentRasterProfileEpoch
		if (
			prefetch == null ||
			profileEpoch == null ||
			prefetch.qualifiedPlan(profileEpoch).key != submission.key
		) {
			emitPrefetchDiagnostic(
				submission,
				ReaderPagePrefetchDiagnosticState.Cancelled
			)
			adjacentChapterPrefetchCoordinator.onBatchFinished(submission, haltRun = true)
			return
		}
		logLoadingEvent(
			event = "background-prefetch-scheduled",
			detail = "session=${submission.sessionId} chapter=${submission.chapter.identity.chapterIndex} " +
				"direction=${submission.chapter.identity.direction} pages=${submission.targets.size} " +
				"generation=${prefetch.generation}"
		)
		scheduleBackgroundPrefetchStart(submission, prefetch)
	}

	private fun scheduleBackgroundPrefetchStart(
		submission: ReaderPageAdjacentChapterPrefetchSubmission,
		prefetch: ReaderPageRasterBackgroundPrefetch
	) {
		host.post {
			if (!isBackgroundPrefetchActive(submission, prefetch)) return@post
			Looper.myQueue().addIdleHandler {
				if (isBackgroundPrefetchActive(submission, prefetch)) {
					startBackgroundPrefetch(submission, prefetch)
				}
				false
			}
		}
	}

	private fun settleViewWhenIdle() {
		host.post {
			Looper.myQueue().addIdleHandler {
				if (!destroyed && !prewarmInProgress && preparedWindowIsDurable()) {
					adjacentChapterPrefetchCoordinator.onViewSettled()
				}
				false
			}
		}
	}

	private fun resumeDeferredBackgroundPrefetchStart() {
		val deferred = deferredBackgroundPrefetchStart ?: return
		deferredBackgroundPrefetchStart = null
		if (isBackgroundPrefetchActive(deferred.submission, deferred.prefetch)) {
			scheduleBackgroundPrefetchStart(deferred.submission, deferred.prefetch)
		}
	}

	private fun startBackgroundPrefetch(
		submission: ReaderPageAdjacentChapterPrefetchSubmission,
		prefetch: ReaderPageRasterBackgroundPrefetch
	) {
		if (!isBackgroundPrefetchActive(submission, prefetch)) return
		if (pendingVisualRestorations.isNotEmpty()) {
			deferredBackgroundPrefetchStart =
				ReaderPageRasterDeferredBackgroundPrefetchStart(submission, prefetch)
			return
		}
		deferredBackgroundPrefetchStart = null
		val passiveRasterPreparationPort = passiveRasterPreparationPortProvider()
			?.takeIf { it.isAvailable }
		if (passiveRasterPreparationPort == null) {
			deferredBackgroundPrefetchStart =
				ReaderPageRasterDeferredBackgroundPrefetchStart(submission, prefetch)
			return
		}
		emitPrefetchDiagnostic(submission, ReaderPagePrefetchDiagnosticState.Running)
		// A "Prepare pages" plan outlives page turns (#71): its plan-time center page is no longer
		// retained or live after a turn, so the batch references the deck it was submitted for.
		val referencePageIndex =
			if (
				adjacentChapterPrefetchCoordinator.retainDurablePagesAcrossPlans &&
				submission.activeDeckCenterPageIndex >= 0
			) {
				submission.activeDeckCenterPageIndex
			} else {
				prefetch.centerPageIndex
			}
		val reference = retainedSnapshot(referencePageIndex, prefetch.kind)
		if (reference == null) {
			emitPrefetchDiagnostic(
				submission,
				ReaderPagePrefetchDiagnosticState.Failed
			)
			logLoadingEvent(
				event = "background-prefetch-failed",
				detail = "session=${submission.sessionId} reason=reference-unavailable " +
					"chapter=${submission.chapter.identity.chapterIndex} generation=${prefetch.generation}"
			)
			// The deck's reference page is not retained while a page turn settles (#71 tablet).
			adjacentChapterPrefetchCoordinator.onBatchDeferred(submission)
			return
		}
		backgroundBatchSubmission = submission
		logLoadingEvent(
			event = "background-prefetch-started",
			detail = "session=${submission.sessionId} chapter=${submission.chapter.identity.chapterIndex} " +
				"pages=${submission.targets.size} generation=${prefetch.generation}"
		)
		val started = passiveRasterPreparationPort.start(
			kind = prefetch.kind,
			reference = reference,
			targets = submission.targets,
			rasterGeneration = prefetch.generation,
			preparationGeneration = prefetch.preparationGeneration,
			isPreparationGenerationCurrent = ::isPreparationGenerationCurrent,
			isStillCurrent = {
				backgroundBatchSubmission == submission &&
					isBackgroundPrefetchActive(submission, prefetch)
			},
			trigger = ReaderPageRasterAcquisitionTrigger.WorkingSetRefill,
			capacityPolicy = ReaderPageRasterCapacityPolicy.StopBackgroundRefill,
			onTargetDurable = { target ->
				if (
					backgroundBatchSubmission == submission &&
					isBackgroundPrefetchActive(submission, prefetch) &&
					adjacentChapterPrefetchCoordinator.onTargetDurable(
						submission = submission,
						pageIndex = target.pageIndex
					)
				) {
					durableRasterPageIndices += target.pageIndex
					reportBookPreparation()
				}
			},
			onProgress = { completed, required ->
				if (
					backgroundBatchSubmission == submission &&
					isBackgroundPrefetchActive(submission, prefetch)
				) {
					logLoadingEvent(
						event = "background-prefetch-progress",
						detail = "session=${submission.sessionId} completed=$completed/$required " +
							"chapter=${submission.chapter.identity.chapterIndex} " +
							"generation=${prefetch.generation}"
					)
				}
			},
			onComplete = backgroundComplete@ { outcome ->
				if (backgroundBatchSubmission != submission) return@backgroundComplete
				backgroundBatchSubmission = null
				val batchAccepted = if (outcome is ReaderPageRasterBatchOutcome.Deferred) {
					// A page turn relocating the live view defers every chapter alike (#71 tablet).
					adjacentChapterPrefetchCoordinator.onBatchDeferred(submission).also { accepted ->
						// A deferral with no page turn (a failed capture on a still page) would
						// otherwise wait for a turn that never comes (#93): once the main thread is
						// idle with the window stored, the view is settled, as after a turn. The
						// coordinator still sets a chapter aside after three deferrals.
						if (accepted) settleViewWhenIdle()
					}
				} else {
					adjacentChapterPrefetchCoordinator.onBatchFinished(
						submission,
						// A full or failing page cache stops the whole run; a render failure (a
						// page turn relocating the live view) only sets its chapter aside.
						haltRun = outcome is ReaderPageRasterBatchOutcome.CapacityReached ||
							(outcome is ReaderPageRasterBatchOutcome.Failed &&
								outcome.stage == "persistent-publication")
					)
				}
				if (!batchAccepted) return@backgroundComplete
				emitPrefetchDiagnostic(
					submission,
					when (outcome) {
						ReaderPageRasterBatchOutcome.Ready ->
							ReaderPagePrefetchDiagnosticState.Completed
						is ReaderPageRasterBatchOutcome.CapacityReached ->
							ReaderPagePrefetchDiagnosticState.CapacityReached
						ReaderPageRasterBatchOutcome.Cancelled ->
							ReaderPagePrefetchDiagnosticState.Cancelled
						else -> ReaderPagePrefetchDiagnosticState.Failed
					}
				)
				logLoadingEvent(
					event = when (outcome) {
						ReaderPageRasterBatchOutcome.Ready ->
							"background-prefetch-completed"
						is ReaderPageRasterBatchOutcome.CapacityReached ->
							"background-prefetch-capacity-reached"
						else -> "background-prefetch-failed"
					},
					detail = "session=${submission.sessionId} outcome=$outcome " +
						"chapter=${submission.chapter.identity.chapterIndex} " +
						"generation=${prefetch.generation}"
				)
			}
		)
		if (!started && backgroundBatchSubmission == submission) {
			backgroundBatchSubmission = null
			emitPrefetchDiagnostic(
				submission,
				ReaderPagePrefetchDiagnosticState.Failed
			)
			adjacentChapterPrefetchCoordinator.onBatchFinished(submission, haltRun = true)
		}
	}

	private fun isBackgroundPrefetchActive(
		submission: ReaderPageAdjacentChapterPrefetchSubmission,
		prefetch: ReaderPageRasterBackgroundPrefetch
	): Boolean =
		!destroyed &&
			!prewarmInProgress &&
			activeRasterRepairPageIndex == null &&
			rasterRepairCallbacks.isEmpty() &&
			prefetch === durableBackgroundPrefetch &&
			currentRasterProfileEpoch == submission.key.rasterProfileEpoch &&
			prefetch.generation == submission.key.rasterEpoch &&
			prefetch.generation == bundleSource.currentGeneration() &&
			isPreparationGenerationCurrent(prefetch.preparationGeneration) &&
			prefetch.webView.isAttachedToWindow &&
			adjacentChapterPrefetchCoordinator.isActive(submission)

	private fun showBackgroundPrefetchShield(
		snapshot: ReaderPageSlideSnapshot,
		submission: ReaderPageAdjacentChapterPrefetchSubmission,
		onPresented: (Boolean) -> Unit
	) {
		if (
			backgroundBatchSubmission != submission ||
			!adjacentChapterPrefetchCoordinator.isActive(submission)
		) {
			onPresented(false)
			return
		}

		val currentShield = backgroundPrefetchShield
		val currentSnapshot = backgroundPrefetchShieldSnapshot
		val sameVisualSurface = currentShield != null &&
			currentSnapshot != null &&
			currentSnapshot.key == snapshot.key &&
			currentSnapshot.surfaceRectInWindow == snapshot.surfaceRectInWindow &&
			!currentSnapshot.bitmap.isRecycled
		if (sameVisualSurface) {
			backgroundPrefetchShieldSessionId = submission.sessionId
			currentShield.present(
				bitmap = snapshot.bitmap,
				surfaceRectInWindow = snapshot.surfaceRectInWindow,
				preserveCurrentPresentation = shouldPreserveCurrentPresentation()
			) { presented ->
				onPresented(
					presented &&
						backgroundPrefetchShield === currentShield &&
						backgroundPrefetchShieldSessionId == submission.sessionId &&
						adjacentChapterPrefetchCoordinator.isActive(submission)
				)
			}
			return
		}

		snapshot.retain()
		val shield = currentShield ?: ReaderPageStaticWindowShield(host)

		backgroundPrefetchShield = shield
		backgroundPrefetchShieldSnapshot = snapshot
		backgroundPrefetchShieldSessionId = submission.sessionId
		currentSnapshot?.release()
		shield.present(
			bitmap = snapshot.bitmap,
			surfaceRectInWindow = snapshot.surfaceRectInWindow,
			preserveCurrentPresentation = shouldPreserveCurrentPresentation()
		) { presented ->
			onPresented(
				presented &&
					backgroundPrefetchShield === shield &&
					backgroundPrefetchShieldSessionId == submission.sessionId &&
					adjacentChapterPrefetchCoordinator.isActive(submission)
			)
		}
	}

	private fun removeBackgroundPrefetchShield(sessionId: Long? = null) {
		if (
			sessionId != null &&
			backgroundPrefetchShieldSessionId != sessionId
		) return
		val shield = backgroundPrefetchShield
		val snapshot = backgroundPrefetchShieldSnapshot
		val removedSession = backgroundPrefetchShieldSessionId
		backgroundPrefetchShield = null
		backgroundPrefetchShieldSnapshot = null
		backgroundPrefetchShieldSessionId = null
		if (
			sessionId == null ||
			timedOutBackgroundPrefetchShieldSessionId == removedSession
		) {
			timedOutBackgroundPrefetchShieldSessionId = null
		}
		shield?.dismiss()
		snapshot?.release()
	}

	private fun cancelBackgroundPrefetchSubmission(
		submission: ReaderPageAdjacentChapterPrefetchSubmission
	) {
		emitPrefetchDiagnostic(
			submission,
			ReaderPagePrefetchDiagnosticState.Cancelled
		)
		if (deferredBackgroundPrefetchStart?.submission == submission) {
			deferredBackgroundPrefetchStart = null
		}
		val batchStarted = backgroundBatchSubmission == submission
		if (batchStarted) {
			backgroundBatchSubmission = null
			passiveRasterPreparationPortProvider()?.cancel()
		}
		logLoadingEvent(
			event = "background-prefetch-failed",
			detail = "session=${submission.sessionId} reason=cancelled:eligibility-changed " +
				"chapter=${submission.chapter.identity.chapterIndex} " +
				"generation=${submission.key.rasterEpoch} started=$batchStarted"
		)
	}

	private fun cancelBackgroundPrefetch(reason: String) {
		candidateBackgroundPrefetch = null
		durableBackgroundPrefetch = null
		adjacentChapterPrefetchCoordinator.clear()
		rasterBackgroundBatchController.resetRetryState()
		clearBackgroundPrefetchWebView()
		logLoadingEvent(
			event = "background-prefetch-cancelled",
			detail = "reason=$reason generation=${bundleSource.currentGeneration()}"
		)
	}

	private fun logPrewarmBoundary(event: String, detail: String? = null) {
		val trace = buildString {
			append(event)
			if (!detail.isNullOrBlank()) {
				append(' ')
				append(detail)
			}
		}
		if (lastPrewarmBoundary == trace) return
		lastPrewarmBoundary = trace
		Logger.i(
			ReaderPageRasterPreparationControllerTag,
			"Page raster passive prewarm $trace"
		)
	}

	private fun deferPrewarmForWebViewDetach() {
		if (!prewarmInProgress) return
		rasterCacheInitializationJobs.toList().forEach { job -> job.cancel() }
		finishPrewarm(
			ReaderPageRasterBatchOutcome.Deferred(
				stage = "batch-detached",
				pageIndex = currentVisualPageIndex,
				reason = "webview-detached"
			)
		)
		passiveRasterPreparationPortProvider()?.cancel()
	}

	private fun cancelPrewarm(reason: String) {
		rasterCacheInitializationJobs.toList().forEach { job -> job.cancel() }
		prewarmSession += 1
		val preparationDiagnostic =
			activePrewarmDiagnostic ?: deferredPrewarmDiagnostic
		activePrewarmDiagnostic = null
		deferredPrewarmDiagnostic = null
		preparationDiagnostic?.let { operation ->
			diagnostics?.preparation(
				operation,
				ReaderPagePreparationDiagnosticState.Cancelled
			)
		}
		val wasInProgress = prewarmInProgress
		val cancelledSession = prewarmSession - 1
		prewarmInProgress = false
		prewarmRetryAttempt = null
		pendingPrewarmRetryCount = 0
		deferredPrewarmSessionId?.let(deferredRetryCoordinator::cancel)
		deferredPrewarmSessionId = null
		rasterPreparationCompleted = 0
		rasterPreparationRequired = 0
		rasterInteractiveCompleted = 0
		rasterInteractiveRequired = 0
		activePreparationPageNumber = null
		passivePrewarmDeferral = null
		if (wasInProgress) {
			passiveRasterPreparationPortProvider()?.cancel()
		}
		removePreparationShield(
			reason = "session-cancelled:$reason",
			expectedSession = cancelledSession
		)
		logLoadingEvent(
			event = "session-cancelled",
			detail = "session=$cancelledSession reason=$reason wasInProgress=$wasInProgress " +
				"visual=$currentVisualPageIndex generation=${bundleSource.currentGeneration()}"
		)
		if (!destroyed) {
			publishPreparationState(
				if (hasPreparedBefore) ReaderPagePreparationPhase.Ready
				else ReaderPagePreparationPhase.Idle
			)
		}
	}

	private fun reusePreparationShield(
		snapshot: ReaderPageSlideSnapshot,
		session: Long,
		batchLabel: String,
		onPresented: (Boolean) -> Unit
	) {
		val currentShield = preparationShield
		val currentSnapshot = preparationShieldSnapshot
		val sameVisualSurface = currentShield != null &&
			currentSnapshot != null &&
			currentSnapshot.key == snapshot.key &&
			currentSnapshot.surfaceRectInWindow == snapshot.surfaceRectInWindow &&
			!currentSnapshot.bitmap.isRecycled
		if (sameVisualSurface) {
			preparationShieldSession = session
			preparationShieldBatchLabel = batchLabel
			logLoadingEvent(
				event = "shield-reused",
				detail = shieldDetail(snapshot, session, batchLabel)
			)
			currentShield.present(
				bitmap = snapshot.bitmap,
				surfaceRectInWindow = snapshot.surfaceRectInWindow,
				preserveCurrentPresentation = shouldPreserveCurrentPresentation()
			) { presented ->
				onPresented(
					completePreparationShieldPresentation(
						presented = presented,
						shield = currentShield,
						session = session,
						batchLabel = batchLabel
					)
				)
			}
			return
		}

		snapshot.retain()
		val shield = currentShield ?: ReaderPageStaticWindowShield(host)

		preparationShieldSnapshot = snapshot
		preparationShield = shield
		preparationShieldSession = session
		preparationShieldBatchLabel = batchLabel
		currentSnapshot?.release()
		logLoadingEvent(
			event = if (currentShield == null) "shield-attached" else "shield-updated",
			detail = shieldDetail(snapshot, session, batchLabel)
		)
		shield.present(
			bitmap = snapshot.bitmap,
			surfaceRectInWindow = snapshot.surfaceRectInWindow,
			preserveCurrentPresentation = shouldPreserveCurrentPresentation()
		) { presented ->
			onPresented(
				completePreparationShieldPresentation(
					presented = presented,
					shield = shield,
					session = session,
					batchLabel = batchLabel
				)
			)
		}
	}

	private fun completePreparationShieldPresentation(
		presented: Boolean,
		shield: ReaderPageStaticWindowShield,
		session: Long,
		batchLabel: String
	): Boolean {
		val effectivePresentation = presented &&
			preparationShield === shield &&
			preparationShieldSession == session &&
			preparationShieldBatchLabel == batchLabel
		if (!effectivePresentation) return false
		timedOutPreparationShieldSession = null
		val timedOutBackgroundSession = timedOutBackgroundPrefetchShieldSessionId
		if (timedOutBackgroundSession != null) {
			removeBackgroundPrefetchShield(timedOutBackgroundSession)
		}
		return true
	}

	private fun removePreparationShield(
		reason: String,
		expectedSession: Long? = null
	) {
		if (
			expectedSession != null &&
			preparationShieldSession != expectedSession
		) return
		val shield = preparationShield
		val snapshot = preparationShieldSnapshot
		val session = preparationShieldSession
		val batchLabel = preparationShieldBatchLabel
		preparationShield = null
		preparationShieldSnapshot = null
		preparationShieldSession = null
		preparationShieldBatchLabel = null
		timedOutPreparationShieldSession = null
		if (shield != null) {
			shield.dismiss()
			logLoadingEvent(
				event = "shield-removed",
				detail = "reason=$reason session=${session ?: "none"} " +
					"batch=${batchLabel ?: "none"} page=${snapshot?.key?.visualPageIndex ?: "none"}"
			)
		}
		snapshot?.release()
	}

	private fun shieldDetail(
		snapshot: ReaderPageSlideSnapshot,
		session: Long,
		batchLabel: String
	): String = buildString {
		append("session=$session batch=$batchLabel page=${snapshot.key.visualPageIndex}")
		append(" kind=${snapshot.key.kind}")
		append(" bitmap=${snapshot.bitmap.width}x${snapshot.bitmap.height}")
		append(" rect=${snapshot.surfaceRectInWindow.flattenToString()}")
		append(" bitmapIdentity=${System.identityHashCode(snapshot.bitmap)}")
	}

	private fun logLoadingEvent(event: String, detail: String) {
		Logger.i(
			ReaderPageRasterPreparationControllerTag,
			"Ebook loading event=$event $detail"
		)
	}
}

/** The viewport's orientation; a single-column landscape page is still a landscape layout. */
private val ReaderPageRasterBackgroundPrefetch.preparationOrientation: ReaderPreparationOrientation
	get() = ReaderPreparationOrientation.forAspectRatio(
		webView.width.takeIf { it > 0 && webView.height > 0 }?.let { it.toDouble() / webView.height }
	) ?: when (kind) {
		ReaderPageTurnTransitionKind.LandscapeSpreadSlide -> ReaderPreparationOrientation.Landscape
		ReaderPageTurnTransitionKind.PortraitSlide -> ReaderPreparationOrientation.Portrait
	}
