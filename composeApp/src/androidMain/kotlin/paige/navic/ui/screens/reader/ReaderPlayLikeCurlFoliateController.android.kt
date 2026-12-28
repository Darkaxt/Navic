package paige.navic.ui.screens.reader

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import karacken.curl.DeckRejectionReason
import karacken.curl.DeckReleaseReason
import karacken.curl.GestureRejectionReason
import karacken.curl.PageChange
import karacken.curl.PageDeck
import karacken.curl.PageImage
import karacken.curl.PageLeafRole
import karacken.curl.PageMaterial
import karacken.curl.PageOverlayImage
import karacken.curl.PageOverlayUpdateResult
import karacken.curl.PageSurfaceDeckSubmissionResult
import karacken.curl.PageSurfaceDisposalResult
import karacken.curl.PageSurfaceDisposalStage
import karacken.curl.PageSurfaceListener
import karacken.curl.PageSurfaceOwnershipResult
import karacken.curl.PageSurfaceView
import karacken.curl.ReadingDirection
import karacken.curl.RenderCapabilities
import karacken.curl.RenderFailure
import karacken.curl.RenderFailureReason
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import paige.navic.reader.ReaderWordSyncFlowClock
import paige.navic.reader.DefaultReaderWhispersyncHighlightColorArgb
import paige.navic.reader.ReaderPageBitmapQuality
import paige.navic.reader.ReaderPageInteractionState
import paige.navic.reader.ReaderPageLifecycleCancellationReason
import paige.navic.reader.ReaderPageMaximumProtectedRasterEntriesPerLease
import paige.navic.reader.ReaderPageNewPointerDecision
import paige.navic.reader.ReaderPageOperationPolicy
import paige.navic.reader.ReaderPagePreparationPhase
import paige.navic.reader.ReaderPagePreparationState
import paige.navic.reader.readerPagePreparationIsBackground
import paige.navic.reader.ReaderPageGestureTerminalOutcome
import paige.navic.reader.ReaderPageReadinessState
import paige.navic.reader.ReaderPageRelocationDrain
import paige.navic.reader.ReaderPageRelocationQueue
import paige.navic.reader.ReaderPageRelocationRequest
import paige.navic.reader.ReaderPageRendererReadinessState
import paige.navic.reader.ReaderPageTurnSettlementAck
import paige.navic.reader.ReaderTextureDeckState
import paige.navic.reader.ReaderWebRuntime
import paige.navic.reader.ReaderWhispersyncAnchorReceipt
import paige.navic.reader.ReaderWhispersyncHighlightPaint
import paige.navic.reader.ReaderWhispersyncPageLocalRect
import paige.navic.reader.ReaderPageCurlTurnPhase
import paige.navic.reader.ReaderPageTurnDirection
import paige.navic.reader.ReaderPageTurnPageRole
import paige.navic.reader.normalizeReaderPageBitmapQuality
import paige.navic.reader.readerPageOperationPolicy
import paige.navic.util.core.Logger

private const val ReaderPlayLikeCurlFoliateControllerTag = "ReaderPlayLikeCurlFoliate"
private const val ReaderPageLiveHandoffCrossfadeMillis = 200L
private const val ReaderPageRelocationVisualHandoffTimeoutMillis = 5_000L
private const val ReaderPageRelocationBrowseIdleMillis = 800L
private const val PassiveManifestAuthorityRecoveryTimeoutMillis = 10_000L
private const val MAX_RASTER_ADAPTER_OWNERS = 2

internal fun readerRenderFailureOwnsCurrentPresentation(
	generationId: Long,
	activeGenerationId: Long?,
	pendingGenerationId: Long?,
	reason: RenderFailureReason,
	isRecoverable: Boolean
): Boolean =
	(reason == RenderFailureReason.CONTEXT && !isRecoverable) ||
		generationId == activeGenerationId ||
		generationId == pendingGenerationId

private data class ReaderWhispersyncOverlayPublication(
	val proof: ReaderWhispersyncNativePresentationProof,
	val pageLocalRects: List<ReaderWhispersyncPageLocalRect>,
	val highlight: ReaderWhispersyncHighlightPaint
)

private data class FailedLivePresentationGeneration(
	val rasterGeneration: Long,
	val textureGeneration: Long,
	val gestureId: Long
) {
	constructor(request: ReaderPageRelocationRequest) : this(
		request.rasterGeneration,
		request.textureGeneration,
		request.gestureId
	)

	fun matches(request: ReaderPageRelocationRequest): Boolean =
		rasterGeneration == request.rasterGeneration &&
			textureGeneration == request.textureGeneration
}

internal fun readerPageLivePresentationInteractionState(
	hasFailedLivePresentation: Boolean,
	proposed: ReaderPageInteractionState
): ReaderPageInteractionState = if (hasFailedLivePresentation) {
	ReaderPageInteractionState.Failed
} else {
	proposed
}

internal fun readerPageLivePresentationAvailable(
	hasFailedLivePresentation: Boolean,
	otherwiseAvailable: Boolean
): Boolean = !hasFailedLivePresentation && otherwiseAvailable

internal fun readerPlayLikeCurlTurnAdmissionAvailable(
	relocationQueue: ReaderPageRelocationQueue,
	otherwiseAvailable: Boolean
): Boolean = otherwiseAvailable && !relocationQueue.hasInFlightHead()

/**
 * A recovered Active deck replaces activeDeckGenerationId, which the in-flight head's visual
 * handoff is fenced on; replacing it mid-handoff invalidated the turn and reset the reader to the
 * preparation cover mid-chapter. While the head is bound to the current prepared active deck it
 * can complete on it, so recovery waits for the handoff to drain. A head bound to a lost or
 * unprepared deck still needs the replacement to rebind, so it never defers. A head still waiting
 * for browsing to stop is bound the same way, so it defers too.
 */
internal fun readerRecoveredDeckDefersForInFlightRelocation(
	relocationQueue: ReaderPageRelocationQueue,
	activeDeckGenerationId: Long?,
	hasPreparedActiveDeck: Boolean
): Boolean = hasPreparedActiveDeck &&
	relocationQueue.head() != null &&
	relocationQueue.head()?.textureGeneration == activeDeckGenerationId

/**
 * A swipe that begins while the previous relocation is still in flight is not
 * dropped: its logical direction is resolved on release and the turn replays
 * once the in-flight head settles (#44).
 */
internal const val ReaderDeferredSwipeQueueLimit = 3

/**
 * A queued swipe is meant for a fast burst behind a page that is landing. When the queue makes no
 * progress for this long (slow preparation, repair, refill), the swipe is stale: it is dropped
 * instead of replaying seconds later together with the others.
 */
internal const val ReaderDeferredSwipeMaxStallMillis = 1200L

internal fun readerDeferredSwipeStale(releasedAtMillis: Long, lastProgressMillis: Long, nowMillis: Long): Boolean =
	nowMillis - maxOf(releasedAtMillis, lastProgressMillis) > ReaderDeferredSwipeMaxStallMillis

internal fun readerDeferredSwipePageChange(
	deltaX: Float,
	minimumDistance: Float,
	rightToLeft: Boolean
): PageChange? = when {
	kotlin.math.abs(deltaX) < minimumDistance -> null
	(deltaX < 0f) != rightToLeft -> PageChange.NEXT
	else -> PageChange.PREVIOUS
}

internal fun readerTerminalContentFailureRecoveryStillCurrent(
	destroyed: Boolean,
	failedGenerationMatches: Boolean,
	currentOrdinal: Int,
	destinationOrdinal: Int,
	hasNewerSurfacePresentationOwner: Boolean
): Boolean =
	!destroyed &&
		failedGenerationMatches &&
		currentOrdinal == destinationOrdinal &&
		!hasNewerSurfacePresentationOwner

internal fun readerCancelledGestureCanReleaseTerminalContentFailure(
	failedGestureId: Long?,
	cancelledGestureId: Long,
	currentOrdinal: Int,
	settledOrdinal: Int,
	presentedSurfaceGestureId: Long?
): Boolean =
	failedGestureId != null &&
		cancelledGestureId > failedGestureId &&
		currentOrdinal == settledOrdinal &&
		presentedSurfaceGestureId == cancelledGestureId

internal class ReaderPageLivePresentationRecoveryRequest {
	var pending: Boolean = false
		private set

	fun request() {
		pending = true
	}

	fun shouldForcePreparation(phase: ReaderPagePreparationPhase): Boolean =
		pending && phase == ReaderPagePreparationPhase.Ready

	fun claimPreparation(): Boolean {
		if (!pending) return false
		pending = false
		return true
	}

	fun clear() {
		pending = false
	}
}

internal data class ReaderPlayLikeCurlControllerOwnershipMetrics(
	val rasterResidency: ReaderPlayLikeCurlRasterResidencyMetrics,
	val pendingVisualCallbacks: Int,
	val pendingVisualCallbackLimit: Int,
	val relocation: paige.navic.reader.ReaderPageRelocationOwnershipSnapshot
)

internal enum class ReaderDeckSubmissionRole {
	Active,
	Pending
}

internal fun readerRecoveredDeckCancellationRoleMatches(
	expectedRole: ReaderDeckSubmissionRole,
	currentRole: ReaderDeckSubmissionRole
): Boolean = expectedRole == currentRole ||
	(expectedRole == ReaderDeckSubmissionRole.Pending &&
		currentRole == ReaderDeckSubmissionRole.Active)

internal fun recoverRejectedReaderSettlement(
	sourceOrdinal: Int,
	promotedGeneration: Long,
	rendererEnabled: Boolean,
	restoreSourceOrdinal: (Int) -> Unit,
	invalidateRenderer: (String) -> Unit,
	requestPrewarm: () -> Unit
) {
	require(sourceOrdinal >= 0)
	require(promotedGeneration >= 0L)
	restoreSourceOrdinal(sourceOrdinal)
	invalidateRenderer("settlement-terminal-rejected:$promotedGeneration")
	if (rendererEnabled) requestPrewarm()
}

internal data class ReaderPlayLikeCurlRasterRepairRecipient(
	val fence: ReaderPlayLikeCurlRasterRepairFence,
	val attempt: Int = 0,
	val qaFaultCorrelation: ReaderPageQaFaultCorrelation? = null
)

internal class ReaderPlayLikeCurlRasterRepairRegistry {
	private data class Operation(
		val token: Long,
		val recipients: MutableList<ReaderPlayLikeCurlRasterRepairRecipient>
	)

	private val operations = mutableMapOf<
		Pair<ReaderPlayLikeCurlRasterProfile, Int>,
		Operation
	>()
	private var nextOperationToken = 0L

	fun register(
		profile: ReaderPlayLikeCurlRasterProfile,
		sourcePageIndex: Int,
		recipient: ReaderPlayLikeCurlRasterRepairRecipient
	): Long? {
		val key = profile to sourcePageIndex
		val existing = operations[key]
		if (existing != null) {
			if (recipient !in existing.recipients) existing.recipients += recipient
			return null
		}
		val token = Math.incrementExact(nextOperationToken)
		nextOperationToken = token
		operations[key] = Operation(token, mutableListOf(recipient))
		return token
	}

	fun complete(
		profile: ReaderPlayLikeCurlRasterProfile,
		sourcePageIndex: Int,
		operationToken: Long
	): List<ReaderPlayLikeCurlRasterRepairRecipient>? {
		val key = profile to sourcePageIndex
		val operation = operations[key]?.takeIf { it.token == operationToken }
			?: return null
		operations.remove(key)
		return operation.recipients.toList()
	}

	fun isEmpty(): Boolean = operations.isEmpty()

	fun clear() {
		operations.clear()
	}
}

internal data class ReaderPlayLikeCurlRasterRepairFence(
	val profile: ReaderPlayLikeCurlRasterProfile,
	val destinationOrdinal: Int,
	val committedTurnVersion: Long,
	val protectedWindowVersion: Long,
	val protectedWindow: List<Int>
) {
	fun matches(
		profile: ReaderPlayLikeCurlRasterProfile?,
		destinationOrdinal: Int,
		committedTurnVersion: Long,
		protectedWindowVersion: Long,
		protectedWindow: List<Int>
	): Boolean =
		this.profile == profile &&
			this.destinationOrdinal == destinationOrdinal &&
			this.committedTurnVersion == committedTurnVersion &&
			this.protectedWindowVersion == protectedWindowVersion &&
			this.protectedWindow == protectedWindow
}

internal fun readerPlayLikeCurlRepairTargetMatches(
	repairedCenterOrdinal: Int,
	expectedSourceCenter: Int
): Boolean = repairedCenterOrdinal == expectedSourceCenter

internal sealed interface ReaderPageGestureTerminalDetail {
	data class RendererRejected(
		val generationId: Long,
		val reason: GestureRejectionReason
	) : ReaderPageGestureTerminalDetail

	data class RendererCancelled(val generationId: Long) : ReaderPageGestureTerminalDetail

	data class SettlementCompleted(
		val pageChange: PageChange,
		val ordinal: Int
	) : ReaderPageGestureTerminalDetail

	data class SettlementCancelled(val generationId: Long) : ReaderPageGestureTerminalDetail

	data class TouchRejected(val actionMasked: Int) : ReaderPageGestureTerminalDetail

	data class TapTurnUnavailable(val pageChange: PageChange) : ReaderPageGestureTerminalDetail

	data class RelocationCapacityUnavailable(
		val occupied: Int,
		val capacity: Int
	) : ReaderPageGestureTerminalDetail

	data class RelocationReservationProtocolFailure(
		val gestureId: Long
	) : ReaderPageGestureTerminalDetail

	data class TouchProtocolFailure(val actionMasked: Int) : ReaderPageGestureTerminalDetail

	data class TapTurnProtocolFailure(val pageChange: PageChange) : ReaderPageGestureTerminalDetail

	data class RelocationGenerationOrSessionDrift(
		val gestureId: Long
	) : ReaderPageGestureTerminalDetail

	data object ControllerCancelled : ReaderPageGestureTerminalDetail

	data class RenderFailed(
		val generationId: Long,
		val reason: RenderFailureReason
	) : ReaderPageGestureTerminalDetail

	data object RecoveryFailed : ReaderPageGestureTerminalDetail
}

internal sealed interface ReaderPageTurnStartResult {
	data object Settling : ReaderPageTurnStartResult

	data class TerminalPublished(
		val outcome: ReaderPageGestureTerminalOutcome,
		val detail: ReaderPageGestureTerminalDetail
	) : ReaderPageTurnStartResult
}

internal sealed interface ReaderPageCurlDispatchResult {
	data object Accepted : ReaderPageCurlDispatchResult
	data object TerminalPublished : ReaderPageCurlDispatchResult
}

internal sealed interface ReaderPageTapDispatchResult {
	data object Settling : ReaderPageTapDispatchResult
	data object TerminalPublished : ReaderPageTapDispatchResult

	data class CompleteInHost(
		val outcome: ReaderPageGestureTerminalOutcome
	) : ReaderPageTapDispatchResult
}

internal sealed interface ReaderPageRelocationExactDispatchResult {
	data object Dispatched : ReaderPageRelocationExactDispatchResult

	data class Rejected(
		val reason: ReaderPageRelocationDiagnosticRejectionReason
	) : ReaderPageRelocationExactDispatchResult {
		init {
			require(reason != ReaderPageRelocationDiagnosticRejectionReason.None)
		}
	}
}

internal class ReaderPageRelocationLiveDispatchCoordinator(
	private val foregroundWebViewOwnership: ReaderForegroundWebViewOwnership,
	private val isDispatchCurrent: (ReaderPageRelocationRequest) -> Boolean,
	private val dispatchExact: (
		ReaderPageRelocationRequest,
		ReaderForegroundWebViewMutationGeneration
	) -> ReaderPageRelocationExactDispatchResult,
	private val onRejected: (
		ReaderPageRelocationRequest,
		ReaderPageRelocationDiagnosticRejectionReason
	) -> Unit
) {
	private data class Entry(
		val request: ReaderPageRelocationRequest,
		val claim: ReaderForegroundWebViewLiveClaim
	)

	private val claims = linkedMapOf<String, Entry>()
	private val mutationGenerations =
		linkedMapOf<String, ReaderForegroundWebViewMutationGeneration>()
	private val pendingReadiness = mutableSetOf<String>()

	fun transfer(
		request: ReaderPageRelocationRequest,
		claim: ReaderForegroundWebViewLiveClaim
	): Boolean {
		if (claim.gestureId != request.gestureId) return false
		val token = request.token.value
		if (token in claims || token in mutationGenerations || token in pendingReadiness) {
			return false
		}
		claims[token] = Entry(request, claim)
		return true
	}

	fun dispatch(request: ReaderPageRelocationRequest): Boolean {
		val token = request.token.value
		val entry = claims[token]
		if (entry?.request != request) {
			if (isDispatchCurrent(request)) {
				onRejected(
					request,
					ReaderPageRelocationDiagnosticRejectionReason.OwnershipUnavailable
				)
			}
			return false
		}
		if (
			token in pendingReadiness ||
			token in mutationGenerations ||
			!isDispatchCurrent(request)
		) {
			return false
		}
		pendingReadiness += token
		try {
			foregroundWebViewOwnership.whenLiveReady(entry.claim) { readiness ->
				onReadiness(request, entry.claim, readiness)
			}
		} catch (_: Throwable) {
			pendingReadiness.remove(token)
			fail(
				request,
				ReaderPageRelocationDiagnosticRejectionReason.OwnershipInvalidated
			)
		}
		return true
	}

	private fun onReadiness(
		request: ReaderPageRelocationRequest,
		claim: ReaderForegroundWebViewLiveClaim,
		readiness: ReaderForegroundWebViewLiveReadiness
	) {
		val token = request.token.value
		if (!pendingReadiness.remove(token)) return
		if (claims[token] != Entry(request, claim) || !isDispatchCurrent(request)) return
		when (readiness) {
			ReaderForegroundWebViewLiveReadiness.Ready -> dispatchReady(request, claim)
			is ReaderForegroundWebViewLiveReadiness.Failed,
			ReaderForegroundWebViewLiveReadiness.Invalidated -> fail(
				request,
				ReaderPageRelocationDiagnosticRejectionReason.OwnershipInvalidated
			)
		}
	}

	private fun dispatchReady(
		request: ReaderPageRelocationRequest,
		claim: ReaderForegroundWebViewLiveClaim
	) {
		val token = request.token.value
		if (claims[token] != Entry(request, claim) || !isDispatchCurrent(request)) return
		val generation = foregroundWebViewOwnership.beginLiveMutation(claim)
		if (generation == null) {
			fail(
				request,
				ReaderPageRelocationDiagnosticRejectionReason.OwnershipInvalidated
			)
			return
		}
		if (
			claims[token] != Entry(request, claim) ||
			!isDispatchCurrent(request) ||
			token in mutationGenerations
		) {
			return
		}
		mutationGenerations[token] = generation
		if (!foregroundWebViewOwnership.isCurrent(claim, generation)) {
			fail(
				request,
				ReaderPageRelocationDiagnosticRejectionReason.OwnershipInvalidated
			)
			return
		}
		val result = try {
			dispatchExact(request, generation)
		} catch (_: Throwable) {
			ReaderPageRelocationExactDispatchResult.Rejected(
				ReaderPageRelocationDiagnosticRejectionReason.JavascriptDispatchFailed
			)
		}
		if (result is ReaderPageRelocationExactDispatchResult.Rejected) {
			fail(request, result.reason)
		}
	}

	fun mutationGeneration(
		request: ReaderPageRelocationRequest
	): ReaderForegroundWebViewMutationGeneration? {
		val entry = claims[request.token.value]?.takeIf { it.request == request }
			?: return null
		val generation = mutationGenerations[request.token.value] ?: return null
		return generation.takeIf {
			foregroundWebViewOwnership.isCurrent(entry.claim, generation)
		}
	}

	fun isCurrent(
		request: ReaderPageRelocationRequest,
		generation: ReaderForegroundWebViewMutationGeneration
	): Boolean {
		val entry = claims[request.token.value]?.takeIf { it.request == request }
			?: return false
		return mutationGenerations[request.token.value] == generation &&
			foregroundWebViewOwnership.isCurrent(entry.claim, generation)
	}

	fun isCurrent(request: ReaderPageRelocationRequest): Boolean =
		mutationGeneration(request) != null

	fun replace(
		original: ReaderPageRelocationRequest,
		replacement: ReaderPageRelocationRequest
	): Boolean {
		if (
			original.token == replacement.token ||
			original.gestureId != replacement.gestureId ||
			original.sourceOrdinal != replacement.sourceOrdinal ||
			original.destinationOrdinal != replacement.destinationOrdinal ||
			original.logicalDirection != replacement.logicalDirection ||
			original.foliateSessionId != replacement.foliateSessionId ||
			!isCurrent(original)
		) {
			return false
		}
		val originalToken = original.token.value
		val replacementToken = replacement.token.value
		if (
			replacementToken in claims ||
			replacementToken in mutationGenerations ||
			replacementToken in pendingReadiness
		) {
			return false
		}
		val entry = claims.remove(originalToken)?.takeIf { it.request == original }
			?: return false
		mutationGenerations.remove(originalToken)
		pendingReadiness.remove(originalToken)
		claims[replacementToken] = Entry(replacement, entry.claim)
		return true
	}

	fun complete(request: ReaderPageRelocationRequest): Boolean {
		val entry = remove(request) ?: return false
		foregroundWebViewOwnership.releaseLive(entry.claim)
		return true
	}

	fun fail(
		request: ReaderPageRelocationRequest,
		reason: ReaderPageRelocationDiagnosticRejectionReason
	): Boolean {
		require(reason != ReaderPageRelocationDiagnosticRejectionReason.None)
		val entry = remove(request) ?: return false
		foregroundWebViewOwnership.releaseLive(entry.claim)
		if (isDispatchCurrent(request)) onRejected(request, reason)
		return true
	}

	private fun remove(request: ReaderPageRelocationRequest): Entry? {
		val token = request.token.value
		val entry = claims[token]?.takeIf { it.request == request } ?: return null
		claims.remove(token)
		mutationGenerations.remove(token)
		pendingReadiness.remove(token)
		return entry
	}

	fun releaseAll() {
		val ownedClaims = claims.values.map { it.claim }.distinct()
		claims.clear()
		mutationGenerations.clear()
		pendingReadiness.clear()
		ownedClaims.forEach(foregroundWebViewOwnership::releaseLive)
	}
}

internal class ReaderConfirmedDecklessPassiveAuthority {
	private data class Confirmation(
		val foliateSessionId: String,
		val visualPageOrdinal: Int,
		val rasterGeneration: Long,
		val liveTargetToken: String,
		val foregroundMutationGeneration: Long
	)

	private var confirmation: Confirmation? = null

	fun confirm(
		foliateSessionId: String,
		visualPageOrdinal: Int,
		rasterGeneration: Long,
		liveTargetToken: String,
		foregroundMutationGeneration: Long
	) {
		require(foliateSessionId.isNotBlank())
		require(visualPageOrdinal >= 0)
		require(rasterGeneration in 0L..ReaderPageTurnPresentationMaximumSafeInteger)
		require(liveTargetToken.isNotBlank())
		require(
			foregroundMutationGeneration in
				1L..ReaderPageTurnPresentationMaximumSafeInteger
		)
		confirmation = Confirmation(
			foliateSessionId = foliateSessionId,
			visualPageOrdinal = visualPageOrdinal,
			rasterGeneration = rasterGeneration,
			liveTargetToken = liveTargetToken,
			foregroundMutationGeneration = foregroundMutationGeneration
		)
	}

	fun isCurrent(
		foliateSessionId: String,
		visualPageOrdinal: Int,
		rasterGeneration: Long,
		attached: Boolean,
		foregroundMutationIsCurrent: (Long) -> Boolean
	): Boolean {
		val retained = confirmation ?: return false
		return attached &&
			retained.foliateSessionId == foliateSessionId &&
			retained.visualPageOrdinal == visualPageOrdinal &&
			retained.rasterGeneration == rasterGeneration &&
			retained.liveTargetToken.isNotBlank() &&
			foregroundMutationIsCurrent(
				retained.foregroundMutationGeneration
			)
	}

	fun clear() {
		confirmation = null
	}
}

/**
 * Draws the closed book (the native shell cover) for the curl endpoint before the first page:
 * [regionInWindow] of the shell-cover presentation, scaled into a new [width]x[height] bitmap.
 * Returns null when no cover is available, which keeps the background-only boundary filler.
 */
internal interface ReaderClosedBookPageRenderer {
	/** Changes whenever the drawn cover changes, retiring previously rendered leaves. */
	val revision: Long

	fun render(regionInWindow: android.graphics.Rect, width: Int, height: Int): Bitmap?
}

internal const val ReaderPlayLikeCurlClosedBookPagePrefix = "closed-book:"

// Escape hatch only: the shell cover normally replaces the closed book within a frame or two.
internal const val ReaderClosedBookCoverHandoffTimeoutMillis = 1_500L

/** A page's identity across decks: the same page of the same layout keeps it. */
internal fun readerPlayLikeCurlLogicalPageId(profile: ReaderPlayLikeCurlRasterProfile, ordinal: Int): String =
	"${profile.sourceIdentity}:${profile.orientation.name.lowercase()}:$ordinal"

internal fun readerPlayLikeCurlIsClosedBookPage(logicalPageId: String): Boolean =
	logicalPageId.startsWith(ReaderPlayLikeCurlClosedBookPagePrefix)

/**
 * Production bridge between Foliate's passive raster cache and the imported PlayLikeCurl surface.
 * Foliate remains the pagination authority; this controller owns only immutable raster leases,
 * deformation, and one exact visual-page settlement.
 */
internal class ReaderPlayLikeCurlFoliateController(
	private val host: ViewGroup,
	private val webViewProvider: () -> WebView?,
	private val foregroundWebViewOwnership: ReaderForegroundWebViewOwnership =
		ReaderForegroundWebViewOwnership(),
	private val bundleSource: ReaderPageTurnBundleSource,
	private val diagnostics: ReaderPageRuntimeDiagnostics? = null,
	private val qaFaultRegistry: ReaderPageQaFaultRegistry? = null,
	private val onRequestPrewarm: () -> Unit,
	private val onAttachRasterRepairQaFault: (
		Int,
		ReaderPageQaFaultCorrelation
	) -> Unit = { _, _ -> },
	private val onRequestRasterRepair:
		(Int, (ReaderPageRasterRepairResult) -> Unit) -> Unit,
	private val onGestureTerminal: (
		gestureId: Long,
		outcome: ReaderPageGestureTerminalOutcome,
		detail: ReaderPageGestureTerminalDetail
	) -> Boolean,
	private val onCanonicalLiveCommitIssued: () -> Boolean = { false },
	private val onCanonicalLiveCommitRecoveryFailed: (Long) -> Boolean = { false },
	private val onBoundaryTurn: (ReaderPageTurnDirection) -> Unit = {},
	private val onTurnPhase: (ReaderPageCurlTurnPhase) -> Unit = {},
	private val onRasterProfileEpochChanged: (Long?) -> Unit = {},
	private val onProtectedRasterSourcePageIndicesChanged: (Set<Int>) -> Unit = {},
	private val onPreparedActiveDeckChanged: (ReaderPagePreparedActiveDeck?) -> Unit = {},
	private val onPaginationReadinessChanged: (ReaderPagePaginationReadiness) -> Unit = {},
	private val onProfileBootstrapFailed: () -> Unit = {},
	private val onReadinessStateChange: (ReaderPageRendererReadinessState) -> Unit = {},
	private val onUnsafeLifecycleEvent: (ReaderPageHostLifecycleEvent) -> Unit = {},
	private val onViewerContentInputSuppressed: () -> Unit = {},
	private val onContentRejectedPage: (Int) -> Unit = {},
	private val hasStaticRasterShieldOwnership: () -> Boolean = { true },
	private val onOwnershipMutated: () -> Unit = {},
	private val onOwnershipAvailabilityEdge: () -> Unit = {},
	private val onOwnershipDiagnosticRequested: (ReaderPageOwnershipPhase) -> Unit = {}
) : ReaderPageTapTurnPort,
	ReaderPageDeckRecoveryHost,
	ReaderPageRendererOwnershipHost {
	private class PreparedPages(
		val profile: ReaderPlayLikeCurlRasterProfile,
		val deck: ReaderPlayLikeCurlRasterDeck<ReaderPlayLikeCurlRasterImage>,
		val centerOrdinal: Int
	) {
		val generations = mutableSetOf<Long>()
		var obsolete = false
	}

	private class PendingDecodedWorkingSetPrefetch(
		var gestureId: Long?,
		val sourceOrdinal: Int,
		val targetOrdinal: Int,
		val foliateSessionId: String,
		val profile: ReaderPlayLikeCurlRasterProfile,
		val expectedRequestGeneration: Long,
		val expectedCommittedTurnVersion: Long,
		val sourceProtectedWindowVersion: Long,
		val sourceProtectedWindow: List<Int>,
		val pageIndices: List<Int>
	) {
		var publicationAllowed = true
		var committed = false
		var transferredToRefill = false
		lateinit var publicationFence: ReaderPlayLikeCurlRasterPublicationFence
		lateinit var preparation:
			Deferred<ReaderPlayLikeCurlRasterDeck<ReaderPlayLikeCurlRasterImage>?>
	}

	private class InitialLivePresentationAuthorityRequest(
		val generationId: Long,
		val requiredDeckGenerationId: Long?,
		val pageIndex: Int,
		val foliateSessionId: String,
		val rasterGeneration: Long,
		val claim: ReaderForegroundWebViewLiveClaim
	) {
		var target: ReaderPageTurnPresentationTarget.Live? = null
		var confirmationPending = false
	}

	private data class BuiltRecoveredDeck(
		val pages: PreparedPages,
		val ordinal: Int,
		val deck: PageDeck<Bitmap>,
		val preparationGeneration: Long
	)

	private data class RetainedInlineHandoffSnapshot(
		val request: ReaderPageRelocationRequest,
		val snapshot: ReaderPageSlideSnapshot
	)

	private val inlineRasterShield = ReaderPageInlineRasterShield(
		host = host,
		onOwnershipMutated = onOwnershipMutated,
		onPresentationOwnershipStarted = onViewerContentInputSuppressed
	)
	val inlineRasterShieldView: View
		get() = inlineRasterShield.view

	val ownsInlineRasterShieldPresentation: Boolean
		get() = inlineRasterShield.ownsPresentation()

	val shouldSuppressViewerContentInput: Boolean
		get() =
			ownsInlineRasterShieldPresentation ||
				retainsRejectedSurfaceInputShield ||
				failedLivePresentationGeneration != null

	val surfaceView = PageSurfaceView(host.context).apply {
		holder.setFormat(PixelFormat.TRANSLUCENT)
		setZOrderMediaOverlay(true)
		setVisible(true)
		alpha = 0f
		visibility = View.VISIBLE
	}

	private val rasterResidencyBudget =
		ReaderPlayLikeCurlRasterResidencyBudget(
			residentEntryLimit =
				surfaceView.deckLeaseLimit *
					ReaderPageMaximumProtectedRasterEntriesPerLease,
			onCapacityAvailable = ::signalRasterCapacityAvailable
		)
	private val rasterJob = SupervisorJob()
	private val rasterScope = CoroutineScope(rasterJob + Dispatchers.Default)
	private val teardownJob = SupervisorJob()
	private val teardownScope = CoroutineScope(
		teardownJob + Dispatchers.Main.immediate
	)
	private val mainTerminalExecutor = ReaderMainTerminalActionExecutor(
		actionLimit = surfaceView.mainTerminalActionLimit,
		scope = teardownScope,
		onActionFailure = {
			if (!destroyed) {
				updateReadiness(
					interaction = ReaderPageInteractionState.Failed,
					reason = "main-terminal-action-failed"
				)
			}
		}
	)
	private val generationOwners = mutableMapOf<Long, PreparedPages>()
	private val generationRoles = mutableMapOf<Long, ReaderDeckSubmissionRole>()
	private val generationPreparationGenerations = mutableMapOf<Long, Long>()
	private val preparedDeckGenerations = mutableSetOf<Long>()
	private val deckDiagnosticTracker = diagnostics?.let(::ReaderPageDeckDiagnosticTracker)
	private val repairQaFaultCorrelations =
		mutableMapOf<Long, ReaderPageQaFaultCorrelation>()
	private val recoveredDeckGenerations = mutableSetOf<Long>()
	private val preparedPageSets = mutableSetOf<PreparedPages>()
	private val recoveredBuildOperations = mutableMapOf<
		Long,
		ReaderPageRecoveredDeckBuildOperation<
			ReaderPlayLikeCurlRasterDeck<ReaderPlayLikeCurlRasterImage>
		>
	>()
	private val builtRecoveredDecks = mutableMapOf<Long, BuiltRecoveredDeck>()
	private var rasterAdapter: ReaderPlayLikeCurlRasterAdapter<ReaderPlayLikeCurlRasterImage>? = null
	private val rasterAdapterOwners =
		ReaderPlayLikeCurlAdapterOwnerPool<
			ReaderPlayLikeCurlRasterAdapter<ReaderPlayLikeCurlRasterImage>
		>(ownerLimit = MAX_RASTER_ADAPTER_OWNERS)
	private val mainHandler = Handler(Looper.getMainLooper())
	private val browseIdleRelocationDispatch = Runnable { dispatchRelocationOnceBrowsingIdles() }
	// While set, host readiness kicks leave the queued relocation to the browse-idle timer.
	private var browseIdleRelocationPending = false
	private val relocationDispatchTimeout = ReaderPageRelocationDispatchTimeout(
		scheduler = object : ReaderPageRelocationDispatchTimeoutScheduler {
			override fun postDelayed(action: Runnable, delayMillis: Long): Boolean =
				mainHandler.postDelayed(action, delayMillis)

			override fun removeCallbacks(action: Runnable) {
				mainHandler.removeCallbacks(action)
			}
		},
		onTimeout = { request ->
			relocationLiveDispatchCoordinator.fail(
				request,
				ReaderPageRelocationDiagnosticRejectionReason.AcknowledgementTimeout
			)
		}
	)
	private val rasterCapacityRefreshPosted = AtomicBoolean(false)
	private val recoveredDeckSubmissionRetryPosted = AtomicBoolean(false)
	private var rasterRetirementFailure: Throwable? = null
	private var disposedRasterResidencyMetrics: ReaderPlayLikeCurlRasterResidencyMetrics? = null
	private var ownershipCapacityListener: (() -> Unit)? = null
	private var ownershipCapacityRunnable: Runnable? = null
	private var foliateRasterLoader: ReaderPlayLikeCurlFoliateRasterLoader? = null
	private var activePages: PreparedPages? = null
	// #75: the page a search/TOC jump landed on while its deck is rebuilt from stored pages.
	private var storedPageRelocationOrdinal: Int? = null
	private var requestedProfile: ReaderPlayLikeCurlRasterProfile? = null
	private var publishedRasterProfile: ReaderPlayLikeCurlRasterProfile? = null

	// Kept across profile resets: the preparation label still names pages while a profile rebuilds.
	private var lastProfileOrientation = ReaderPlayLikeCurlOrientation.Portrait

	/** Printed page number of a Foliate ordinal: a landscape ordinal is a two-page spread. */
	fun printedPageNumber(foliateOrdinal: Int): Int = readerPlayLikeCurlAnchorLeafOrdinal(
		orientation = lastProfileOrientation,
		foliateOrdinal = foliateOrdinal
	) + 1
	private var publishedRasterProfileEpoch: Long? = null
	private var nextRasterProfileEpoch = 1L
	private var publishedPaginationReadiness = ReaderPagePaginationReadiness.Loading
	private var capabilitiesAvailable = false
	private var enabled = false
	private var attached = false
	private var destroyed = false
	private var readinessState = ReaderPageRendererReadinessState()
	private var pageOperationPolicy = readerPageOperationPolicy(
		ReaderPageReadinessState(
			textureDeck = readinessState.textureDeck,
			interaction = readinessState.interaction
		)
	)
	private var hasPreparedDeckBefore = false
	private var bitmapQuality = ReaderPageBitmapQuality.Balanced
	private var snapshotKey = Int.MIN_VALUE
	private var currentOrdinal = 0
	private var currentWebViewOrdinal: Int? = null
	// Set when a newer turn abandoned the live catch-up: until the WebView reports its page again
	// the curl surface keeps showing the prepared page instead of exposing an unvalidated WebView.
	private var webViewPositionUnknownAfterYield = false
	private var authoritativeLocationReady = false
	private var currentFoliateSessionId: String? = null
	private var failedLivePresentationGeneration: FailedLivePresentationGeneration? = null
	private var retainsRejectedSurfaceInputShield = false
	private var retainedInlineHandoffSnapshot: RetainedInlineHandoffSnapshot? = null
	private val livePresentationRecoveryRequest =
		ReaderPageLivePresentationRecoveryRequest()
	// The deck load holding the recovery claim. While it is in flight a newer request must load
	// rather than call the deck current: superseding the claimed load would drop the only retry.
	private var livePresentationRecoveryLoadRequest: Long? = null
	private var foliateSessionRelocationPending = false
	private var explicitJumpRelocationPending = false
	private var hostResumed = false
	private var preparationPhase = ReaderPagePreparationPhase.Idle
	private var deckBuildFailureKey: Pair<ReaderPlayLikeCurlRasterProfile, Int>? = null
	private var deckBuildFailures = 0
	private var preparationGeneration = 0L
	private var failedPreparationGeneration: Long? = null
	private var activeDeckPreparationGeneration: Long? = null
	private var retryPreparationInProgress = false
	private var backgroundPreparationInProgress = false
	// The host is applying a reader-settings mutation: the live page is being re-laid out, so the
	// stored rasters belong to the previous layout and must not be built into a deck.
	private var hostLayoutMutationInFlight = false
	private var requestGeneration = 0L
	private var decodedRefillGeneration = 0L
	private var decodedRefillCenterOrdinal: Int? = null
	private var deferredDecodedRefillCenterOrdinal: Int? = null
	private var decodedWorkingSetPrefetch: PendingDecodedWorkingSetPrefetch? = null
	private var committedTurnVersion = 0L
	private var protectedWindowVersion = 0L
	private var currentProtectedWindow = emptyList<Int>()
	private val rasterRepairRequests = ReaderPlayLikeCurlRasterRepairRegistry()
	private val relocationQueue = ReaderPageRelocationQueue(
		onOwnershipMutated = {
			onOwnershipMutated()
			if (queuedDeferredSwipes.isNotEmpty()) {
				mainHandler.post { replayDeferredSwipeIfReady() }
			}
			scheduleRecoveredDeckSubmissionRetry()
		}
	)

	private class DeferredSwipe(val gestureId: Long, val downX: Float) {
		var pageChange: PageChange? = null
		var releasedAtMillis = 0L
	}

	/** When the deferred-swipe queue last replayed a swipe. */
	private var lastDeferredSwipeReplayMillis = 0L

	private var trackingDeferredSwipe: DeferredSwipe? = null
	private val queuedDeferredSwipes = ArrayDeque<DeferredSwipe>()
	private val deferredSwipeMinimumDistance =
		android.view.ViewConfiguration.get(host.context).scaledTouchSlop.toFloat()
	var pageTurnRightToLeft: Boolean = false
	private val relocationDiagnosticStarts = mutableMapOf<String, Long>()
	private val relocationQaFaultCorrelations =
		ReaderPageRelocationQaFaultCorrelationStore()
	private val handoffDiagnosticStarts = mutableMapOf<Long, Long>()
	private val handoffDiagnosticTargets = mutableMapOf<Long, Int>()
	private val staleHandoffDiagnosticStarts = mutableMapOf<Long, Long>()
	private val relocationGestureCoordinator =
		ReaderPageRelocationGestureCoordinator(
			queue = relocationQueue,
			foregroundWebViewOwnership = foregroundWebViewOwnership,
			onQueued = { request ->
				val startedAt = diagnostics?.now() ?: 0L
				relocationDiagnosticStarts[request.token.value] = startedAt
				emitRelocationDiagnostic(
					request,
					ReaderPageRelocationDiagnosticState.Queued
				)
			},
			onRejected = { request ->
				emitRelocationDiagnostic(
					request,
					ReaderPageRelocationDiagnosticState.Rejected,
					terminal = true,
					rejectionReason =
						ReaderPageRelocationDiagnosticRejectionReason.CommitPublicationFailed
				)
			}
		)
	private val relocationLiveDispatchCoordinator =
		ReaderPageRelocationLiveDispatchCoordinator(
			foregroundWebViewOwnership = foregroundWebViewOwnership,
			isDispatchCurrent = ::relocationDispatchIsCurrent,
			dispatchExact = ::dispatchExactVisualPage,
			onRejected = ::rejectDispatchedRelocation
		)
	private val relocationVisualHandoffCoordinator:
		ReaderPageRelocationVisualHandoffCoordinator =
		ReaderPageRelocationVisualHandoffCoordinator(
			queue = relocationQueue,
			host = ReaderWebViewVisualHandoffHostAdapter(
				webViewProvider = webViewProvider,
				qaFaultRegistry = qaFaultRegistry,
				onQaFaultApplied = { token, handoffAttemptId, correlation ->
					val attached = relocationVisualHandoffCoordinator.attachQaFault(
						relocationToken = token,
						handoffAttemptId = handoffAttemptId,
						correlation = correlation
					)
					if (attached) relocationQaFaultCorrelations[token] = correlation
					attached
				}
			),
			currentState = ::relocationVisualState,
			dispatch = ::dispatchRelocation,
			publishRecovery = ::publishRelocationVisualRecovery,
			finalizePresentation = ::finalizeHandoffPresentation,
			validateContent = ::validateLivePresentation,
			canRecover = { qaFaultRegistry?.isClosed() != true },
			timeoutMillis = ReaderPageRelocationVisualHandoffTimeoutMillis,
			contentValidationTimeoutMillis = 4_000L,
			onOwnershipMutated = onOwnershipMutated,
			attemptEventSink =
				ReaderWebViewVisualHandoffAttemptEventSink(::onHandoffAttemptEvent),
			onAwaiting = { request ->
				emitRelocationDiagnostic(
					request,
					ReaderPageRelocationDiagnosticState.AwaitingVisualHandoff
				)
			},
			onCompleted = { request ->
				completeRelocationVisualHandoff(request)
			},
			onRejectedContentReleased = ::releaseTerminalContentFailure,
			onReplaced = ::replaceRelocationDiagnosticIdentity
		)
	private var nextDeckGeneration = 1L
	private var activeGestureId: Long? = null

	/** Closed-book endpoint source; null keeps the background-only boundary filler. */
	var closedBookPageRenderer: ReaderClosedBookPageRenderer? = null

	// Rendered closed-book leaves keyed by cover revision and exact region. They never belong to a
	// prepared Foliate deck, so deck release never recycles them; replaced entries are left to GC.
	private val closedBookBitmaps = LinkedHashMap<String, Bitmap>()

	// Escape hatch: a deck the renderer rejects because of a closed-book leaf turns the endpoint
	// off for this reader and re-prepares with the plain boundary filler, so a bad cover render can
	// never strand the initial preparation.
	private var closedBookDisabled = false
	private val closedBookDeckGenerations = LinkedHashSet<Long>()
	private val settlementMutationFence = ReaderPageSettlementMutationFence()
	private val hostOwnedTerminalGestureIds = mutableSetOf<Long>()
	private var presentedFrameRequestId: Long? = null
	private var presentedFrameGestureId: Long? = null
	private var presentedSurfaceGestureId: Long? = null
	private var tapTurnGestureId: Long? = null
	private var tapTurnTerminalSink: ((
		ReaderPageGestureTerminalOutcome,
		ReaderPageGestureTerminalDetail
	) -> Boolean)? = null
	private var activeDeckGenerationId: Long? = null
	private var pendingDeckGenerationId: Long? = null
	private var pendingDeckOrdinal: Int? = null
	private var initialLivePresentationAuthority:
		InitialLivePresentationAuthorityRequest? = null
	private var passiveManifestAuthorityRecoveryToken: Long? = null
	private var passiveManifestAuthorityRecoveryTimeout: Runnable? = null
	private val confirmedDecklessPassiveAuthority =
		ReaderConfirmedDecklessPassiveAuthority()
	private var latestWhispersyncAnchorReceipt: ReaderWhispersyncAnchorReceipt? = null
	private var latestWhispersyncPresentationProof: ReaderWhispersyncNativePresentationProof? = null
	private var whispersyncHighlight = ReaderWhispersyncHighlightPaint(DefaultReaderWhispersyncHighlightColorArgb)
	private var whispersyncOverlayClearPending = false
	private var publishedWhispersyncOverlay: ReaderWhispersyncOverlayPublication? = null
	// The audio clock of the current WordSync word; the renderer sweeps that word's mask in.
	private var whispersyncFlowClock: ReaderWordSyncFlowClock? = null
	private var whispersyncFlowFrameScheduled = false
	private var sentWhispersyncFlow: Triple<Long, ReaderWhispersyncHighlightPaint, Float>? = null
	private val whispersyncFlowFrame = Choreographer.FrameCallback {
		whispersyncFlowFrameScheduled = false
		pushWhispersyncFlowHead(force = false)
		scheduleWhispersyncFlowFrameIfAnimating()
	}
	private var lastActivationTrace: String? = null
	private val persistentRefillCoordinator = ReaderPagePersistentRefillCoordinator(
		protectedWindowForCenter = { centerOrdinal ->
			requestedProfile?.preparedPageIndices(centerOrdinal).orEmpty()
		},
		publishProtectedWindow = ::publishProtectedWindow,
		isDecoded = ::isLogicalRasterDecoded,
		hydratePersistent = { logicalOrdinal, fence, isStillCurrent ->
			foliateRasterLoader?.hydratePersistent(logicalOrdinal) {
				isStillCurrent(fence)
			} == true
		},
		requestRepair = ::requestLogicalRasterRepair
	)
	private val submissionCallbackFence = ReaderPageDeckSubmissionCallbackFence()
	private val deckRecoveryCoordinator = ReaderPageDeckRecoveryCoordinator(
		host = this,
		onStateChanged = ::onDeckRecoveryStateChanged,
		onRepairCancelled = { operation ->
			diagnostics?.repair(
				operation,
				ReaderPageRepairDiagnosticState.Cancelled,
				qaFaultCorrelation = qaFaultCorrelationForRepair(operation)
			)
			repairQaFaultCorrelations.remove(operation.attempt)
		},
		onStateObserverFailure = { failure ->
			Logger.e(
				ReaderPlayLikeCurlFoliateControllerTag,
				"Deck recovery observer failed " +
					"failureClass=${failure::class.simpleName ?: "unknown"}"
			)
		}
	)

	init {
		surfaceView.registerMainTerminalExecutor(
			mainTerminalExecutor::execute
		)
		surfaceView.setPageSurfaceListener(object : PageSurfaceListener {
			override fun onCapabilitiesAvailable(capabilities: RenderCapabilities) {
				capabilitiesAvailable = true
				onOwnershipAvailabilityEdge()
				logActivationState(
					event = "capabilities-available",
					detail = "maxTextureSize=${capabilities.maxTextureSize}"
				)
				refreshPreparedDeck()
			}

			override fun onDeckPrepared(generationId: Long) {
				val preparationGeneration = generationPreparationGenerations[generationId] ?: return
				if (
					preparationGeneration !=
						this@ReaderPlayLikeCurlFoliateController.preparationGeneration ||
					preparationGeneration == failedPreparationGeneration
				) {
					releaseRendererOwnedGeneration(generationId)
					return
				}
				val role = generationRoles[generationId] ?: return
				preparedDeckGenerations += generationId
				if (generationId == activeDeckGenerationId) {
					activeDeckPreparationGeneration = preparationGeneration
					hasPreparedDeckBefore = true
					storedPageRelocationOrdinal = null
					updateReadiness(
						textureDeck = ReaderTextureDeckState.Ready,
						interaction = preparedInteractionState(),
						reason = "deck-prepared:$generationId"
					)
					publishPreparedActiveDeck()
					requestInitialLivePresentationAuthority(generationId)
					publishLatestWhispersyncOverlayIfIdle()
				} else if (
					generationId == pendingDeckGenerationId &&
					role == ReaderDeckSubmissionRole.Pending
				) {
					updateReadiness(
						pendingTextureDeck = ReaderTextureDeckState.Ready,
						reason = "pending-deck-prepared:$generationId"
					)
				}
				deckRecoveryCoordinator.onDeckPrepared(generationId)
				deckDiagnosticTracker?.prepared(
					generation = generationId,
					active = activeDeckGenerationId,
					pending = pendingDeckGenerationId
				)
				retryRelocationVisualHandoffForPreparedDeck(generationId)
				onOwnershipDiagnosticRequested(
					ReaderPageOwnershipPhase.PeakPreparation
				)
				logActivationState("deck-prepared", "generation=$generationId")
			}

			override fun onDeckRejected(generationId: Long, reason: DeckRejectionReason) {
				if (submissionCallbackFence.onDeckRejected(generationId, reason)) return
				val activeRejected = generationId == activeDeckGenerationId
				val pendingRejected = generationId == pendingDeckGenerationId
				if (activeRejected) storedPageRelocationOrdinal = null
				releaseGeneration(generationId)
				val recoveryRejected = deckRecoveryCoordinator.onDeckRejected(generationId, reason)
				if (!recoveryRejected) {
					when {
						activeRejected -> updateReadiness(
							textureDeck = ReaderTextureDeckState.Failed,
							interaction = ReaderPageInteractionState.Failed,
							reason = "deck-rejected:$generationId:$reason"
						)
						pendingRejected -> updateReadiness(
							pendingTextureDeck = ReaderTextureDeckState.Failed,
							reason = "pending-deck-rejected:$generationId:$reason"
						)
					}
				}
				Logger.w(
					ReaderPlayLikeCurlFoliateControllerTag,
					"PlayLikeCurl deck rejected generation=$generationId reason=$reason"
				)
			}

			override fun onDeckSubmissionCapacityAvailable() {
				deckRecoveryCoordinator.onDeckSubmissionCapacityAvailable()
			}

			override fun onPageOverlayUpdateCapacityAvailable(applied: Boolean) {
				if (applied) {
					if (publishedWhispersyncOverlay != null) {
						Logger.i(
							ReaderPlayLikeCurlFoliateControllerTag,
							"WordSync native overlay state=rendered reason=surface"
						)
					}
				} else {
					publishedWhispersyncOverlay = null
					Logger.w(
						ReaderPlayLikeCurlFoliateControllerTag,
						"PlayLikeCurl page overlay update rejected"
					)
					if (!whispersyncOverlayClearPending) return
				}
				publishLatestWhispersyncOverlayIfIdle()
			}

			override fun onPageOverlayStateInvalidated() {
				latestWhispersyncAnchorReceipt = null
				latestWhispersyncPresentationProof = null
				whispersyncOverlayClearPending = false
				publishedWhispersyncOverlay = null
			}

			override fun onDeckReleased(generationId: Long, reason: DeckReleaseReason) {
				releaseGeneration(generationId)
				deckRecoveryCoordinator.onDeckReleased(generationId)
			}

			override fun onGestureRejected(
				gestureId: Long,
				generationId: Long,
				reason: GestureRejectionReason,
				pageChange: PageChange
			) {
				val boundaryTurn = if (reason == GestureRejectionReason.BOUNDARY) {
					when (pageChange) {
						PageChange.PREVIOUS -> ReaderPageTurnDirection.Previous
						PageChange.NEXT -> ReaderPageTurnDirection.Next
						PageChange.NONE -> null
					}
				} else {
					null
				}
				val outcome = when (reason) {
					GestureRejectionReason.BOUNDARY ->
						ReaderPageGestureTerminalOutcome.RejectedBoundary
					GestureRejectionReason.SETTLEMENT_RUNNING ->
						ReaderPageGestureTerminalOutcome.RejectedSettling
					else ->
						ReaderPageGestureTerminalOutcome.RejectedRendererUnavailable
				}
				if (!finishGesture(
						gestureId,
						outcome,
						ReaderPageGestureTerminalDetail.RendererRejected(
							generationId,
							reason
						)
					)
				) {
					return
				}
				hideSurfaceAfterGesture(gestureId)
				boundaryTurn?.let(onBoundaryTurn)
			}

			override fun onGestureCancelled(gestureId: Long, generationId: Long) {
				if (!finishGesture(
						gestureId,
						ReaderPageGestureTerminalOutcome.CancelledByUser,
						ReaderPageGestureTerminalDetail.RendererCancelled(generationId)
					)
				) {
					return
				}
				hideSurfaceAfterGesture(gestureId)
			}

			override fun onSettlementStarted(
				gestureId: Long,
				generationId: Long,
				sourceLogicalPageId: String,
				targetLogicalPageId: String,
				pageChange: PageChange
			) {
				check(activeGestureId == gestureId) {
					"Settlement source does not own the active gesture"
				}
				settlementMutationFence.onSettlementStarted(
					gestureId = gestureId,
					sourceGenerationId = generationId
				)
				if (pageChange != PageChange.NONE) onTurnPhase(ReaderPageCurlTurnPhase.Settling)
				updateReadiness(
					textureDeck = ReaderTextureDeckState.Settling,
					interaction = ReaderPageInteractionState.Settling,
					reason = "settlement-started:$gestureId"
				)
				// The closed book is not a Foliate page: nothing is prepared or prefetched for it.
				val closedBookTurn = readerPlayLikeCurlIsClosedBookPage(targetLogicalPageId)
				val pages = activePages
				val targetOrdinal = pages?.takeUnless { closedBookTurn }?.let { prepared ->
					readerPlayLikeCurlSettlementTargetOrdinal(
						currentOrdinal = currentOrdinal,
						pageCount = prepared.profile.pageCount,
						pageChange = pageChange
					)
				}
				if (pages != null && targetOrdinal != null) {
					submitLibraryDeck(
						pages = pages,
						ordinal = targetOrdinal,
						role = ReaderDeckSubmissionRole.Pending
					)
					prefetchDecodedWorkingSet(gestureId, targetOrdinal)
				}
				Logger.i(
					ReaderPlayLikeCurlFoliateControllerTag,
					"PlayLikeCurl settlement started gestureId=$gestureId generation=$generationId " +
						"change=$pageChange"
				)
			}

			override fun onSettlementCompleted(
				gestureId: Long,
				generationId: Long,
				currentLogicalPageId: String,
				settledLeafOrdinal: Int,
				pageChange: PageChange
			) {
				// Curl pages carry leaf ordinals; landscape leaves resolve to their whole spread.
				val currentPageOrdinal = (generationOwners[generationId] ?: activePages)
					?.profile
					?.let { profile ->
						readerPlayLikeCurlFoliateOrdinal(profile.orientation, settledLeafOrdinal)
					}
					?: settledLeafOrdinal
				try {
					if (
						pageChange == PageChange.PREVIOUS &&
						readerPlayLikeCurlIsClosedBookPage(currentLogicalPageId)
					) {
						completeClosedBookSettlement(gestureId, generationId)
						return
					}
					if (pageChange == PageChange.NONE) {
						if (!finishGesture(
								gestureId,
								ReaderPageGestureTerminalOutcome.CancelledByUser,
								ReaderPageGestureTerminalDetail.SettlementCompleted(
									pageChange,
									currentPageOrdinal
								)
							)
						) {
							return
						}
						releaseTerminalContentFailureAfterCancelledGesture(
							cancelledGestureId = gestureId,
							settledOrdinal = currentPageOrdinal
						)
						discardPendingDeck("settlement-none")
						Logger.i(
							ReaderPlayLikeCurlFoliateControllerTag,
							"PlayLikeCurl settlement completed generation=$generationId " +
								"ordinal=$currentPageOrdinal change=$pageChange exactDispatch=false"
						)
						hideSurfaceAfterGesture(gestureId)
						updateReadiness(
							textureDeck = ReaderTextureDeckState.Ready,
							interaction = preparedInteractionState(),
							reason = "settlement-completed-none:$gestureId"
						)
						return
					}

					val rasterGeneration = bundleSource.currentGeneration()
					val profile = activePages?.profile
					if (activeGestureId != gestureId) return
					if (
						activeDeckGenerationId != generationId ||
						profile?.rasterGeneration != rasterGeneration
					) {
						val detail =
							ReaderPageGestureTerminalDetail.RelocationGenerationOrSessionDrift(
								gestureId
							)
						discardDecodedWorkingSetPrefetch("settlement-generation-drift", gestureId)
						publishGestureTerminal(
							gestureId,
							ReaderPageGestureTerminalOutcome.FailedRecovery,
							detail
						)
						check(
							relocationGestureCoordinator.finish(
								gestureId,
								ReaderPageGestureTerminalOutcome.FailedRecovery,
								detail
							)
						) { "Drift terminal lost its relocation reservation" }
						return
					}

					val sourceOrdinal = currentOrdinal
					val promotedGeneration = promotePendingDeck(currentPageOrdinal)
					if (promotedGeneration == null) {
						finishGesture(
							gestureId,
							ReaderPageGestureTerminalOutcome.FailedRecovery,
							ReaderPageGestureTerminalDetail.RecoveryFailed
						)
						return
					}
					val direction = when (pageChange) {
						PageChange.NEXT -> ReaderPageTurnDirection.Next
						PageChange.PREVIOUS -> ReaderPageTurnDirection.Previous
						PageChange.NONE -> error("Non-committed settlement reached relocation")
					}
					val outcome = when (pageChange) {
						PageChange.NEXT -> ReaderPageGestureTerminalOutcome.CommittedForward
						PageChange.PREVIOUS -> ReaderPageGestureTerminalOutcome.CommittedBackward
						PageChange.NONE -> error("Non-committed settlement reached relocation")
					}
					val result = relocationGestureCoordinator.commit(
						gestureId = gestureId,
						settledSourceTextureGeneration = generationId,
						promotedRasterGeneration = rasterGeneration,
						promotedTextureGeneration = promotedGeneration,
						destinationOrdinal = currentPageOrdinal,
						logicalDirection = direction,
						currentFoliateSessionId = checkNotNull(currentFoliateSessionId),
						publishDriftTerminal = { driftOutcome, detail ->
							discardDecodedWorkingSetPrefetch(
								"settlement-commit-drift",
								gestureId
							)
							publishGestureTerminal(gestureId, driftOutcome, detail)
						},
						publishCommittedTerminal = {
							currentOrdinal = currentPageOrdinal
							committedTurnVersion = Math.incrementExact(committedTurnVersion)
							val destinationWindow = profile.preparedPageIndices(currentPageOrdinal)
							publishProtectedWindow(destinationWindow)
							commitDecodedWorkingSetPrefetch(
								gestureId,
								currentPageOrdinal,
								destinationWindow
							)
							gateForDecodedWorkingSetRefill(profile, destinationWindow)
							if (!hasDecodedWorkingSetForCurrentOrdinal()) {
								refillDecodedWorkingSet(currentPageOrdinal, "settlement-committed")
							} else {
								deferredDecodedRefillCenterOrdinal = null
								discardDecodedWorkingSetPrefetch(
									"settlement-committed-window-ready",
									gestureId
								)
							}
							publishGestureTerminal(
								gestureId,
								outcome,
								ReaderPageGestureTerminalDetail.SettlementCompleted(
									pageChange,
									currentPageOrdinal
								)
							)
						},
						dispatch = ::transferAndDispatchRelocation
					)
					if (result !is ReaderPageRelocationCommitResult.Published) {
						recoverRejectedSettlement(sourceOrdinal, promotedGeneration)
						return
					}

					Logger.i(
						ReaderPlayLikeCurlFoliateControllerTag,
						"PlayLikeCurl settlement completed generation=$generationId " +
							"ordinal=$currentPageOrdinal change=$pageChange exactDispatch=true"
					)
					schedulePersistentRefill(
						direction = direction,
						destinationOrdinal = currentPageOrdinal,
						expectedTurnVersion = committedTurnVersion
					)
				} finally {
					completeSettlementReconciliation(
						gestureId = gestureId,
						sourceGenerationId = generationId,
						retryDeferredRefresh = pageChange == PageChange.NONE
					)
				}
			}

			override fun onSettlementCancelled(
				gestureId: Long,
				generationId: Long,
				currentLogicalPageId: String
			) {
				try {
					if (!finishGesture(
							gestureId,
							ReaderPageGestureTerminalOutcome.CancelledByUser,
							ReaderPageGestureTerminalDetail.SettlementCancelled(generationId)
						)
					) {
						return
					}
					Logger.i(
						ReaderPlayLikeCurlFoliateControllerTag,
						"PlayLikeCurl settlement cancelled generation=$generationId"
					)
					discardPendingDeck("settlement-cancelled")
					if (
						readinessState.textureDeck != ReaderTextureDeckState.Failed &&
						readinessState.interaction != ReaderPageInteractionState.Failed
					) {
						updateReadiness(
							textureDeck = ReaderTextureDeckState.Ready,
							interaction = preparedInteractionState(),
							reason = "settlement-cancelled:$gestureId"
						)
					}
					hideSurfaceAfterGesture(gestureId)
				} finally {
					if (settlementMutationFence.hasUnreconciledSettlement) {
						completeSettlementReconciliation(
							gestureId = gestureId,
							sourceGenerationId = generationId,
							retryDeferredRefresh = true
						)
					}
				}
			}

			override fun onRenderFailure(failure: RenderFailure) {
				val generationId = failure.generationId
				val nonRecoverableContextFailure =
					failure.reason == RenderFailureReason.CONTEXT && !failure.isRecoverable
				if (!nonRecoverableContextFailure && generationId in recoveredDeckGenerations) {
					val recoveryRole = generationRoles[generationId]
					val coordinatorOwned =
						deckRecoveryCoordinator.ownsSubmittedGeneration(generationId)
					if (recoveryRole != null) {
						tombstoneSubmittedRecoveredDeck(generationId, recoveryRole)
					}
					if (coordinatorOwned) {
						deckRecoveryCoordinator.onDeckPreparationFailed(
							generationId,
							failure.reason.name
						)
					} else {
						publishUnownedRecoveredDeckFailure(
							generationId,
							recoveryRole,
							failure.reason
						)
					}
					Logger.e(
						ReaderPlayLikeCurlFoliateControllerTag,
						"Recovered PlayLikeCurl deck preparation failed " +
							"generation=$generationId reason=${failure.reason}"
					)
					return
				}
				if (!readerRenderFailureOwnsCurrentPresentation(
						generationId = generationId,
						activeGenerationId = activeDeckGenerationId,
						pendingGenerationId = pendingDeckGenerationId,
						reason = failure.reason,
						isRecoverable = failure.isRecoverable
					)
				) {
					releaseGeneration(generationId)
					Logger.w(
						ReaderPlayLikeCurlFoliateControllerTag,
						"Ignored superseded PlayLikeCurl render failure " +
							"generation=$generationId reason=${failure.reason}"
					)
					return
				}
				if (
					closedBookDeckGenerations.remove(generationId) &&
					failure.reason == RenderFailureReason.BITMAP
				) {
					closedBookDisabled = true
					closedBookBitmaps.clear()
					finishActiveGesture(
						ReaderPageGestureTerminalOutcome.FailedRenderer,
						ReaderPageGestureTerminalDetail.RenderFailed(
							failure.generationId,
							failure.reason
						)
					)
					Logger.e(
						ReaderPlayLikeCurlFoliateControllerTag,
						"PlayLikeCurl closed-book deck rejected generation=$generationId; " +
							"closed-book endpoint disabled, re-preparing"
					)
					host.post {
						if (destroyed) return@post
						invalidate("closed-book-render-failure")
						if (enabled) onRequestPrewarm()
					}
					return
				}
				updateReadiness(
					textureDeck = ReaderTextureDeckState.Failed,
					interaction = ReaderPageInteractionState.Failed,
					reason = "render-failure:${failure.generationId}:${failure.reason}"
				)
				finishActiveGesture(
					ReaderPageGestureTerminalOutcome.FailedRenderer,
					ReaderPageGestureTerminalDetail.RenderFailed(
						failure.generationId,
						failure.reason
					)
				)
				onUnsafeLifecycleEvent(
					if (
						failure.reason == RenderFailureReason.CONTEXT &&
						!failure.isRecoverable
					) {
						ReaderPageHostLifecycleEvent.UnsafeContextLost
					} else {
						ReaderPageHostLifecycleEvent.GlFailed
					}
				)
				hideSurface()
				Logger.e(
					ReaderPlayLikeCurlFoliateControllerTag,
					"PlayLikeCurl render failure generation=${failure.generationId} reason=${failure.reason}"
				)
			}
		})
	}

	private fun hasDecodedWorkingSetForCurrentOrdinal(): Boolean {
		val profile = requestedProfile ?: return false
		val pages = activePages ?: return false
		return pages.profile == profile &&
			pages.deck.pageIndices.containsAll(profile.preparedPageIndices(currentOrdinal))
	}

	val isAvailable: Boolean
		get() = readerPageLivePresentationAvailable(
			hasFailedLivePresentation = failedLivePresentationGeneration != null,
			otherwiseAvailable = readerPlayLikeCurlTurnAdmissionAvailable(
				relocationQueue = relocationQueue,
				otherwiseAvailable = enabled && attached &&
					hasDecodedWorkingSetForCurrentOrdinal() &&
					deckRecoveryCoordinator.canAcceptPointer &&
					pageOperationPolicy.newPointer is ReaderPageNewPointerDecision.Accept
			)
		)

	// A swipe can wait for the turn in front of it (its settling relocation and the working-set
	// refill that follows) but never for a failed, detached or recovering presentation.
	// While the previous page is still landing its deck is Settling rather than Ready; the deck
	// this reader owns is still usable, so a swipe can wait for it.
	private fun canDeferSwipe(): Boolean =
		readerPageLivePresentationAvailable(
			hasFailedLivePresentation = failedLivePresentationGeneration != null,
			otherwiseAvailable = enabled && attached && (
				deckRecoveryCoordinator.canAcceptPointer ||
					(
						readinessState.textureDeck == ReaderTextureDeckState.Settling &&
							hasPreparedActiveDeckOwnership()
						)
				)
		)

	// The curl's own settle animation counts too: a swipe made while the previous page is still
	// landing queues behind it instead of being rejected by the renderer.
	private fun isTurnStillSettling(): Boolean =
		relocationQueue.hasInFlightHead() ||
			readinessState.interaction == ReaderPageInteractionState.Settling ||
			readinessState.textureDeck == ReaderTextureDeckState.Settling ||
			readinessState.interaction == ReaderPageInteractionState.RefillingWorkingSet ||
			isDecodedRefillForCurrentPageRunning()

	// The deck can report Ready before the decoded pages around the landed page are refilled
	// (a fast burst outruns the decoded prefetch); a swipe in that window queues instead of
	// being rejected as "preparing".
	private fun isDecodedRefillForCurrentPageRunning(): Boolean =
		decodedRefillCenterOrdinal == currentOrdinal && !hasDecodedWorkingSetForCurrentOrdinal()

	/** The host asks this before admitting a touch while the previous page is still landing. */
	fun canQueueSwipeDuringSettlement(): Boolean =
		!destroyed &&
			isTurnStillSettling() &&
			dropStaleDeferredSwipes() &&
			queuedDeferredSwipes.size < ReaderDeferredSwipeQueueLimit &&
			canDeferSwipe()

	private fun onDeferredSwipeEvent(
		deferred: DeferredSwipe,
		event: MotionEvent
	): ReaderPageCurlDispatchResult {
		if (deferred.pageChange != null) return ReaderPageCurlDispatchResult.Accepted
		when (event.actionMasked) {
			MotionEvent.ACTION_UP -> {
				val pageChange = readerDeferredSwipePageChange(
					deltaX = event.x - deferred.downX,
					minimumDistance = deferredSwipeMinimumDistance,
					rightToLeft = pageTurnRightToLeft
				)
				if (pageChange == null) {
					rejectDeferredSwipe(deferred)
					return ReaderPageCurlDispatchResult.TerminalPublished
				}
				trackingDeferredSwipe = null
				deferred.pageChange = pageChange
				deferred.releasedAtMillis = android.os.SystemClock.uptimeMillis()
				queuedDeferredSwipes.addLast(deferred)
				Logger.i(
					ReaderPlayLikeCurlFoliateControllerTag,
					"PlayLikeCurl deferred swipe queued gesture=${deferred.gestureId} change=$pageChange"
				)
				replayDeferredSwipeIfReady()
			}
			MotionEvent.ACTION_CANCEL -> {
				rejectDeferredSwipe(deferred)
				return ReaderPageCurlDispatchResult.TerminalPublished
			}
		}
		return ReaderPageCurlDispatchResult.Accepted
	}

	/** Drops queued swipes that went stale while the queue was stalled; always returns true. */
	private fun dropStaleDeferredSwipes(): Boolean {
		val now = android.os.SystemClock.uptimeMillis()
		while (true) {
			val head = queuedDeferredSwipes.firstOrNull() ?: break
			if (!readerDeferredSwipeStale(head.releasedAtMillis, lastDeferredSwipeReplayMillis, now)) break
			queuedDeferredSwipes.removeFirst()
			Logger.i(
				ReaderPlayLikeCurlFoliateControllerTag,
				"PlayLikeCurl deferred swipe dropped stale gesture=${head.gestureId} waitedMs=${now - head.releasedAtMillis}"
			)
			check(
				publishGestureTerminal(
					head.gestureId,
					ReaderPageGestureTerminalOutcome.RejectedPreparing,
					ReaderPageGestureTerminalDetail.TouchRejected(MotionEvent.ACTION_DOWN)
				)
			) { "Stale deferred swipe terminal was not published" }
			hideSurfaceAfterGesture(head.gestureId)
		}
		return true
	}

	private fun rejectDeferredSwipe(deferred: DeferredSwipe) {
		if (trackingDeferredSwipe === deferred) trackingDeferredSwipe = null
		check(
			publishGestureTerminal(
				deferred.gestureId,
				ReaderPageGestureTerminalOutcome.RejectedRendererUnavailable,
				ReaderPageGestureTerminalDetail.TouchRejected(MotionEvent.ACTION_DOWN)
			)
		) { "Deferred swipe terminal was not published" }
		hideSurfaceAfterGesture(deferred.gestureId)
	}

	/**
	 * Replays released deferred swipes in order, one animated turn per settled
	 * head. While the presentation is only rebuilding after that turn (relocation,
	 * refill, working-set repair) the queue waits; every readiness transition,
	 * policy update, queue mutation and gesture terminal re-checks it. Hard
	 * blockers (disabled, detached, failed live presentation) stop the wait and
	 * [startTapTurn] publishes the ordinary rejection, so every deferred swipe
	 * reaches a terminal.
	 */
	private fun replayDeferredSwipeIfReady() {
		if (destroyed) {
			queuedDeferredSwipes.clear()
			trackingDeferredSwipe = null
			return
		}
		if (activeGestureId != null || queuedDeferredSwipes.isEmpty()) return
		// A Failed interaction is not terminal here: deck recovery passes through it briefly and a
		// queued swipe must replay once the deck is ready again.
		val hardBlocked = !enabled || !attached || failedLivePresentationGeneration != null
		if (!hardBlocked && (isTurnStillSettling() || !isAvailable)) return
		dropStaleDeferredSwipes()
		val deferred = queuedDeferredSwipes.removeFirstOrNull() ?: return
		lastDeferredSwipeReplayMillis = android.os.SystemClock.uptimeMillis()
		val pageChange = checkNotNull(deferred.pageChange)
		Logger.i(
			ReaderPlayLikeCurlFoliateControllerTag,
			"PlayLikeCurl deferred swipe replayed gesture=${deferred.gestureId} change=$pageChange"
		)
		startTapTurn(pageChange, deferred.gestureId)
	}

	private val canPresentAcceptedGesture: Boolean
		get() = enabled && attached && (
			pageOperationPolicy.continueActivePointer ||
				pageOperationPolicy.continueSettlement
			)

	fun setPageOperationPolicy(policy: ReaderPageOperationPolicy) {
		pageOperationPolicy = policy
		if (queuedDeferredSwipes.isNotEmpty()) {
			mainHandler.post { replayDeferredSwipeIfReady() }
		}
	}

	fun setWhispersyncOverlay(
		receipt: ReaderWhispersyncAnchorReceipt?,
		highlight: ReaderWhispersyncHighlightPaint
	) {
		if (receipt != null && receipt.foliateSessionId != currentFoliateSessionId) return
		val current = latestWhispersyncAnchorReceipt
		if (
			receipt != null &&
			current != null &&
			receipt.foliateSessionId == current.foliateSessionId &&
			receipt.textureGeneration == current.textureGeneration
		) {
			if (
				!receipt.nativePresentationProof().isAdmissibleReplacementFor(
					current.nativePresentationProof()
				)
			) return
		}
		if (receipt == current && highlight == whispersyncHighlight) return
		latestWhispersyncAnchorReceipt = receipt
		latestWhispersyncPresentationProof = receipt?.nativePresentationProof()
		whispersyncHighlight = highlight
		publishLatestWhispersyncOverlayIfIdle()
	}

	fun setWhispersyncFlowClock(clock: ReaderWordSyncFlowClock?) {
		if (clock == whispersyncFlowClock) return
		whispersyncFlowClock = clock
		pushWhispersyncFlowHead(force = false)
		scheduleWhispersyncFlowFrameIfAnimating()
	}

	/**
	 * Sends the flow head to the renderer, keyed by the clock's boundary sequence: an overlay
	 * older than the clock shows complete, a newer one waits with its word hidden, so a mask
	 * and the audio clock arriving in either order never flash a stale head. Without a clock
	 * every overlay shows complete.
	 */
	private fun pushWhispersyncFlowHead(force: Boolean) {
		if (destroyed) return
		val clock = whispersyncFlowClock
		val sequence = clock?.boundarySequence ?: Long.MAX_VALUE
		val head = clock?.let { readerWhispersyncFlowHead(it.progress()) } ?: 1f
		val sent = sentWhispersyncFlow
		if (
			!force &&
			sent != null &&
			sent.first == sequence &&
			sent.second == whispersyncHighlight &&
			kotlin.math.abs(sent.third - head) < 0.005f
		) return
		surfaceView.setPageOverlayFlow(
			true,
			whispersyncHighlight.colorArgb,
			whispersyncHighlight.multiply,
			sequence,
			head
		)
		sentWhispersyncFlow = Triple(sequence, whispersyncHighlight, head)
	}

	private fun scheduleWhispersyncFlowFrameIfAnimating() {
		if (destroyed || whispersyncFlowFrameScheduled) return
		if (whispersyncFlowClock?.animating() != true) return
		whispersyncFlowFrameScheduled = true
		Choreographer.getInstance().postFrameCallback(whispersyncFlowFrame)
	}

	private fun unavailableGestureOutcome(): ReaderPageGestureTerminalOutcome =
		if (!hasDecodedWorkingSetForCurrentOrdinal()) {
			ReaderPageGestureTerminalOutcome.RejectedPreparing
		} else {
			(pageOperationPolicy.newPointer as? ReaderPageNewPointerDecision.Reject)?.outcome
				?: ReaderPageGestureTerminalOutcome.RejectedRendererUnavailable
		}

	fun updatePaginationReadiness(readiness: ReaderPagePaginationReadiness) {
		if (publishedPaginationReadiness == readiness) return
		publishedPaginationReadiness = readiness
		onPaginationReadinessChanged(readiness)
	}

	private fun publishRasterProfileEpoch(profile: ReaderPlayLikeCurlRasterProfile?) {
		if (profile == null) {
			publishedRasterProfile = null
			publishedRasterProfileEpoch = null
			notifyPreparedActiveDeckChanged(null)
			onProtectedRasterSourcePageIndicesChanged(emptySet())
			onRasterProfileEpochChanged(null)
			return
		}
		if (publishedRasterProfile == profile) return
		publishedRasterProfile = profile
		lastProfileOrientation = profile.orientation
		notifyPreparedActiveDeckChanged(null)
		val epoch = profile.let {
			val current = nextRasterProfileEpoch
			nextRasterProfileEpoch = Math.incrementExact(current)
			current
		}
		publishedRasterProfileEpoch = epoch
		onRasterProfileEpochChanged(epoch)
	}

	private fun publishPreparedActiveDeck(sourceOrdinal: Int = currentOrdinal) {
		val generationId = activeDeckGenerationId
		val pages = generationId?.let(generationOwners::get)
		val profileEpoch = publishedRasterProfileEpoch
		val prepared = if (
			generationId != null &&
			pages != null &&
			profileEpoch != null &&
			hasPreparedActiveDeckOwnership()
		) {
			ReaderPagePreparedActiveDeck(
				rasterProfileEpoch = profileEpoch,
				rasterEpoch = pages.profile.rasterGeneration,
				sourceCenterPageIndex = pages.profile.sourcePageIndex(sourceOrdinal),
				generationId = generationId,
				preparationGeneration = generationPreparationGenerations[generationId]
					?: preparationGeneration
			)
		} else {
			null
		}
		notifyPreparedActiveDeckChanged(prepared)
	}

	private fun notifyPreparedActiveDeckChanged(deck: ReaderPagePreparedActiveDeck?) {
		try {
			onPreparedActiveDeckChanged(deck)
		} catch (failure: Throwable) {
			Logger.e(
				ReaderPlayLikeCurlFoliateControllerTag,
				"Prepared active deck observer failed " +
					"failureClass=${failure::class.simpleName ?: "unknown"}"
			)
		}
	}

	fun setEnabled(value: Boolean) {
		if (enabled == value) return
		enabled = value
		logActivationState("enabled", "value=$value")
		if (value) {
			onRequestPrewarm()
			refreshPreparedDeck()
		} else {
			invalidate("disabled")
		}
	}

	fun setHostLayoutMutationInFlight(inFlight: Boolean) {
		hostLayoutMutationInFlight = inFlight
		if (!inFlight && enabled && !destroyed) retryPassiveManifestAuthorityRecovery()
	}

	/** A settings change outranks re-anchoring the live page; the anchor is requested again after it. */
	fun yieldInitialLivePresentationAuthority() {
		releaseInitialLivePresentationAuthority()
	}

	private var backCoverTint: String? = null

	/** Applies to the decks built from now on; the tint is known before the first deck. */
	fun updateBackCoverTint(value: String?) {
		backCoverTint = value
	}

	fun updateBitmapQuality(value: String?) {
		val normalized = normalizeReaderPageBitmapQuality(value)
		if (bitmapQuality == normalized) return
		bitmapQuality = normalized
		invalidate(
			reason = "bitmap-quality-${normalized.persistedValue}",
			profileRegeneration = true
		)
		if (enabled) onRequestPrewarm()
	}

	fun setSnapshotKey(value: Int) {
		if (snapshotKey == value) return
		snapshotKey = value
		invalidate(
			reason = "snapshot-key",
			profileRegeneration = true
		)
		if (enabled) onRequestPrewarm()
	}

	fun retryPreparation(preparationGeneration: Long) {
		if (
			destroyed ||
				retryPreparationInProgress ||
				preparationGeneration < this.preparationGeneration
		) return
		retryPreparationInProgress = true
		this.preparationGeneration = preparationGeneration
		activeDeckPreparationGeneration = null
		pendingDeckGenerationId?.let(::releaseRendererOwnedGeneration)
		requestGeneration += 1L
		preparationPhase = ReaderPagePreparationPhase.Preparing
		refreshPreparedDeck()
	}

	// Only a retry asks for the deck this way. Not every retry comes from the Retry button: a move
	// after a failure and a memory failure start one without telling this controller first.
	fun onRasterProofReady(preparationGeneration: Long) {
		if (
			destroyed ||
				preparationGeneration != this@ReaderPlayLikeCurlFoliateController.preparationGeneration ||
				preparationGeneration == failedPreparationGeneration ||
				activeDeckPreparationGeneration == preparationGeneration
		) return
		retryPreparationInProgress = true
		preparationPhase = ReaderPagePreparationPhase.Preparing
		refreshPreparedDeck()
	}

	fun onPreparationStateChanged(state: ReaderPagePreparationState) {
		if (state.preparationGeneration < preparationGeneration) return
		if (
			state.phase != ReaderPagePreparationPhase.Failed &&
				state.preparationGeneration == failedPreparationGeneration
		) return
		if (state.preparationGeneration > preparationGeneration) {
			preparationGeneration = state.preparationGeneration
		}
		if (state.phase == ReaderPagePreparationPhase.Failed) {
			failedPreparationGeneration = state.preparationGeneration
			retryPreparationInProgress = false
			requestGeneration += 1L
			pendingDeckGenerationId?.let(::releaseRendererOwnedGeneration)
		}
		if (
			state.phase == ReaderPagePreparationPhase.Ready &&
				retryPreparationInProgress &&
				state.preparationGeneration != activeDeckPreparationGeneration
		) {
			preparationPhase = ReaderPagePreparationPhase.Preparing
			return
		}
		if (state.phase == ReaderPagePreparationPhase.Ready) {
			retryPreparationInProgress = false
		}
		setPageOperationPolicy(state.operationPolicy)
		preparationPhase = state.phase
		val backgroundPreparationStarted = !backgroundPreparationInProgress
		backgroundPreparationInProgress = readerPagePreparationIsBackground(state)
		if (!enabled || destroyed) return
		logActivationState(
			event = "preparation-state",
			detail = buildString {
				append("phase=${state.phase}")
				append(" completed=${state.completedCount}/${state.requiredCount}")
				if (!state.error.isNullOrBlank()) append(" error=${state.error}")
			}
		)
		when (state.phase) {
			ReaderPagePreparationPhase.Ready -> {
				logActivationState("preparation-ready")
				if (readinessState.textureDeck == ReaderTextureDeckState.Ready) {
					updateReadiness(
						interaction = ReaderPageInteractionState.Ready,
						reason = "raster-preparation-ready"
					)
				}
				activeDeckGenerationId?.let(::retryRelocationVisualHandoffForPreparedDeck)
				if (
					livePresentationRecoveryRequest.shouldForcePreparation(state.phase)
				) {
					refreshPreparedDeck()
				} else if (activePages == null) {
					refreshPreparedDeck()
				} else {
					val deferredCenterOrdinal = deferredDecodedRefillCenterOrdinal
					deferredDecodedRefillCenterOrdinal = null
					deferredCenterOrdinal
						?.takeIf { centerOrdinal -> centerOrdinal == currentOrdinal }
						?.let { centerOrdinal ->
							refillDecodedWorkingSet(
								centerOrdinal,
								"raster-preparation-ready"
							)
						}
				}
			}
			ReaderPagePreparationPhase.Failed -> {
				updateReadiness(
					interaction = ReaderPageInteractionState.Failed,
					reason = "raster-preparation-failed"
				)
				logActivationState("refresh-gated", "preparation-failed")
			}
			ReaderPagePreparationPhase.Preparing -> {
				if (
					readinessState.textureDeck == ReaderTextureDeckState.Settling ||
					readinessState.interaction == ReaderPageInteractionState.Settling
				) {
					logActivationState("readiness-preserved", "raster-preparation-during-settlement")
				} else if (readinessState.textureDeck == ReaderTextureDeckState.Ready) {
					updateReadiness(
						interaction = if (
							decodedRefillCenterOrdinal != null ||
							deferredDecodedRefillCenterOrdinal != null
						) {
							ReaderPageInteractionState.RefillingWorkingSet
						} else {
							ReaderPageInteractionState.BackgroundPrefetch
						},
						reason = "raster-background-prefetch"
					)
					// Each page stored by a background session may complete a refill that
					// was waiting for it; turns never wait for the whole session.
					if (backgroundPreparationInProgress && activePages != null) {
						deferredDecodedRefillCenterOrdinal
							?.takeIf { centerOrdinal -> centerOrdinal == currentOrdinal }
							?.let { centerOrdinal ->
								deferredDecodedRefillCenterOrdinal = null
								refillDecodedWorkingSet(centerOrdinal, "raster-background-progress")
							}
					}
				} else {
					updateReadiness(
						textureDeck = ReaderTextureDeckState.Preparing,
						interaction = blockingPreparationState(),
						reason = "raster-preparation-blocking"
					)
					// A relayout session released early: build the deck from the stored window
					// once, while the rest of the chapter keeps preparing.
					if (
						backgroundPreparationStarted &&
						backgroundPreparationInProgress &&
						activePages == null &&
						activeDeckGenerationId == null
					) {
						refreshPreparedDeck()
					}
				}
			}
			ReaderPagePreparationPhase.Idle -> Unit
		}
	}

	fun onHostAttached() {
		if (destroyed || attached) return
		attached = true
		surfaceView.attach()
		logActivationState("host-attached")
		if (enabled) {
			onRequestPrewarm()
			refreshPreparedDeck()
			dispatchNextRelocationUnlessBrowsing()
			retryRelocationVisualHandoffAttached()
		}
	}

	fun onHostSizeChanged() {
		if (!enabled || destroyed) return
		invalidate(
			reason = "size-changed",
			profileRegeneration = true
		)
		onRequestPrewarm()
	}

	fun onHostContentReady() {
		if (!enabled || destroyed) return
		logActivationState("host-content-ready")
		requestInitialLivePresentationAuthorityForPassivePreparation()
		retryPassiveManifestAuthorityRecovery()
		refreshPreparedDeck()
		dispatchNextRelocationUnlessBrowsing()
		retryRelocationVisualHandoffAttached()
	}

	// The old runtime's location does not describe the rebuilt WebView; the new session's first
	// location re-arms deck refresh.
	// A prewarm that found the window already stored produces no preparation state; the refill
	// parked for it must run now or a queued swipe would wait forever.
	fun onPreparedWindowCurrent() {
		if (!enabled || destroyed) return
		val center = deferredDecodedRefillCenterOrdinal?.takeIf { it == currentOrdinal } ?: return
		deferredDecodedRefillCenterOrdinal = null
		refillDecodedWorkingSet(center, "prepared-window-current")
	}

	// The page of another reading mode is a new one too: no layout is read before it reports its place.
	fun onEngineWebViewReplaced() {
		authoritativeLocationReady = false
	}

	fun onWebViewAttachmentChanged(webViewAttached: Boolean) {
		if (!webViewAttached) {
			confirmedDecklessPassiveAuthority.clear()
			releaseInitialLivePresentationAuthority()
				return
		}
		if (!enabled || destroyed) return
		retryPassiveManifestAuthorityRecovery()
		dispatchNextRelocationUnlessBrowsing()
		retryRelocationVisualHandoffAttached()
	}

	fun onWhispersyncOverlayAnchorUnavailable() {
		if (!enabled || destroyed) return
		requestInitialLivePresentationAuthorityForActiveDeck()
	}

	fun onPassiveManifestAuthorityUnavailable(recoveryToken: Long) {
		if (!enabled || destroyed) return
		confirmedDecklessPassiveAuthority.clear()
		beginPassiveManifestAuthorityRecovery(recoveryToken)
	}

	fun onForegroundWebViewPassiveMutationReleased() {
		if (!enabled || destroyed) return
		requestInitialLivePresentationAuthorityForActiveDeck()
		retryPassiveManifestAuthorityRecovery()
	}

	fun onHostResumedChanged(resumed: Boolean) {
		if (hostResumed == resumed) return
		hostResumed = resumed
		// Leaving the reader must not strand the saved position behind the last turned page:
		// the live page (and so the reading progress) catches up before the reader is hidden.
		if (!resumed && browseIdleRelocationPending && enabled && !destroyed) {
			mainHandler.removeCallbacks(browseIdleRelocationDispatch)
			dispatchQueuedRelocationNow(trigger = "paused")
		}
		if (resumed && enabled && !destroyed) {
			retryPassiveManifestAuthorityRecovery()
			retryRelocationVisualHandoffResumed()
			if (relocationQueue.head() != null && !relocationQueue.hasInFlightHead()) {
				restartBrowseIdleRelocationDispatch()
			}
		}
	}

	fun onHostWindowHidden() {
		if (!enabled || destroyed) return
		invalidate(
			reason = "window-hidden",
			profileRegeneration = true
		)
	}

	fun onPageTouchEvent(
		event: MotionEvent,
		gestureId: Long
	): ReaderPageCurlDispatchResult {
		if (event.actionMasked != MotionEvent.ACTION_DOWN) {
			val deferred = trackingDeferredSwipe
			if (deferred != null && deferred.gestureId == gestureId) {
				return onDeferredSwipeEvent(deferred, event)
			}
			surfaceView.onPageTouchEvent(event, gestureId)
			if (event.actionMasked == MotionEvent.ACTION_MOVE) {
				revealSurfaceAfterNextPresentedFrame(gestureId)
			}
			return ReaderPageCurlDispatchResult.Accepted
		}

		releaseInitialLivePresentationAuthority()
		yieldLiveCatchUpToNewerTurn()
		restartBrowseIdleRelocationDispatch()
		trackingDeferredSwipe?.takeIf { it.gestureId != gestureId }?.let(::rejectDeferredSwipe)
		val metadata = relocationMetadata(gestureId)
		// Swipes made while a turn is still settling keep their order behind it.
		dropStaleDeferredSwipes()
		if (
			metadata != null &&
			queuedDeferredSwipes.size < ReaderDeferredSwipeQueueLimit &&
			(isTurnStillSettling() || queuedDeferredSwipes.isNotEmpty()) &&
			canDeferSwipe()
		) {
			trackingDeferredSwipe = DeferredSwipe(gestureId, event.x)
			Logger.i(
				ReaderPlayLikeCurlFoliateControllerTag,
				"PlayLikeCurl swipe deferred behind in-flight relocation gesture=$gestureId"
			)
			return ReaderPageCurlDispatchResult.Accepted
		}
		recordLivingPlatesForTurn()
		recordReversePapersForTurn()
		recordCaseBackdropForTurn()
		activeGestureId = gestureId
		if (!isAvailable || metadata == null) {
			val detail = ReaderPageGestureTerminalDetail.TouchRejected(event.actionMasked)
			check(
				publishGestureTerminal(
					gestureId,
					unavailableGestureOutcome(),
					detail
				)
			) { "Unavailable touch terminal was not published" }
			hideSurfaceAfterGesture(gestureId)
			return ReaderPageCurlDispatchResult.TerminalPublished
		}

		return when (
			val result = relocationGestureCoordinator.start(
				metadata = metadata,
				protocolActionMasked = event.actionMasked,
				rendererAdmission = {
					surfaceView.onPageTouchEvent(event, gestureId)
				},
				publishTerminal = { outcome, detail ->
					publishGestureTerminal(gestureId, outcome, detail)
				}
			)
		) {
			ReaderPageRelocationStartResult.Admitted ->
				ReaderPageCurlDispatchResult.Accepted
			is ReaderPageRelocationStartResult.TerminalPublished -> {
				hideSurfaceAfterGesture(gestureId)
				ReaderPageCurlDispatchResult.TerminalPublished
			}
		}
	}

	override fun start(
		gestureId: Long,
		pageChange: PageChange,
		onTerminal: (
			ReaderPageGestureTerminalOutcome,
			ReaderPageGestureTerminalDetail
		) -> Boolean
	): ReaderPageTurnStartResult {
		check(tapTurnGestureId == null && tapTurnTerminalSink == null) {
			"A tap turn terminal sink is already installed"
		}
		tapTurnGestureId = gestureId
		tapTurnTerminalSink = onTerminal
		return try {
			startTapTurn(pageChange, gestureId)
		} catch (failure: Throwable) {
			if (tapTurnGestureId == gestureId) {
				tapTurnGestureId = null
				tapTurnTerminalSink = null
			}
			throw failure
		}
	}

	private fun relocationMetadata(
		gestureId: Long
	): ReaderPageRelocationReservationMetadata? {
		val sessionId = currentFoliateSessionId ?: return null
		val textureGeneration = activeDeckGenerationId ?: return null
		return ReaderPageRelocationReservationMetadata(
			gestureId = gestureId,
			sourceOrdinal = currentOrdinal,
			foliateSessionId = sessionId,
			reservedRasterGeneration = bundleSource.currentGeneration(),
			reservedTextureGeneration = textureGeneration
		)
	}

	fun presentStartupShellCurrentPage(
		onCommitted: (Boolean) -> Unit
	): Boolean {
		val generationId = activeDeckGenerationId ?: return false
		val pages = generationOwners[generationId] ?: return false
		val profile = pages.profile
		if (
			destroyed ||
			!enabled ||
			!attached ||
			activePages !== pages ||
			generationId !in preparedDeckGenerations ||
			profile.rasterGeneration != bundleSource.currentGeneration() ||
			currentWebViewOrdinal != currentOrdinal ||
			relocationQueue.occupiedCount() != 0 ||
			inlineRasterShield.ownsPresentation() ||
			inlineRasterShield.pendingCallbackCount() != 0
		) {
			return false
		}
		val sourcePageIndex = runCatching {
			profile.sourcePageIndex(currentOrdinal)
		}.getOrNull() ?: return false
		val snapshot = bundleSource.retainedCurrentLayoutSnapshot(
			pageIndex = sourcePageIndex,
			kind = profile.transitionKind(),
			expectedGeneration = profile.rasterGeneration,
			expectedQuality = profile.quality
		) ?: return false
		inlineRasterShield.present(snapshot) { presented ->
			val committed = presented &&
				!destroyed &&
				enabled &&
				attached &&
				activeDeckGenerationId == generationId &&
				generationOwners[generationId] === pages &&
				generationId in preparedDeckGenerations &&
				profile.rasterGeneration == bundleSource.currentGeneration() &&
				currentWebViewOrdinal == currentOrdinal &&
				relocationQueue.occupiedCount() == 0
			if (!committed && inlineRasterShield.ownsPresentation()) {
				inlineRasterShield.dismiss()
			}
			if (committed) {
				publishLatestWhispersyncOverlayIfIdle()
				onCommitted(true)
			} else {
				onCommitted(false)
			}
		}
		return true
	}

	fun dismissStartupShellPresentation() {
		if (relocationQueue.occupiedCount() == 0) {
			inlineRasterShield.dismiss()
		}
	}

	/**
	 * #54: the startup shell raster only bridges the cover-to-page transition. Once the cover
	 * is gone the live WebView owns the page; leaving the scaled raster up kept the opening
	 * page blurry (and without live text) until the first turn.
	 */
	fun releaseStartupShellPresentation() {
		if (
			relocationQueue.occupiedCount() != 0 ||
			!inlineRasterShield.ownsPresentation() ||
			inlineRasterShield.pendingCallbackCount() != 0
		) {
			return
		}
		inlineRasterShield.fadeOut(ReaderPageLiveHandoffCrossfadeMillis) {
			if (inlineRasterShield.ownsPresentation()) inlineRasterShield.dismiss()
		}
	}

	private fun startTapTurn(
		pageChange: PageChange,
		gestureId: Long
	): ReaderPageTurnStartResult {
		releaseInitialLivePresentationAuthority()
		restartBrowseIdleRelocationDispatch()
		recordLivingPlatesForTurn()
		recordReversePapersForTurn()
		recordCaseBackdropForTurn()
		activeGestureId = gestureId
		val metadata = relocationMetadata(gestureId)
		if (!isAvailable || metadata == null) {
			val outcome = unavailableGestureOutcome()
			val detail = ReaderPageGestureTerminalDetail.TapTurnUnavailable(pageChange)
			check(publishGestureTerminal(gestureId, outcome, detail)) {
				"Unavailable tap terminal was not published"
			}
			return ReaderPageTurnStartResult.TerminalPublished(outcome, detail)
		}

		return when (
			val result = relocationGestureCoordinator.start(
				metadata = metadata,
				protocolActionMasked = MotionEvent.ACTION_DOWN,
				rendererAdmission = {
					surfaceView.turn(pageChange, gestureId)
				},
				publishTerminal = { outcome, detail ->
					publishGestureTerminal(gestureId, outcome, detail)
				}
			)
		) {
			ReaderPageRelocationStartResult.Admitted -> {
				revealSurfaceAfterNextPresentedFrame(gestureId)
				Logger.i(
					ReaderPlayLikeCurlFoliateControllerTag,
					"PlayLikeCurl tap turn change=$pageChange accepted=true"
				)
				ReaderPageTurnStartResult.Settling
			}
			is ReaderPageRelocationStartResult.TerminalPublished -> {
				hideSurfaceAfterGesture(gestureId)
				Logger.i(
					ReaderPlayLikeCurlFoliateControllerTag,
					"PlayLikeCurl tap turn change=$pageChange accepted=false"
				)
				ReaderPageTurnStartResult.TerminalPublished(
					result.outcome,
					result.detail
				)
			}
		}
	}

	private fun revealSurfaceAfterNextPresentedFrame(gestureId: Long) {
		if (
			!canPresentAcceptedGesture ||
			activeGestureId != gestureId ||
			presentedFrameGestureId == gestureId
		) {
			return
		}
		surfaceView.animate().cancel()
		if (presentedSurfaceGestureId == gestureId) {
			surfaceView.alpha = 1f
			inlineRasterShield.dismiss()
			return
		}
		// While browsing, the surface still shows the page the previous turn landed on, which is
		// where this gesture starts; the WebView behind it may lag pages behind or be mid
		// catch-up. Hiding the surface until the next GL frame would flash that stale page.
		if (presentedSurfaceGestureId != null && surfaceView.alpha > 0f) {
			presentedSurfaceGestureId = gestureId
			surfaceView.alpha = 1f
			inlineRasterShield.dismiss()
			return
		}
		if (surfaceView.alpha != 0f) surfaceView.alpha = 0f
		presentedFrameRequestId?.let { requestId ->
			surfaceView.cancelPresentedFrameRequest(requestId)
		}
		presentedFrameRequestId = null
		presentedFrameGestureId = gestureId
		val requestId = try {
			surfaceView.requestNextPresentedFrame {
				val gestureStillOwnsReveal = presentedFrameGestureId == gestureId
				presentedFrameRequestId = null
				presentedFrameGestureId = null
				if (gestureStillOwnsReveal && enabled && attached && !destroyed) {
					presentedSurfaceGestureId = gestureId
					surfaceView.alpha = 1f
					inlineRasterShield.dismiss()
					Logger.i(
						ReaderPlayLikeCurlFoliateControllerTag,
						"PlayLikeCurl surface revealed gestureId=$gestureId currentOrdinal=$currentOrdinal"
					)
				}
			}
		} catch (failure: Throwable) {
			presentedFrameGestureId = null
			throw failure
		}
		if (requestId == PageSurfaceView.NO_PRESENTED_FRAME_REQUEST_ID) {
			presentedFrameGestureId = null
			return
		}
		presentedFrameRequestId = requestId
	}

	fun cancelGestureAfterHostTerminal(gestureId: Long) {
		check(hostOwnedTerminalGestureIds.add(gestureId))
		try {
			cancelGesture(gestureId)
		} finally {
			hostOwnedTerminalGestureIds.remove(gestureId)
		}
	}

	fun cancelGesture(gestureId: Long) {
		activeGestureId = gestureId
		surfaceView.cancelGesture(gestureId)
		if (activeGestureId == gestureId) {
			finishGesture(
				gestureId,
				ReaderPageGestureTerminalOutcome.CancelledByUser,
				ReaderPageGestureTerminalDetail.ControllerCancelled
			)
		}
		hideSurfaceAfterGesture(gestureId)
	}

	private fun cancelRendererWork(cancellationReason: ReaderPageLifecycleCancellationReason) {
		surfaceView.cancelGesture()
		Logger.i(
			ReaderPlayLikeCurlFoliateControllerTag,
			"PlayLikeCurl renderer work cancelled reason=$cancellationReason"
		)
	}

	fun cancelActiveGesture(cancellationReason: ReaderPageLifecycleCancellationReason) {
		val gestureId = activeGestureId
		if (gestureId != null) {
			cancelGesture(gestureId)
		} else {
			cancelRendererWork(cancellationReason)
			hideSurface()
		}
		Logger.i(
			ReaderPlayLikeCurlFoliateControllerTag,
			"PlayLikeCurl active gesture cancelled reason=$cancellationReason"
		)
	}

	fun supersedeCatchUpForExplicitJump() {
		if (destroyed || relocationQueue.queuedCount() == 0) return
		explicitJumpRelocationPending = true
		relocationVisualHandoffCoordinator.cancelForQueueInvalidation()
		drainRelocationOwnership("explicit-reader-jump", ReaderPageRelocationDiagnosticRejectionReason.Superseded)
	}

	fun setFoliateSessionId(sessionId: String) {
		require(sessionId.isNotBlank())
		val previous = currentFoliateSessionId
		if (previous == sessionId) return
		confirmedDecklessPassiveAuthority.clear()
		releaseInitialLivePresentationAuthority()
		if (previous != null) {
			whispersyncOverlayClearPending = true
			activeDeckGenerationId?.let { generationId ->
				clearWhispersyncOverlayIfNeeded(generationId)
			}
			latestWhispersyncAnchorReceipt = null
			latestWhispersyncPresentationProof = null
			publishedWhispersyncOverlay = null
			discardDecodedWorkingSetPrefetch("foliate-session-changed")
			relocationVisualHandoffCoordinator.cancelForQueueInvalidation()
			drainRelocationOwnership("foliate-session-changed")
			foliateSessionRelocationPending = true
		}
		currentFoliateSessionId = sessionId
		currentWebViewOrdinal = null
	}

	/**
	 * An acknowledgement that is not the queued head (for example the initial live page
	 * dispatched after an invalidation drained the queue) still reports where the WebView is.
	 * When it lands on the settled page with nothing queued, it is current, not stale.
	 */
	fun acknowledgesSettledPage(pageIndex: Int?): Boolean =
		pageIndex != null && pageIndex >= 0 &&
			relocationQueue.queuedCount() == 0 &&
			pageIndex == currentOrdinal

	fun visualLocationOrigin(
		pageIndex: Int?,
		acknowledgement: ReaderPageTurnSettlementAck?
	): ReaderPageVisualLocationOrigin {
		val normalized = pageIndex?.takeIf { it >= 0 }
		val head = relocationQueue.head()
		val exactAcknowledgementMatches =
			normalized != null &&
				acknowledgement != null &&
				head != null &&
				relocationQueue.matchesDispatchedHead(
					token = acknowledgement.token,
					rasterGeneration = acknowledgement.rasterGeneration,
					textureGeneration = acknowledgement.textureGeneration,
					foliateSessionId = acknowledgement.foliateSessionId,
					destinationOrdinal = normalized
				) &&
				relocationLiveDispatchCoordinator.isCurrent(head)
		return readerPageVisualLocationOrigin(
			foliateSessionRelocationPending = foliateSessionRelocationPending,
			exactAcknowledgementMatches = exactAcknowledgementMatches,
			acknowledgementPresent = acknowledgement != null,
			relocationInFlight = relocationQueue.queuedCount() > 0
		)
	}

	fun synchronizeVisualPageIndex(
		pageIndex: Int?,
		_reason: String?,
		acknowledgement: ReaderPageTurnSettlementAck?
	) {
		val normalized = pageIndex?.takeIf { it >= 0 } ?: return
		confirmInitialLivePresentationAuthority(normalized, acknowledgement)
		val origin = visualLocationOrigin(normalized, acknowledgement)
		if (
			origin != ReaderPageVisualLocationOrigin.StaleAcknowledgement ||
			acknowledgesSettledPage(normalized)
		) {
			authoritativeLocationReady = true
			currentWebViewOrdinal = normalized
			webViewPositionUnknownAfterYield = false
		}
		when (origin) {
			ReaderPageVisualLocationOrigin.ExactPageTurn -> {
				val matched = requireNotNull(acknowledgement)
				check(
					relocationQueue.acknowledge(
						token = matched.token,
						pageIndex = normalized,
						foliateSessionId = matched.foliateSessionId,
						rasterGeneration = matched.rasterGeneration,
						textureGeneration = matched.textureGeneration
					)
				)
				val acknowledged = requireNotNull(relocationQueue.head())
				check(relocationDispatchTimeout.cancel(acknowledged)) {
					"Acknowledged relocation did not own its dispatch timeout"
				}
				val delayed = qaFaultRegistry?.pauseRelocationAck(
					relocationToken = acknowledged.token.value,
					onAdmitted = { applied ->
						relocationQaFaultCorrelations[
							acknowledged.token.value
						] = applied.correlation()
					},
					completion = { applied ->
						completeAcknowledgedRelocation(
							acknowledged,
							applied.correlation()
						)
					}
				) == true
				if (!delayed) {
					emitRelocationDiagnostic(
						acknowledged,
						ReaderPageRelocationDiagnosticState.Acknowledged
					)
					check(relocationVisualHandoffCoordinator.onAcknowledged(acknowledged)) {
						"Acknowledged relocation did not start visual handoff"
					}
					foliateSessionRelocationPending = false
					refillDecodedWorkingSet(
						acknowledged.destinationOrdinal,
						"foliate-exact-settlement"
					)
				}
			}

			ReaderPageVisualLocationOrigin.PendingExactPageTurn -> Unit

			ReaderPageVisualLocationOrigin.StaleAcknowledgement -> Unit

			ReaderPageVisualLocationOrigin.External -> {
				val sessionRelocation = foliateSessionRelocationPending
				val explicitJumpRelocation = explicitJumpRelocationPending
				foliateSessionRelocationPending = false
				explicitJumpRelocationPending = false
				if (
					sessionRelocation || explicitJumpRelocation ||
					currentOrdinal != normalized ||
					relocationQueue.occupiedCount() != 0
				) {
					currentOrdinal = normalized
					// #75: a jump onto pages already stored only re-centres the deck there.
					if (sessionRelocation || !relocateToStoredPages(normalized)) {
						invalidate("external-page-relocation")
						if (enabled) onRequestPrewarm()
					}
				}
			}
		}
		if (origin != ReaderPageVisualLocationOrigin.StaleAcknowledgement) {
			requestInitialLivePresentationAuthorityForPassivePreparation()
		}
		requestInitialLivePresentationAuthorityForActiveDeck()
	}

	private fun completeAcknowledgedRelocation(
		acknowledged: ReaderPageRelocationRequest,
		qaFaultCorrelation: ReaderPageQaFaultCorrelation?
	) {
		val queueCurrent = relocationQueue.matchesAcknowledgedHead(
			token = acknowledged.token.value,
			rasterGeneration = acknowledged.rasterGeneration,
			textureGeneration = acknowledged.textureGeneration,
			foliateSessionId = acknowledged.foliateSessionId,
			destinationOrdinal = acknowledged.destinationOrdinal
		)
		if (!queueCurrent) {
			relocationQaFaultCorrelations.remove(acknowledged.token.value)
			return
		}
		if (!relocationLiveDispatchCoordinator.isCurrent(acknowledged)) {
			relocationLiveDispatchCoordinator.fail(
				acknowledged,
				ReaderPageRelocationDiagnosticRejectionReason.OwnershipInvalidated
			)
			return
		}
		emitRelocationDiagnostic(
			acknowledged,
			ReaderPageRelocationDiagnosticState.Acknowledged,
			qaFaultCorrelation = qaFaultCorrelation
		)
		val started = if (qaFaultCorrelation == null) {
			relocationVisualHandoffCoordinator.onAcknowledged(acknowledged)
		} else {
			relocationVisualHandoffCoordinator.onAcknowledged(
				acknowledged,
				qaFaultCorrelation
			)
		}
		check(started) { "Acknowledged relocation did not start visual handoff" }
		foliateSessionRelocationPending = false
		refillDecodedWorkingSet(
			acknowledged.destinationOrdinal,
			"foliate-exact-settlement"
		)
	}

	private fun cancelRelocationsWithDiagnostics(): ReaderPageRelocationDrain =
		cancelRelocationsWithDiagnostics(
			ReaderPageRelocationDiagnosticRejectionReason.QueueInvalidated
		)

	private fun cancelRelocationsWithDiagnostics(
		rejectionReason: ReaderPageRelocationDiagnosticRejectionReason
	): ReaderPageRelocationDrain {
		relocationDispatchTimeout.cancelAll()
		mainHandler.removeCallbacks(browseIdleRelocationDispatch)
		browseIdleRelocationPending = false
		val drained = try {
			relocationGestureCoordinator.cancelAll()
		} finally {
			relocationLiveDispatchCoordinator.releaseAll()
		}
		drained.queued.forEach { request ->
			emitRelocationDiagnostic(
				request,
				ReaderPageRelocationDiagnosticState.Rejected,
				terminal = true,
				rejectionReason = rejectionReason
			)
		}
		return drained
	}

	private fun drainRelocationOwnership(
		reason: String,
		rejectionReason: ReaderPageRelocationDiagnosticRejectionReason =
			ReaderPageRelocationDiagnosticRejectionReason.QueueInvalidated
	) {
		clearRetainedInlineHandoffSnapshot()
		val drained = cancelRelocationsWithDiagnostics(rejectionReason)
		check(relocationGestureCoordinator.reservationCount() == 0)
		check(relocationQueue.reservedCount() == 0)
		check(relocationQueue.queuedCount() == 0)
		if (drained.queued.isNotEmpty() || drained.reservations.isNotEmpty()) {
			Logger.i(
				ReaderPlayLikeCurlFoliateControllerTag,
				"PlayLikeCurl relocation ownership drained " +
					"queued=${drained.queued.size} " +
					"reserved=${drained.reservations.size} reason=$reason"
			)
		}
	}

	fun invalidate(
		reason: String,
		profileRegeneration: Boolean = false,
		relocationRejectionReason: ReaderPageRelocationDiagnosticRejectionReason =
			ReaderPageRelocationDiagnosticRejectionReason.QueueInvalidated
	) {
		confirmedDecklessPassiveAuthority.clear()
		cancelPassiveManifestAuthorityRecovery()
		releaseInitialLivePresentationAuthority()
		storedPageRelocationOrdinal = null
		requestGeneration += 1L
		decodedRefillGeneration += 1L
		failedLivePresentationGeneration = null
		livePresentationRecoveryLoadRequest = null
		latestWhispersyncAnchorReceipt = null
		latestWhispersyncPresentationProof = null
		whispersyncOverlayClearPending = false
		publishedWhispersyncOverlay = null
		retainsRejectedSurfaceInputShield = false
		livePresentationRecoveryRequest.clear()
		decodedRefillCenterOrdinal = null
		deferredDecodedRefillCenterOrdinal = null
		discardDecodedWorkingSetPrefetch("invalidated:$reason")
		deckRecoveryCoordinator.cancelAll()
		repairQaFaultCorrelations.clear()
		publishProtectedWindow(emptyList())
		rasterRepairRequests.clear()
		relocationVisualHandoffCoordinator.cancelForQueueInvalidation()
		drainRelocationOwnership(
			"invalidated:$reason",
			relocationRejectionReason
		)
		updateReadiness(
			textureDeck = ReaderTextureDeckState.Empty,
			pendingTextureDeck = ReaderTextureDeckState.Empty,
			interaction = if (profileRegeneration && hasPreparedDeckBefore) {
				ReaderPageInteractionState.BlockingProfileRegeneration
			} else {
				ReaderPageInteractionState.BlockingInitialPreparation
			},
			reason = "invalidated:$reason"
		)
		hideSurface()
		generationOwners.keys.toList().forEach(surfaceView::releaseDeck)
		deckDiagnosticTracker?.cancelAll()
		generationRoles.clear()
		generationPreparationGenerations.clear()
		preparedDeckGenerations.clear()
		activeDeckGenerationId = null
		activeDeckPreparationGeneration = null
		retryPreparationInProgress = false
		pendingDeckGenerationId = null
		pendingDeckOrdinal = null
		activePages?.obsolete = true
		activePages = null
		preparedPageSets.forEach { pages -> pages.obsolete = true }
		rasterAdapter?.let(::retireRasterAdapter)
		rasterAdapter = null
		foliateRasterLoader = null
		publishRasterProfileEpoch(null)
		requestedProfile = null
		preparedPageSets.toList().forEach(::closeIfUnused)
		Logger.i(ReaderPlayLikeCurlFoliateControllerTag, "PlayLikeCurl invalidated reason=$reason")
	}

	private val destroyFence = ReaderPageControllerDestroyFence(
		scope = teardownScope,
		fenceAdmission = {
			confirmedDecklessPassiveAuthority.clear()
			cancelPassiveManifestAuthorityRecovery()
			releaseInitialLivePresentationAuthority()
				destroyed = true
			enabled = false
			latestWhispersyncAnchorReceipt = null
			latestWhispersyncPresentationProof = null
			whispersyncOverlayClearPending = false
			publishedWhispersyncOverlay = null
			// A pending flow frame sees destroyed and stops; no Choreographer call off the main thread.
			whispersyncFlowClock = null
		},
		advanceGenerations = {
			requestGeneration += 1L
			decodedRefillGeneration += 1L
			decodedRefillCenterOrdinal = null
			deferredDecodedRefillCenterOrdinal = null
			discardDecodedWorkingSetPrefetch("destroyed")
		},
		cancelActiveGesture = {
			cancelActiveGesture(
				ReaderPageLifecycleCancellationReason.HostDestroyed
			)
		},
		cancelRecovery = deckRecoveryCoordinator::cancelAll,
		closeVisualHandoff = relocationVisualHandoffCoordinator::close,
		cancelRelocations = ::cancelRelocationsWithDiagnostics,
		verifyRelocationsDrained = { cancelled ->
			check(relocationGestureCoordinator.reservationCount() == 0)
			check(relocationQueue.reservedCount() == 0)
			check(relocationQueue.queuedCount() == 0)
			logActivationState(
				"teardown-relocations-cancelled",
				"queued=${cancelled.queued.size} " +
					"reserved=${cancelled.reservations.size}"
			)
		},
		markPageSetsObsolete = {
			preparedPageSets.forEach { pages -> pages.obsolete = true }
		},
		hideSurface = ::hideSurface,
		disposeRendererAndOwners = ::disposeRendererAndOwners
	)

	fun destroy(): Deferred<Unit> = destroyFence.start()

	private suspend fun disposeRendererAndOwners() {
		val rendererDisposed = CompletableDeferred<PageSurfaceDisposalResult>()
		try {
			withContext(NonCancellable) {
				var failure: Throwable? = null
				var rendererResult: PageSurfaceDisposalResult? = null
				failure = captureTeardownFailure(
					failure,
					ReaderPageTeardownStage.RendererDisposal
				) {
					surfaceView.disposeForLifecycleOwner { result ->
						check(rendererDisposed.complete(result))
					}
					rendererResult = rendererDisposed.await()
				}
				failure = captureTeardownFailure(
					failure,
					ReaderPageTeardownStage.ControllerWorker
				) {
					mainTerminalExecutor.closeAndJoin()
					check(mainTerminalExecutor.pendingActionCount() == 0) {
						"Controller main-terminal action ownership did not drain"
					}
					check(surfaceView.pendingMainTerminalActionCount == 0) {
						"Renderer main-terminal action ownership did not drain"
					}
				}
				if (rendererResult == null && rendererDisposed.isCompleted) {
					failure = captureTeardownFailure(
						failure,
						ReaderPageTeardownStage.RendererDisposal
					) {
						rendererResult = rendererDisposed.await()
					}
				}
				val terminalRendererResult = rendererResult
				val rendererOwnershipReleased = terminalRendererResult?.ownership?.let { snapshot ->
					snapshot.activeDeckLeases == 0 &&
						snapshot.pendingDeckLeases == 0 &&
						snapshot.releaseInFlightDeckLeases == 0 &&
						snapshot.orphanDeckLeases == 0 &&
						snapshot.textures == 0
				} == true
				if (terminalRendererResult == null) {
					failure = captureTeardownFailure(
						failure,
						ReaderPageTeardownStage.RendererOwnership
					) {
						error("Renderer disposal did not publish terminal ownership")
					}
				} else {
					val rendererSnapshot = terminalRendererResult.ownership
					failure = captureTeardownFailure(
						failure,
						ReaderPageTeardownStage.RendererDisposal,
						terminalRendererResult.failureStage
					) {
						if (!terminalRendererResult.isSuccessful) {
							throw terminalRendererResult.failure
								?: IllegalStateException(
									"Renderer disposal failed without a cause"
								)
						}
					}
					failure = captureTeardownFailure(
						failure,
						ReaderPageTeardownStage.RendererOwnership
					) {
						check(
							rendererSnapshot.activeDeckLeases == 0 &&
								rendererSnapshot.pendingDeckLeases == 0 &&
								rendererSnapshot.releaseInFlightDeckLeases == 0 &&
								rendererSnapshot.orphanDeckLeases == 0 &&
								rendererSnapshot.textures == 0
						) { "Renderer disposal retained authoritative ownership" }
					}
				}

				val strandedGenerations = generationOwners.keys.toList()
				failure = captureTeardownFailure(
					failure,
					ReaderPageTeardownStage.DeckGeneration
				) {
					check(strandedGenerations.isEmpty()) {
						"Renderer disposal left deck generations owned"
					}
				}
				if (rendererOwnershipReleased) {
					strandedGenerations.forEach { generationId ->
						failure = captureTeardownFailure(
							failure,
							ReaderPageTeardownStage.DeckGeneration
						) {
							releaseGeneration(generationId)
						}
					}
				}
				deckDiagnosticTracker?.cancelAll()
				preparedPageSets.toList().forEach { pages ->
					failure = captureTeardownFailure(
						failure,
						ReaderPageTeardownStage.RasterDeck
					) {
						closeIfUnused(pages)
					}
				}
				failure = captureTeardownFailure(
					failure,
					ReaderPageTeardownStage.RasterDeck
				) {
					check(preparedPageSets.isEmpty()) {
						"Renderer disposal left raster decks pinned"
					}
				}

				disposeRasterAdapterOwners(failure)?.let { throw it }
			}
		} finally {
			teardownJob.complete()
		}
	}

	private suspend fun disposeRasterAdapterOwners(
		initialFailure: Throwable?
	): Throwable? {
		var failure = initialFailure
		val adaptersToClose = rasterAdapterOwners.snapshot()
		adaptersToClose.forEach { adapter ->
			failure = captureTeardownFailure(
				failure,
				ReaderPageTeardownStage.RasterAdapter
			) {
				adapter.close()
			}
		}
		failure = captureTeardownFailure(
			failure,
			ReaderPageTeardownStage.ControllerWorker
		) {
			rasterJob.cancelAndJoin()
		}
		adaptersToClose.forEach { adapter ->
			failure = captureTeardownFailure(
				failure,
				ReaderPageTeardownStage.RasterAdapter
			) {
				adapter.closeAndJoin()
			}
		}
		val adapterMetrics = mutableListOf<ReaderPlayLikeCurlRasterResidencyMetrics>()
		adaptersToClose.forEach { adapter ->
			failure = captureTeardownFailure(
				failure,
				ReaderPageTeardownStage.RasterAdapter
			) {
				adapterMetrics += adapter.metrics()
			}
		}
		var budgetMetrics: ReaderPlayLikeCurlRasterResidencyBudgetMetrics? = null
		failure = captureTeardownFailure(
			failure,
			ReaderPageTeardownStage.RasterAdapter
		) {
			budgetMetrics = rasterResidencyBudget.metrics()
		}
		var finalResidency: ReaderPlayLikeCurlRasterResidencyMetrics? = null
		if (adapterMetrics.size == adaptersToClose.size && budgetMetrics != null) {
			failure = captureTeardownFailure(
				failure,
				ReaderPageTeardownStage.RasterAdapter
			) {
				finalResidency = aggregateRasterResidencyMetrics(
					adapterMetrics,
					checkNotNull(budgetMetrics)
				)
			}
		}
		finalResidency?.let { residency ->
			disposedRasterResidencyMetrics = residency
			failure = captureTeardownFailure(
				failure,
				ReaderPageTeardownStage.RasterAdapter
			) {
				check(residency.isDrained()) {
					"Raster adapter ownership did not drain"
				}
			}
		}
		adaptersToClose.forEach { adapter ->
			failure = captureTeardownFailure(
				failure,
				ReaderPageTeardownStage.RasterAdapter
			) {
				check(rasterAdapterOwners.remove(adapter))
				onOwnershipMutated()
			}
		}
		rasterAdapter = null
		activePages = null
		requestedProfile = null
		rasterRetirementFailure?.let { retirementFailure ->
			failure = captureTeardownFailure(
				failure,
				ReaderPageTeardownStage.RasterAdapter
			) {
				throw retirementFailure
			}
		}
		return failure
	}

	suspend fun destroyAndJoin() {
		destroy().await()
	}

	fun rasterResidencyMetrics(): ReaderPlayLikeCurlRasterResidencyMetrics =
		disposedRasterResidencyMetrics
			?: aggregateRasterResidencyMetrics(
				rasterAdapterOwners.snapshot().map { adapter ->
					adapter.metrics()
				},
				rasterResidencyBudget.metrics()
			)

	fun diagnosticRasterGeneration(): Long = bundleSource.currentGeneration()

	fun diagnosticTextureGeneration(): Long = activeDeckGenerationId ?: -1L

	fun applicationOwnershipMetrics(): ReaderPlayLikeCurlControllerOwnershipMetrics =
		ReaderPlayLikeCurlControllerOwnershipMetrics(
			rasterResidency = rasterResidencyMetrics(),
			pendingVisualCallbacks =
				relocationVisualHandoffCoordinator.pendingCallbackCount() +
					relocationDispatchTimeout.pendingCallbackCount() +
					inlineRasterShield.pendingCallbackCount(),
			pendingVisualCallbackLimit =
				relocationVisualHandoffCoordinator.pendingCallbackLimit() +
					relocationDispatchTimeout.pendingCallbackLimit +
					inlineRasterShield.pendingCallbackLimit,
			relocation = relocationQueue.ownershipSnapshot()
		)

	override fun requestOwnershipSnapshot(
		onResult: (ReaderPageRendererOwnershipResult) -> Unit
	) {
		surfaceView.requestOwnershipSnapshot { result ->
			if (result.status != PageSurfaceOwnershipResult.Status.AVAILABLE) {
				onResult(ReaderPageRendererOwnershipResult.Unavailable(result.status))
				return@requestOwnershipSnapshot
			}
			val snapshot = checkNotNull(result.snapshot) {
				"Available renderer ownership result omitted its snapshot"
			}
			onResult(
				ReaderPageRendererOwnershipResult.Available(
					ReaderPageRendererOwnershipSnapshot(
						activeDeckLeases = snapshot.activeDeckLeases,
						activeDeckLeaseLimit = snapshot.activeDeckLeaseLimit,
						pendingDeckLeases = snapshot.pendingDeckLeases,
						pendingDeckLeaseLimit = snapshot.pendingDeckLeaseLimit,
						releaseInFlightDeckLeases = snapshot.releaseInFlightDeckLeases,
						releaseInFlightDeckLeaseLimit =
							snapshot.releaseInFlightDeckLeaseLimit,
						orphanDeckLeases = snapshot.orphanDeckLeases,
						orphanDeckLeaseLimit = snapshot.orphanDeckLeaseLimit,
						rendererTextures = snapshot.textures,
						rendererTextureLimit = snapshot.textureLimit,
						pendingCallbacks = surfaceView.pendingCallbackCount,
						pendingCallbackLimit = surfaceView.pendingCallbackLimit
					)
				)
			)
		}
	}

	override fun setCallbackCapacityListener(listener: () -> Unit) {
		check(ownershipCapacityListener == null) {
			"Renderer ownership capacity listener is already registered"
		}
		val runnable = Runnable(listener)
		ownershipCapacityListener = listener
		ownershipCapacityRunnable = runnable
		surfaceView.setOwnershipCallbackCapacityListener(runnable)
	}

	override fun clearCallbackCapacityListener(listener: () -> Unit) {
		if (ownershipCapacityListener !== listener) return
		val runnable = checkNotNull(ownershipCapacityRunnable)
		surfaceView.clearOwnershipCallbackCapacityListener(runnable)
		ownershipCapacityListener = null
		ownershipCapacityRunnable = null
	}

	private fun aggregateRasterResidencyMetrics(
		metrics: List<ReaderPlayLikeCurlRasterResidencyMetrics>,
		budget: ReaderPlayLikeCurlRasterResidencyBudgetMetrics
	): ReaderPlayLikeCurlRasterResidencyMetrics {
		check(metrics.sumOf { it.residentEntries } == budget.residentEntries) {
			"Adapter entries differ from shared residency ownership"
		}
		return ReaderPlayLikeCurlRasterResidencyMetrics(
			residentEntries = budget.residentEntries,
			uniqueDecodedBitmaps = metrics.sumOf { it.uniqueDecodedBitmaps },
			residentEntryLimit = budget.residentEntryLimit,
			uniqueDecodedBitmapLimit = metrics.sumOf { it.uniqueDecodedBitmapLimit },
			peakResidentEntries = budget.peakResidentEntries,
			peakUniqueDecodedBitmaps = metrics.sumOf { it.peakUniqueDecodedBitmaps },
			pinnedEntries = metrics.sumOf { it.pinnedEntries },
			activePreparationWorkers = metrics.sumOf { it.activePreparationWorkers },
			activeMaterializationWorkers = metrics.sumOf { it.activeMaterializationWorkers },
			pendingValueReleases = metrics.sumOf { it.pendingValueReleases },
			evictedEntries = metrics.sumOf { it.evictedEntries },
			releasedEntries = metrics.sumOf { it.releasedEntries }
		)
	}

	private suspend fun captureTeardownFailure(
		current: Throwable?,
		stage: ReaderPageTeardownStage,
		rendererStage: PageSurfaceDisposalStage? = null,
		action: suspend () -> Unit
	): Throwable? = try {
		readerPageTeardownStage(stage, rendererStage, action)
		current
	} catch (next: Throwable) {
		if (current == null) next
		else current.apply {
			if (next !== current) addSuppressed(next)
		}
	}

	private suspend fun <T> awaitRasterPreparation(
		preparation: Deferred<T>
	): Result<T> = try {
		Result.success(preparation.await())
	} catch (cancelled: CancellationException) {
		throw cancelled
	} catch (failure: Throwable) {
		Result.failure(failure)
	}

	private fun signalRasterCapacityAvailable(): Boolean {
		if (destroyed) return true
		if (!rasterCapacityRefreshPosted.compareAndSet(false, true)) return true
		val accepted = mainHandler.post {
			rasterCapacityRefreshPosted.set(false)
			if (!destroyed) refreshPreparedDeck()
		}
		if (!accepted) {
			rasterCapacityRefreshPosted.set(false)
			updateReadiness(
				interaction = ReaderPageInteractionState.Failed,
				reason = "capacity-dispatch-rejected"
			)
		}
		return accepted
	}

	private fun ReaderPlayLikeCurlRasterResidencyMetrics.isDrained(): Boolean =
		residentEntries == 0 &&
			uniqueDecodedBitmaps == 0 &&
			pinnedEntries == 0 &&
			activePreparationWorkers == 0 &&
			activeMaterializationWorkers == 0 &&
			pendingValueReleases == 0

	private fun recordRasterRetirementFailure(failure: Throwable) {
		val first = rasterRetirementFailure
		if (first == null) rasterRetirementFailure = failure
		else if (failure !== first) first.addSuppressed(failure)
	}

	private fun retireRasterAdapter(
		adapter: ReaderPlayLikeCurlRasterAdapter<ReaderPlayLikeCurlRasterImage>
	) {
		adapter.close()
		rasterScope.launch {
			val joinResult = runCatching { adapter.closeAndJoin() }
			val metricsResult = runCatching { adapter.metrics() }
			withContext(Dispatchers.Main.immediate) {
				val metrics = metricsResult.getOrNull()
				val drained = metrics?.let { current -> current.isDrained() } == true
				if (drained) {
					check(rasterAdapterOwners.remove(adapter))
					onOwnershipMutated()
					if (!destroyed) refreshPreparedDeck()
				}

				val failure = joinResult.exceptionOrNull()
					?: metricsResult.exceptionOrNull()
					?: if (!drained) {
						IllegalStateException(
							"Retiring raster adapter retained ownership"
						)
					} else {
						null
					}
				if (failure != null) {
					recordRasterRetirementFailure(failure)
					logActivationState(
						"adapter-retirement-failed",
						if (drained) "owner-released" else "owner-retained"
					)
					if (!destroyed) {
						updateReadiness(
							interaction = ReaderPageInteractionState.Failed,
							reason = "adapter-retirement-failed"
						)
					}
				}
			}
		}
	}

	private fun createRasterAdapter(
		profile: ReaderPlayLikeCurlRasterProfile
	): ReaderPlayLikeCurlRasterAdapter<ReaderPlayLikeCurlRasterImage> {
		val loader = ReaderPlayLikeCurlFoliateRasterLoader(
			bundleSource = bundleSource,
			profile = profile,
			webViewProvider = webViewProvider,
			referenceSnapshotProvider = {
				val preferred = profile.sourcePageIndex(currentOrdinal)
				bundleSource.retainedReferenceSnapshot(
					preferred,
					profile.transitionKind()
				)
			},
			diagnostics = diagnostics,
			qaFaultRegistry = qaFaultRegistry,
			qaMissTargetOrdinalProvider = { currentOrdinal },
			onMissingRaster = { sourcePageIndex ->
				requestRasterRepair(sourcePageIndex, profile)
			},
			onQaMissingRaster = { sourcePageIndex, correlation ->
				requestRasterRepair(
					sourcePageIndex = sourcePageIndex,
					profile = profile,
					qaFaultCorrelation = correlation
				)
			}
		)
		return ReaderPlayLikeCurlRasterAdapter(
			scope = rasterScope,
			loader = loader,
			rendererDeckLeaseLimit = surfaceView.deckLeaseLimit,
			residencyBudget = rasterResidencyBudget,
			onCapacityAvailable = ::signalRasterCapacityAvailable,
			acquisitionInterceptor = loader::consumeQaMiss,
			publicationDispatcher = Dispatchers.Main.immediate,
			onOwnershipMutated = onOwnershipMutated,
			release = { image ->
				if (!image.bitmap.isRecycled) image.bitmap.recycle()
			}
		).also {
			foliateRasterLoader = loader
		}
	}

	private fun createRasterAdapterOrDefer(
		profile: ReaderPlayLikeCurlRasterProfile
	): ReaderPlayLikeCurlRasterAdapter<ReaderPlayLikeCurlRasterImage>? {
		if (rasterAdapterOwners.size == rasterAdapterOwners.ownerLimit) {
			logActivationState("refresh-gated", "adapter-owner-capacity")
			return null
		}
		val adapter = createRasterAdapter(profile)
		check(rasterAdapterOwners.tryAdd(adapter)) {
			"Raster adapter owner capacity changed during main-thread admission"
		}
		onOwnershipMutated()
		rasterAdapter = adapter
		return adapter
	}

	private fun isAwaitingAuthoritativeRelocation(): Boolean =
		relocationQueue.queuedCount() > 0 && currentWebViewOrdinal != currentOrdinal

	private fun recoveredDeckWouldSupersedeInFlightRelocation(): Boolean =
		readerRecoveredDeckDefersForInFlightRelocation(
			relocationQueue = relocationQueue,
			activeDeckGenerationId = activeDeckGenerationId,
			hasPreparedActiveDeck = hasPreparedActiveDeckOwnership()
		)

	private fun refreshPreparedDeck(planRetryAttempt: Int = 0) {
		val gate = when {
			!enabled -> "disabled"
			!attached -> "host-detached"
			destroyed -> "destroyed"
			settlementMutationFence.deferRefreshIfBlocked(activeGestureId) ->
				"gesture-deck-mutation"
			isAwaitingAuthoritativeRelocation() -> "awaiting-authoritative-relocation"
			!capabilitiesAvailable -> "capabilities-unavailable"
			!authoritativeLocationReady -> "authoritative-location-unavailable"
			hostLayoutMutationInFlight -> "settings-mutation-in-flight"
			preparationBlocksDeck() -> "preparation-in-progress"
			// #75: the stored-page refill already rebuilds the deck for this page; a refresh would
			// advance requestGeneration, void the refill's publication fence and force re-preparation.
			storedPageRelocationOrdinal == currentOrdinal -> "stored-page-relocation-in-flight"
			else -> null
		}
		if (gate != null) {
			logActivationState("refresh-gated", gate)
			return
		}
		val webView = webViewProvider()?.takeIf { it.isAttachedToWindow }
		if (webView == null) {
			logActivationState("refresh-gated", "webview-unavailable")
			return
		}
		val expectedCenterOrdinal = currentOrdinal
		val expectedTurnVersion = committedTurnVersion
		val request = ++requestGeneration
		val centerExpression = expectedCenterOrdinal.toString()
		logActivationState("refresh-requested", "request=$request center=$centerExpression")
		val planRequestedAtNanos = System.nanoTime()
		webView.evaluateJavascript(
			"JSON.stringify(window.NavicReaderBridge?.pageTurnRasterPreparationPlan?.(" +
				"$centerExpression) ?? null)"
		) { encoded ->
			Logger.i(
				ReaderPlayLikeCurlFoliateControllerTag,
				"refresh plan returned request=$request " +
					"elapsedMs=${(System.nanoTime() - planRequestedAtNanos) / 1_000_000L}"
			)
			if (!isRequestActive(request, webView)) {
				logActivationState("refresh-gated", "stale-request=$request")
				return@evaluateJavascript
			}
			if (settlementMutationFence.deferRefreshIfBlocked(activeGestureId)) {
				logActivationState("refresh-gated", "gesture-deck-mutation-after-plan")
				return@evaluateJavascript
			}
			if (isAwaitingAuthoritativeRelocation()) {
				logActivationState("refresh-gated", "relocation-drift-after-plan")
				return@evaluateJavascript
			}
			if (
				committedTurnVersion != expectedTurnVersion ||
				currentOrdinal != expectedCenterOrdinal
			) {
				logActivationState("refresh-gated", "stale-turn-request=$request")
				return@evaluateJavascript
			}
			if (preparationBlocksDeck()) {
				logActivationState("refresh-gated", "preparation-in-progress-after-plan")
				return@evaluateJavascript
			}
			if (hostLayoutMutationInFlight) {
				logActivationState("refresh-gated", "settings-mutation-in-flight-after-plan")
				return@evaluateJavascript
			}
			val plan = readerPageRasterPreparationPlan(encoded)
			if (plan == null) {
				logActivationState(
					"refresh-gated",
					"preparation-plan-unavailable attempt=$planRetryAttempt"
				)
				if (planRetryAttempt == 0) {
					webView.postVisualStateCallback(
						request,
						object : WebView.VisualStateCallback() {
							override fun onComplete(requestId: Long) {
								if (isRequestActive(request, webView)) {
									refreshPreparedDeck(planRetryAttempt = 1)
								}
							}
						}
					)
				} else {
					onProfileBootstrapFailed()
				}
				return@evaluateJavascript
			}
			currentOrdinal = plan.centerPageIndex
			val orientation = if (plan.layoutMode == "spread") {
				ReaderPlayLikeCurlOrientation.Landscape
			} else {
				ReaderPlayLikeCurlOrientation.Portrait
			}
			val profile = ReaderPlayLikeCurlRasterProfile(
				sourceIdentity = "${webView.url.orEmpty()}#$snapshotKey",
				orientation = orientation,
				quality = bitmapQuality,
				pageCount = plan.pageCount,
				readerDirection = plan.readerDirection,
				rasterGeneration = bundleSource.currentGeneration()
			)
			prepareProfile(request, profile, plan.centerPageIndex)
		}
	}

	private fun gateForDecodedWorkingSetRefill(
		profile: ReaderPlayLikeCurlRasterProfile,
		destinationWindow: List<Int>
	) {
		val pages = activePages
		if (
			pages?.profile == profile &&
			pages.deck.pageIndices.containsAll(destinationWindow)
		) {
			return
		}
		updateReadiness(
			interaction = ReaderPageInteractionState.RefillingWorkingSet,
			reason = "decoded-refill-required:$currentOrdinal"
		)
	}

	private fun reserveNextDecodedWorkingSet() {
		if (
			activeGestureId != null ||
			decodedWorkingSetPrefetch != null ||
			!enabled ||
			!attached ||
			destroyed
		) {
			return
		}
		val profile = requestedProfile ?: return
		val pages = activePages?.takeIf { prepared -> prepared.profile == profile } ?: return
		val targetOrdinal = readerPlayLikeCurlSettlementTargetOrdinal(
			currentOrdinal = currentOrdinal,
			pageCount = profile.pageCount,
			pageChange = PageChange.NEXT
		) ?: return
		if (pages.deck.pageIndices.containsAll(profile.preparedPageIndices(targetOrdinal))) return
		startDecodedWorkingSetPrefetch(null, targetOrdinal)
	}

	private fun prefetchDecodedWorkingSet(gestureId: Long, targetOrdinal: Int) {
		val existing = decodedWorkingSetPrefetch
		if (
			existing != null &&
			activeGestureId == gestureId &&
			!existing.committed &&
			existing.gestureId == null &&
			existing.preparation.isActive &&
			existing.sourceOrdinal == currentOrdinal &&
			existing.targetOrdinal == targetOrdinal &&
			existing.publicationFence.isCurrent()
		) {
			existing.gestureId = gestureId
			logActivationState(
				event = "decoded-prefetch-attached",
				detail = "gestureId=$gestureId target=$targetOrdinal"
			)
			return
		}
		discardDecodedWorkingSetPrefetch("superseded")
		startDecodedWorkingSetPrefetch(gestureId, targetOrdinal)
	}

	private fun startDecodedWorkingSetPrefetch(gestureId: Long?, targetOrdinal: Int) {
		val profile = requestedProfile ?: return
		val adapter = rasterAdapter ?: return
		val pages = activePages ?: return
		val foliateSessionId = currentFoliateSessionId ?: return
		if (
			activeGestureId != gestureId ||
			pages.profile != profile ||
			targetOrdinal == currentOrdinal
		) {
			return
		}
		val pageIndices = profile.preparedPageIndices(targetOrdinal)
		if (pages.deck.pageIndices.containsAll(pageIndices)) return
		val prefetch = PendingDecodedWorkingSetPrefetch(
			gestureId = gestureId,
			sourceOrdinal = currentOrdinal,
			targetOrdinal = targetOrdinal,
			foliateSessionId = foliateSessionId,
			profile = profile,
			expectedRequestGeneration = requestGeneration,
			expectedCommittedTurnVersion = committedTurnVersion,
			sourceProtectedWindowVersion = protectedWindowVersion,
			sourceProtectedWindow = currentProtectedWindow.toList(),
			pageIndices = pageIndices
		)
		prefetch.publicationFence = ReaderPlayLikeCurlRasterPublicationFence {
			isDecodedWorkingSetPrefetchCurrent(prefetch)
		}
		prefetch.preparation = adapter.prepare(
			profile = profile,
			pageIndices = pageIndices,
			publicationFence = prefetch.publicationFence,
			missingRasterPolicy = if (gestureId == null) {
				ReaderPlayLikeCurlMissingRasterPolicy.CacheOnly
			} else {
				ReaderPlayLikeCurlMissingRasterPolicy.RequestRepair
			}
		)
		adapter.updateProtectedPageIndices(profile, prefetch.sourceProtectedWindow)
		decodedWorkingSetPrefetch = prefetch
		observeIdleDecodedWorkingSetReserve(prefetch)
		logActivationState(
			event = "decoded-prefetch-started",
			detail = "gestureId=$gestureId target=$targetOrdinal"
		)
	}

	private fun observeIdleDecodedWorkingSetReserve(
		prefetch: PendingDecodedWorkingSetPrefetch
	) {
		rasterScope.launch {
			val preparationResult = awaitRasterPreparation(prefetch.preparation)
			withContext(Dispatchers.Main.immediate) {
				val deck = preparationResult.getOrNull()
				if (decodedWorkingSetPrefetch !== prefetch) {
					if (!prefetch.transferredToRefill) deck?.close()
					return@withContext
				}
				if (prefetch.gestureId != null || prefetch.committed) return@withContext
				decodedWorkingSetPrefetch = null
				prefetch.publicationAllowed = false
				deck?.close()
				rasterAdapter?.updateProtectedPageIndices(
					prefetch.profile,
					currentProtectedWindow
				)
				logActivationState(
					event = "decoded-reserve-completed",
					detail = "target=${prefetch.targetOrdinal} available=${deck != null}"
				)
			}
		}
	}

	private fun commitDecodedWorkingSetPrefetch(
		gestureId: Long,
		targetOrdinal: Int,
		destinationWindow: List<Int>
	) {
		val prefetch = decodedWorkingSetPrefetch ?: return
		if (
			prefetch.gestureId != gestureId ||
			prefetch.targetOrdinal != targetOrdinal ||
			prefetch.pageIndices != destinationWindow ||
			prefetch.committed
		) {
			discardDecodedWorkingSetPrefetch("commit-mismatch", gestureId)
			return
		}
		prefetch.committed = true
		if (!prefetch.publicationFence.isCurrent()) {
			discardDecodedWorkingSetPrefetch("commit-fence-expired", gestureId)
		}
	}

	private fun takeCommittedDecodedWorkingSetPrefetch(
		profile: ReaderPlayLikeCurlRasterProfile,
		centerOrdinal: Int,
		pageIndices: List<Int>
	): PendingDecodedWorkingSetPrefetch? {
		val prefetch = decodedWorkingSetPrefetch ?: return null
		if (
			!prefetch.committed ||
			prefetch.profile != profile ||
			prefetch.targetOrdinal != centerOrdinal ||
			prefetch.pageIndices != pageIndices ||
			!prefetch.publicationFence.isCurrent()
		) {
			discardDecodedWorkingSetPrefetch("refill-mismatch")
			return null
		}
		prefetch.transferredToRefill = true
		decodedWorkingSetPrefetch = null
		return prefetch
	}

	private fun discardDecodedWorkingSetPrefetch(
		reason: String,
		gestureId: Long? = null
	) {
		val prefetch = decodedWorkingSetPrefetch ?: return
		if (gestureId != null && prefetch.gestureId != gestureId) return
		decodedWorkingSetPrefetch = null
		prefetch.publicationAllowed = false
		prefetch.preparation.cancel()
		rasterScope.launch(start = CoroutineStart.UNDISPATCHED) {
			val deck = runCatching { prefetch.preparation.await() }.getOrNull()
			deck?.close()
		}
		logActivationState(
			event = "decoded-prefetch-discarded",
			detail = "gestureId=${prefetch.gestureId} reason=$reason"
		)
	}

	private fun isDecodedWorkingSetPrefetchCurrent(
		prefetch: PendingDecodedWorkingSetPrefetch
	): Boolean {
		if (
			!prefetch.publicationAllowed ||
			destroyed ||
			!enabled ||
			currentFoliateSessionId != prefetch.foliateSessionId ||
			requestedProfile != prefetch.profile ||
			bundleSource.currentGeneration() != prefetch.profile.rasterGeneration
		) {
			return false
		}
		return if (!prefetch.committed) {
			requestGeneration == prefetch.expectedRequestGeneration &&
				(prefetch.gestureId == null || activeGestureId == prefetch.gestureId) &&
				currentOrdinal == prefetch.sourceOrdinal &&
				committedTurnVersion == prefetch.expectedCommittedTurnVersion &&
				protectedWindowVersion == prefetch.sourceProtectedWindowVersion &&
				currentProtectedWindow == prefetch.sourceProtectedWindow
		} else {
			currentOrdinal == prefetch.targetOrdinal &&
				committedTurnVersion ==
					Math.incrementExact(prefetch.expectedCommittedTurnVersion) &&
				currentProtectedWindow == prefetch.pageIndices
		}
	}

	/**
	 * #75: a jump (search, TOC, link) inside the prepared profile keeps the profile and its raster
	 * adapter: the deck is rebuilt around [ordinal] from the stored pages without the preparation
	 * screen. False when that is not possible; a destination without stored pages falls back to
	 * the full re-preparation ([fallBackFromStoredPageRelocation]).
	 */
	private fun relocateToStoredPages(ordinal: Int): Boolean {
		if (
			!enabled ||
			destroyed ||
			activeGestureId != null ||
			requestedProfile == null ||
			rasterAdapter == null ||
			relocationQueue.occupiedCount() != 0 ||
			failedLivePresentationGeneration != null ||
			livePresentationRecoveryRequest.pending ||
			!hasUsablePreparedActiveDeck()
		) {
			return false
		}
		discardDecodedWorkingSetPrefetch("stored-page-relocation")
		hideSurface()
		generationOwners.keys.toList().forEach(::releaseRendererOwnedGeneration)
		decodedRefillCenterOrdinal = null
		deferredDecodedRefillCenterOrdinal = null
		storedPageRelocationOrdinal = ordinal
		updateReadiness(
			textureDeck = ReaderTextureDeckState.Preparing,
			pendingTextureDeck = ReaderTextureDeckState.Empty,
			interaction = ReaderPageInteractionState.RefillingWorkingSet,
			reason = "stored-page-relocation:$ordinal"
		)
		refillDecodedWorkingSet(ordinal, "stored-page-relocation")
		return true
	}

	private fun fallBackFromStoredPageRelocation(centerOrdinal: Int): Boolean {
		// Once a deck is submitted the relocation is presented; a later miss is ordinary.
		if (storedPageRelocationOrdinal != centerOrdinal || activeDeckGenerationId != null) return false
		storedPageRelocationOrdinal = null
		decodedRefillCenterOrdinal = null
		logActivationState("stored-page-relocation-fallback", "center=$centerOrdinal")
		if (preparationPhase == ReaderPagePreparationPhase.Preparing && !backgroundPreparationInProgress) {
			// The preparation controller is already preparing the destination (chapter entry).
			// Invalidating would cancel its in-flight WebView capture and start over (tablet
			// v1.6.40: +2.4 s). Drop the working set; the deck is rebuilt when it releases.
			activePages?.let { pages ->
				pages.obsolete = true
				closeIfUnused(pages)
			}
			activePages = null
			updateReadiness(
				textureDeck = ReaderTextureDeckState.Preparing,
				pendingTextureDeck = ReaderTextureDeckState.Empty,
				interaction = blockingPreparationState(),
				reason = "stored-page-relocation-awaits-preparation:$centerOrdinal"
			)
			return true
		}
		invalidate("external-page-relocation")
		if (enabled) onRequestPrewarm()
		return true
	}

	private fun refillDecodedWorkingSet(centerOrdinal: Int, reason: String) {
		val profile = requestedProfile ?: return
		val adapter = rasterAdapter ?: return
		val pageIndices = profile.preparedPageIndices(centerOrdinal)
		publishProtectedWindow(pageIndices)
		val pages = activePages
		if (
			pages?.profile == profile &&
			pages.centerOrdinal == centerOrdinal &&
			pages.deck.pageIndices.containsAll(pageIndices)
		) {
			discardDecodedWorkingSetPrefetch("refill-window-ready")
			return
		}
		if (decodedRefillCenterOrdinal == centerOrdinal) {
			discardDecodedWorkingSetPrefetch("refill-already-active")
			return
		}
		val prefetch = takeCommittedDecodedWorkingSetPrefetch(
			profile = profile,
			centerOrdinal = centerOrdinal,
			pageIndices = pageIndices
		)
		val publicationFence = prefetch?.publicationFence ?: rasterPublicationFence(
			profile = profile,
			centerOrdinal = centerOrdinal,
			protectedWindow = pageIndices,
			expectedRequestGeneration = requestGeneration
		)
		deferredDecodedRefillCenterOrdinal = null
		val refill = ++decodedRefillGeneration
		decodedRefillCenterOrdinal = centerOrdinal
		if (hasPreparedActiveDeckOwnership()) {
			updateReadiness(
				interaction = ReaderPageInteractionState.RefillingWorkingSet,
				reason = "decoded-refill-started:$refill"
			)
		}
		val startedAtNanos = System.nanoTime()
		logActivationState(
			event = "decoded-refill-started",
			detail = "refill=$refill center=$centerOrdinal reason=$reason " +
				"pages=${pageIndices.joinToString(",")}"
		)
		val preparation = prefetch?.preparation ?: adapter.prepare(
			profile = profile,
			pageIndices = pageIndices,
			publicationFence = publicationFence
		)
		teardownScope.launch {
			val preparationResult = awaitRasterPreparation(preparation)
			withContext(NonCancellable + Dispatchers.Main.immediate) {
				val failure = preparationResult.exceptionOrNull()
				if (failure != null) {
					prefetch?.publicationAllowed = false
					if (refill == decodedRefillGeneration) {
						if (fallBackFromStoredPageRelocation(centerOrdinal)) return@withContext
						decodedRefillCenterOrdinal = null
						Logger.e(
							ReaderPlayLikeCurlFoliateControllerTag,
							"Decoded refill failed " +
								"failureClass=${failure::class.simpleName ?: "unknown"}"
						)
						if (activeDeckGenerationId != null) {
							updateReadiness(
								interaction = preparedInteractionState(),
								reason = "decoded-refill-failed-fallback:$refill"
							)
						}
						if (activeDeckGenerationId == null) {
							updateReadiness(
								textureDeck = ReaderTextureDeckState.Failed,
								interaction = ReaderPageInteractionState.Failed,
								reason = "decoded-refill-failed:$refill"
							)
						}
					}
					return@withContext
				}
				val deck = preparationResult.getOrNull()
				if (
					deck == null ||
					refill != decodedRefillGeneration ||
					!enabled ||
					destroyed ||
					requestedProfile != profile ||
					!publicationFence.isCurrent()
				) {
					prefetch?.publicationAllowed = false
					deck?.close()
					val isCurrentRefill = refill == decodedRefillGeneration
					if (isCurrentRefill && fallBackFromStoredPageRelocation(centerOrdinal)) {
						return@withContext
					}
					val waitsForPreparation =
						deck == null &&
							isCurrentRefill &&
							activeDeckGenerationId != null &&
							preparationPhase == ReaderPagePreparationPhase.Preparing &&
							!backgroundPreparationInProgress &&
							currentOrdinal == centerOrdinal
					val needsCurrentWindowRetry =
						isCurrentRefill &&
							activeDeckGenerationId != null &&
							enabled &&
							!destroyed &&
							requestedProfile == profile &&
							currentOrdinal == centerOrdinal &&
							!hasDecodedWorkingSetForCurrentOrdinal()
					if (isCurrentRefill) decodedRefillCenterOrdinal = null
					if (waitsForPreparation) {
						deferredDecodedRefillCenterOrdinal = centerOrdinal
						updateReadiness(
							interaction = ReaderPageInteractionState.RefillingWorkingSet,
							reason = "decoded-refill-awaiting-preparation:$refill"
						)
					} else if (deck == null && needsCurrentWindowRetry) {
						deferredDecodedRefillCenterOrdinal = centerOrdinal
						updateReadiness(
							interaction = ReaderPageInteractionState.RefillingWorkingSet,
							reason = "decoded-refill-awaiting-raster:$refill"
						)
					} else if (deck != null && needsCurrentWindowRetry) {
						scheduleDecodedWorkingSetRefillRetry(
							profile = profile,
							centerOrdinal = centerOrdinal,
							refill = refill
						)
					} else if (isCurrentRefill && activeDeckGenerationId != null) {
						updateReadiness(
							interaction = preparedInteractionState(),
							reason = "decoded-refill-deferred-fallback:$refill"
						)
					}
					if (deck == null && isCurrentRefill) {
						logActivationState(
							event = "decoded-refill-deferred",
							detail = "refill=$refill center=$centerOrdinal reason=$reason"
						)
					}
					return@withContext
				}
				prefetch?.publicationAllowed = false
				decodedRefillCenterOrdinal = null
				deferredDecodedRefillCenterOrdinal = null
				activePages?.let { previous ->
					if (previous.generations.isEmpty()) {
						previous.obsolete = true
						closeIfUnused(previous)
					}
				}
				val replacement = PreparedPages(profile, deck, centerOrdinal)
				preparedPageSets += replacement
				activePages = replacement
				updateReadiness(
					interaction = preparedInteractionState(),
					reason = "decoded-refill-completed:$refill"
				)
				// Readiness may not change (Ready -> Ready), so wake the swipes queued behind the refill.
				if (queuedDeferredSwipes.isNotEmpty()) {
					mainHandler.post { replayDeferredSwipeIfReady() }
				}
				logActivationState(
					event = "decoded-refill-completed",
					detail = "refill=$refill center=$centerOrdinal reason=$reason " +
						"pages=${pageIndices.joinToString(",")} " +
						"elapsedMillis=${elapsedMillis(startedAtNanos)}"
				)
				if (activeDeckGenerationId == null) {
					currentOrdinal = centerOrdinal.coerceIn(0, profile.pageCount - 1)
					val storedRelocation = storedPageRelocationOrdinal == centerOrdinal
					updateReadiness(
						textureDeck = ReaderTextureDeckState.Preparing,
						// #75: a jump onto stored pages never shows the preparation screen.
						interaction = if (storedRelocation) {
							ReaderPageInteractionState.RefillingWorkingSet
						} else {
							blockingPreparationState()
						},
						reason = "decoded-repair-submitting:$refill"
					)
					submitLibraryDeck(
						pages = replacement,
						ordinal = currentOrdinal,
						role = ReaderDeckSubmissionRole.Active
					)
				}
				reserveNextDecodedWorkingSet()
			}
		}
	}

	private fun scheduleDecodedWorkingSetRefillRetry(
		profile: ReaderPlayLikeCurlRasterProfile,
		centerOrdinal: Int,
		refill: Long
	) {
		deferredDecodedRefillCenterOrdinal = centerOrdinal
		updateReadiness(
			interaction = ReaderPageInteractionState.RefillingWorkingSet,
			reason = "decoded-refill-fence-retry-scheduled:$refill"
		)
		val posted = mainHandler.post {
			if (
				decodedRefillGeneration != refill ||
				deferredDecodedRefillCenterOrdinal != centerOrdinal
			) {
				return@post
			}
			deferredDecodedRefillCenterOrdinal = null
			if (
				!destroyed &&
				enabled &&
				requestedProfile == profile &&
				currentOrdinal == centerOrdinal &&
				decodedRefillCenterOrdinal == null &&
				!hasDecodedWorkingSetForCurrentOrdinal()
			) {
				refillDecodedWorkingSet(
					centerOrdinal,
					"decoded-refill-fence-retry:$refill"
				)
			}
		}
		if (
			!posted &&
			decodedRefillGeneration == refill &&
			deferredDecodedRefillCenterOrdinal == centerOrdinal
		) {
			deferredDecodedRefillCenterOrdinal = null
		}
	}

	/** Raster adapter leaf ordinals for the Foliate ordinal [centerOrdinal]. */
	private fun ReaderPlayLikeCurlRasterProfile.preparedPageIndices(
		centerOrdinal: Int
	): List<Int> = readerPlayLikeCurlPreparedPageIndices(
		orientation = orientation,
		currentOrdinal = centerOrdinal,
		pageCount = pageCount
	)

	/** Resolves a raster adapter leaf ordinal, never a Foliate ordinal. */
	private fun ReaderPlayLikeCurlRasterProfile.pageRequest(
		logicalOrdinal: Int
	): ReaderPlayLikeCurlFoliatePageRequest = readerPlayLikeCurlFoliatePageRequest(
		orientation = orientation,
		readerDirection = readerDirection,
		logicalOrdinal = logicalOrdinal,
		pageCount = pageCount
	)

	/** Snapshot index of a Foliate ordinal: a portrait page or a whole landscape spread. */
	private fun ReaderPlayLikeCurlRasterProfile.sourcePageIndex(
		foliateOrdinal: Int
	): Int = readerPlayLikeCurlSourcePageIndex(foliateOrdinal, pageCount)

	private fun ReaderPlayLikeCurlRasterProfile.transitionKind(): ReaderPageTurnTransitionKind =
		when (orientation) {
			ReaderPlayLikeCurlOrientation.Portrait ->
				ReaderPageTurnTransitionKind.PortraitSlide
			ReaderPlayLikeCurlOrientation.Landscape ->
				ReaderPageTurnTransitionKind.LandscapeSpreadSlide
		}

	private fun rasterPublicationFence(
		profile: ReaderPlayLikeCurlRasterProfile,
		centerOrdinal: Int,
		protectedWindow: List<Int>,
		expectedRequestGeneration: Long
	): ReaderPlayLikeCurlRasterPublicationFence {
		val expectedTurnVersion = committedTurnVersion
		val expectedWindowVersion = protectedWindowVersion
		val expectedWindow = protectedWindow.toList()
		return ReaderPlayLikeCurlRasterPublicationFence {
			!destroyed &&
				enabled &&
				requestedProfile == profile &&
				bundleSource.currentGeneration() == profile.rasterGeneration &&
				requestGeneration == expectedRequestGeneration &&
				currentOrdinal == centerOrdinal &&
				committedTurnVersion == expectedTurnVersion &&
				protectedWindowVersion == expectedWindowVersion &&
				currentProtectedWindow == expectedWindow
		}
	}

	private fun publishProtectedWindow(window: List<Int>): Long {
		val immutableWindow = window.toList()
		val version = if (currentProtectedWindow != immutableWindow) {
			Math.incrementExact(protectedWindowVersion)
		} else {
			protectedWindowVersion
		}
		applyProtectedWindow(immutableWindow, version)
		return protectedWindowVersion
	}

	private fun applyProtectedWindow(window: List<Int>, version: Long) {
		currentProtectedWindow = window
		protectedWindowVersion = version
		requestedProfile?.let { profile ->
			rasterAdapter?.updateProtectedPageIndices(profile, window)
		}
		publishProtectedRasterOrdinals(window)
	}

	private fun publishProtectedRasterOrdinals(logicalOrdinals: List<Int>) {
		val profile = requestedProfile
		val sourcePageIndices = if (profile == null) {
			emptySet()
		} else {
			readerPlayLikeCurlProtectedSourcePageIndices(profile, logicalOrdinals)
		}
		bundleSource.protectDecodedPageIndices(sourcePageIndices)
		onProtectedRasterSourcePageIndicesChanged(sourcePageIndices)
	}

	private fun isLogicalRasterDecoded(logicalOrdinal: Int): Boolean {
		val profile = requestedProfile ?: return false
		if (rasterAdapter?.hasDecoded(profile, logicalOrdinal) == true) return true
		val request = profile.pageRequest(logicalOrdinal)
		return bundleSource.hasSnapshot(
			request.sourcePageIndex,
			profile.transitionKind()
		)
	}

	private fun requestLogicalRasterRepair(logicalOrdinal: Int) {
		val profile = requestedProfile ?: return
		requestRasterRepair(profile.pageRequest(logicalOrdinal).sourcePageIndex, profile)
	}

	private fun schedulePersistentRefill(
		direction: ReaderPageTurnDirection,
		destinationOrdinal: Int,
		expectedTurnVersion: Long
	) {
		val expectedProfile = requestedProfile ?: return
		val expectedGeneration = requestGeneration
		rasterScope.launch(Dispatchers.Main.immediate) {
			persistentRefillCoordinator.onTurnCommitted(
				direction = direction,
				destinationOrdinal = destinationOrdinal,
				committedTurnVersion = expectedTurnVersion,
				isTurnStillCurrent = {
					!destroyed &&
						requestedProfile == expectedProfile &&
						requestGeneration == expectedGeneration &&
						currentOrdinal == destinationOrdinal &&
						committedTurnVersion == expectedTurnVersion
				},
				isStillCurrent = { fence ->
					!destroyed &&
						requestedProfile == expectedProfile &&
						requestGeneration == expectedGeneration &&
						currentOrdinal == fence.destinationOrdinal &&
						committedTurnVersion == fence.committedTurnVersion &&
						protectedWindowVersion == fence.protectedWindowVersion &&
						currentProtectedWindow == fence.protectedWindow
				}
			)
			if (
				!destroyed &&
				requestedProfile == expectedProfile &&
				requestGeneration == expectedGeneration &&
				currentOrdinal == destinationOrdinal &&
				committedTurnVersion == expectedTurnVersion
			) {
				refillDecodedWorkingSet(
					destinationOrdinal,
					"persistent-refill-completed"
				)
			}
		}
	}

	private fun requestRasterRepair(
		sourcePageIndex: Int,
		profile: ReaderPlayLikeCurlRasterProfile,
		attempt: Int = 0,
		qaFaultCorrelation: ReaderPageQaFaultCorrelation? = null
	) {
		val refillCenter = currentOrdinal
		val recipient = ReaderPlayLikeCurlRasterRepairRecipient(
			fence = ReaderPlayLikeCurlRasterRepairFence(
				profile = profile,
				destinationOrdinal = currentOrdinal,
				committedTurnVersion = committedTurnVersion,
				protectedWindowVersion = protectedWindowVersion,
				protectedWindow = currentProtectedWindow.toList()
			),
			attempt = attempt,
			qaFaultCorrelation = qaFaultCorrelation
		)
		val operationToken = rasterRepairRequests.register(
			profile,
			sourcePageIndex,
			recipient
		)
		qaFaultCorrelation?.let { correlation ->
			onAttachRasterRepairQaFault(sourcePageIndex, correlation)
		}
		if (operationToken == null) return
		logActivationState(
			event = "page-repair-requested",
			detail = "source=$sourcePageIndex center=$refillCenter " +
				"profileGeneration=${profile.rasterGeneration}"
		)
		onRequestRasterRepair(sourcePageIndex) { result ->
			host.post {
				val recipients = rasterRepairRequests.complete(
					profile,
					sourcePageIndex,
					operationToken
				) ?: return@post
				val currentRecipient = if (destroyed || !enabled) {
					null
				} else {
					recipients.lastOrNull { candidate ->
						candidate.fence.matches(
							profile = requestedProfile,
							destinationOrdinal = currentOrdinal,
							committedTurnVersion = committedTurnVersion,
							protectedWindowVersion = protectedWindowVersion,
							protectedWindow = currentProtectedWindow
						)
					}
				}
				if (result !is ReaderPageRasterRepairResult.Repaired) {
					val operationAttempt = recipients.maxOfOrNull { it.attempt } ?: attempt
					logActivationState(
						event = "page-repair-deferred",
						detail = "source=$sourcePageIndex " +
							"center=${currentRecipient?.fence?.destinationOrdinal ?: refillCenter} " +
							"result=${result::class.simpleName} attempt=$operationAttempt"
					)
					if (
						currentRecipient != null &&
						result != ReaderPageRasterRepairResult.Cancelled
					) {
						if (operationAttempt == 0) {
							requestRasterRepair(
								sourcePageIndex,
								profile,
								attempt = 1,
								qaFaultCorrelation = currentRecipient.qaFaultCorrelation
							)
						} else {
							requestPrewarmIfIdle("page-repair-failed")
						}
					}
					return@post
				}
				if (currentRecipient == null) {
					result.diagnosticOperation?.let { operation ->
						diagnostics?.repair(
							operation,
							ReaderPageRepairDiagnosticState.Cancelled
						)
					}
					logActivationState(
						event = "page-repair-deferred",
						detail = "source=$sourcePageIndex " +
							"center=${recipients.lastOrNull()?.fence?.destinationOrdinal ?: refillCenter} " +
							"result=stale-repaired-window"
					)
					return@post
				}
				val destinationOrdinal = currentRecipient.fence.destinationOrdinal
				if (!deckRecoveryCoordinator.accept(result)) {
					logActivationState(
						event = "page-repair-deferred",
						detail = "source=$sourcePageIndex center=$destinationOrdinal " +
							"result=stale-repair-result attempt=${currentRecipient.attempt}"
					)
					if (currentRecipient.attempt == 0) {
						requestRasterRepair(
							sourcePageIndex,
							profile,
							attempt = 1
						)
					} else {
						requestPrewarmIfIdle("page-repair-stale-result")
					}
					return@post
				}
				logActivationState(
					event = "page-repair-completed",
					detail = "source=$sourcePageIndex center=$destinationOrdinal"
				)
			}
		}
	}

	private fun prepareProfile(
		request: Long,
		profile: ReaderPlayLikeCurlRasterProfile,
		centerOrdinal: Int
	) {
		val preparationGeneration = preparationGeneration
		if (failedPreparationGeneration == preparationGeneration) return
		val pageIndices = profile.preparedPageIndices(centerOrdinal)
		val currentPages = activePages
		if (
			requestedProfile == profile &&
			!livePresentationRecoveryRequest.pending &&
			// A rejected live page still needs its recovery deck: never call the deck current then.
			failedLivePresentationGeneration == null &&
			livePresentationRecoveryLoadRequest == null &&
			// A blocked reader only leaves the cover through a completed load; skipping strands it.
			readinessState.interaction != ReaderPageInteractionState.BlockingProfileRegeneration &&
			currentPages?.profile == profile &&
			currentPages.centerOrdinal == centerOrdinal &&
			currentPages.deck.pageIndices.containsAll(pageIndices) &&
			hasUsablePreparedActiveDeck()
		) {
			// Reloading the same window resubmits the Active deck; during a visual
			// handoff (e.g. a section load at a chapter boundary) that invalidates the turn.
			logActivationState(
				event = "refresh-skipped",
				detail = "deck-current request=$request center=$centerOrdinal"
			)
			return
		}
		if (requestedProfile != profile) {
			activePages?.let { pages ->
				pages.obsolete = true
				closeIfUnused(pages)
			}
			activePages = null
			rasterAdapter?.let(::retireRasterAdapter)
			rasterAdapter = null
			foliateRasterLoader = null
			publishProtectedWindow(emptyList())
			requestedProfile = profile
			lastProfileOrientation = profile.orientation
			publishRasterProfileEpoch(profile)
			publishProtectedWindow(pageIndices)
		} else {
			publishProtectedWindow(pageIndices)
		}
		val adapter = rasterAdapter
			?: createRasterAdapterOrDefer(profile)
			?: run {
				updateReadiness(
					interaction = ReaderPageInteractionState.BlockingProfileRegeneration,
					reason = "adapter-owner-capacity"
				)
				return
			}
		val claimedLivePresentationRecovery = livePresentationRecoveryRequest.claimPreparation()
		if (claimedLivePresentationRecovery) livePresentationRecoveryLoadRequest = request
		val publicationFence = rasterPublicationFence(
			profile = profile,
			centerOrdinal = centerOrdinal,
			protectedWindow = pageIndices,
			expectedRequestGeneration = request
		)
		val startedAtNanos = System.nanoTime()
		logActivationState(
			event = "deck-load-started",
			detail = "request=$request center=$centerOrdinal pages=${pageIndices.joinToString(",")}"
		)
		val preparation = adapter.prepare(
			profile = profile,
			pageIndices = pageIndices,
			publicationFence = publicationFence,
			onProgress = { progress ->
				Logger.i(
					ReaderPlayLikeCurlFoliateControllerTag,
					"deck-load-progress request=$request center=$centerOrdinal " +
						"completed=${progress.completed}/${progress.total} " +
						"elapsedMillis=${elapsedMillis(startedAtNanos)}"
				)
			}
		)
		rasterScope.launch {
			val preparationResult = awaitRasterPreparation(preparation)
			withContext(Dispatchers.Main.immediate) {
				if (livePresentationRecoveryLoadRequest?.let { it <= request } == true) {
					livePresentationRecoveryLoadRequest = null
				}
				if (settlementMutationFence.deferRefreshIfBlocked(activeGestureId)) {
					preparationResult.getOrNull()?.close()
					if (claimedLivePresentationRecovery) {
						livePresentationRecoveryRequest.request()
					}
					logActivationState(
						"refresh-gated",
						"gesture-deck-mutation-before-publication:$request"
					)
					return@withContext
				}
				if (isAwaitingAuthoritativeRelocation()) {
					preparationResult.getOrNull()?.close()
					if (claimedLivePresentationRecovery) {
						livePresentationRecoveryRequest.request()
					}
					logActivationState(
						"refresh-gated",
						"relocation-drift-before-publication:$request"
					)
					return@withContext
				}
				val failure = preparationResult.exceptionOrNull()
				if (failure != null) {
					if (
						request == requestGeneration &&
							enabled &&
							!destroyed &&
							publicationFence.isCurrent()
					) {
						updateReadiness(
							textureDeck = ReaderTextureDeckState.Failed,
							interaction = ReaderPageInteractionState.Failed,
							reason = "deck-load-exception:$request"
						)
						Logger.e(
							ReaderPlayLikeCurlFoliateControllerTag,
							"Raster deck load failed " +
								"failureClass=${failure::class.simpleName ?: "unknown"}"
						)
					}
					return@withContext
				}
				val deck = preparationResult.getOrNull()
				if (deck == null) {
					if (
						request == requestGeneration &&
						enabled &&
						!destroyed &&
						publicationFence.isCurrent() &&
						// #75: a jump destination without stored pages re-prepares the book.
						!fallBackFromStoredPageRelocation(centerOrdinal)
					) {
						if (readinessState.textureDeck == ReaderTextureDeckState.Ready) {
							updateReadiness(
								interaction = ReaderPageInteractionState.BackgroundPrefetch,
								reason = "deck-load-deferred:$request"
							)
						} else if (
							preparationPhase == ReaderPagePreparationPhase.Preparing ||
							(
								preparationPhase == ReaderPagePreparationPhase.Idle &&
									readinessState.interaction ==
									ReaderPageInteractionState.BlockingInitialPreparation
							)
						) {
							// Rasters still generating, or the cold-open session not started yet: the
							// deck reloads when preparation is Ready (#50).
							updateReadiness(
								textureDeck = ReaderTextureDeckState.Preparing,
								interaction = blockingPreparationState(),
								reason = "deck-load-awaiting-preparation:$request"
							)
						} else {
							updateReadiness(
								textureDeck = ReaderTextureDeckState.Failed,
								interaction = ReaderPageInteractionState.Failed,
								reason = "deck-load-failed:$request"
							)
						}
						logActivationState(
							event = "deck-load-failed",
							detail = "request=$request center=$centerOrdinal " +
								"pages=${pageIndices.joinToString(",")} " +
								"elapsedMillis=${elapsedMillis(startedAtNanos)}"
						)
						logActivationState(
							"refresh-gated",
							"raster-deck-unavailable phase=$preparationPhase"
						)
						if (rasterRepairRequests.isEmpty()) {
							requestPrewarmIfIdle("raster-deck-unavailable")
						} else {
							logActivationState(
								event = "refresh-gated",
								detail = "targeted-page-repair-active"
							)
						}
					}
					return@withContext
				}
			if (
					request != requestGeneration ||
					preparationGeneration != this@ReaderPlayLikeCurlFoliateController.preparationGeneration ||
					failedPreparationGeneration == preparationGeneration ||
					!enabled ||
					destroyed ||
					requestedProfile != profile ||
					!publicationFence.isCurrent()
				) {
					deck.close()
					// A superseded load must hand its recovery claim back, or the newer request
					// finds the deck current and the rejected page is never retried (stuck reader).
					if (claimedLivePresentationRecovery) {
						livePresentationRecoveryRequest.request()
					}
					return@withContext
				}
				logActivationState(
					event = "deck-load-completed",
					detail = "request=$request center=$centerOrdinal " +
						"pages=${pageIndices.joinToString(",")} " +
						"elapsedMillis=${elapsedMillis(startedAtNanos)}"
				)
				val rebuildInteraction = activeDeckRebuildInteractionState(
					storedRelocation = storedPageRelocationOrdinal == centerOrdinal
				)
				activePages?.let { previous ->
					previous.obsolete = true
					closeIfUnused(previous)
				}
				val pages = PreparedPages(profile, deck, centerOrdinal)
				preparedPageSets += pages
				activePages = pages
				currentOrdinal = centerOrdinal.coerceIn(0, profile.pageCount - 1)
				updateReadiness(
					textureDeck = ReaderTextureDeckState.Preparing,
					interaction = rebuildInteraction,
					reason = "deck-submitting:$request"
				)
					activeDeckPreparationGeneration = null
					submitLibraryDeck(
						pages = pages,
						ordinal = currentOrdinal,
						role = ReaderDeckSubmissionRole.Active,
						preparationGeneration = preparationGeneration
					)
				reserveNextDecodedWorkingSet()
			}
		}
	}

	override fun isCurrentRepairWindow(
		repairedPageIndices: Set<Int>,
		centerOrdinal: Int,
		rasterEpoch: Long
	): Boolean {
		val profile = requestedProfile ?: return false
		if (
			destroyed ||
			!enabled ||
			profile.rasterGeneration != rasterEpoch ||
			bundleSource.currentGeneration() != rasterEpoch
		) {
			return false
		}
		val expectedSourceCenter = profile.sourcePageIndex(currentOrdinal)
		return readerPlayLikeCurlRepairTargetMatches(
			repairedCenterOrdinal = centerOrdinal,
			expectedSourceCenter = expectedSourceCenter
		)
	}

	override fun hasUsablePreparedActiveDeck(): Boolean =
		hasPreparedActiveDeckOwnership() &&
			readinessState.textureDeck == ReaderTextureDeckState.Ready

	private fun hasPreparedActiveDeckOwnership(): Boolean {
		val generationId = activeDeckGenerationId ?: return false
		val pages = generationOwners[generationId] ?: return false
		return generationRoles[generationId] == ReaderDeckSubmissionRole.Active &&
			generationId in preparedDeckGenerations &&
			!pages.obsolete &&
			pages.profile == requestedProfile
	}

	override fun requestRecoveredDeckBuild(
		requestId: Long,
		repairedPageIndices: Set<Int>,
		centerOrdinal: Int,
		rasterEpoch: Long,
		onBuilt: (ReaderPageRecoveredDeckBuildResult) -> Unit
	) {
		check(isCurrentRepairWindow(repairedPageIndices, centerOrdinal, rasterEpoch)) {
			"Recovered deck build requires the current repaired window"
		}
		check(requestId !in recoveredBuildOperations) {
			"Recovered deck build request is already active"
		}
		val profile = checkNotNull(requestedProfile)
		val logicalCenter = currentOrdinal
		val logicalWindow = profile.preparedPageIndices(logicalCenter)
		val expectedRequestGeneration = requestGeneration
		val buildPreparationGeneration = preparationGeneration
		val publicationFence = rasterPublicationFence(
			profile = profile,
			centerOrdinal = logicalCenter,
			protectedWindow = logicalWindow,
			expectedRequestGeneration = expectedRequestGeneration
		)
		val adapter = checkNotNull(rasterAdapter) {
			"Recovered deck build requires an active raster adapter"
		}
		val preparation = adapter.prepare(
			profile = profile,
			pageIndices = logicalWindow,
			publicationFence = publicationFence
		)
		lateinit var operation: ReaderPageRecoveredDeckBuildOperation<
			ReaderPlayLikeCurlRasterDeck<ReaderPlayLikeCurlRasterImage>
		>
		operation = ReaderPageRecoveredDeckBuildOperation(
			preparation = preparation,
			scope = rasterScope,
			publicationDispatcher = Dispatchers.Main.immediate,
			onResult = result@ { deck, resolveOwnership ->
				if (recoveredBuildOperations[requestId] !== operation) {
					deck?.close()
					resolveOwnership()
					return@result
				}
				val repairWindowCurrent = runCatching {
					publicationFence.isCurrent() &&
						isCurrentRepairWindow(
							repairedPageIndices,
							centerOrdinal,
							rasterEpoch
						)
				}.getOrDefault(false)
				recoveredBuildOperations.remove(requestId)
				if (!repairWindowCurrent) {
					deck?.close()
					resolveOwnership()
					onBuilt(ReaderPageRecoveredDeckBuildResult.Stale)
					return@result
				}
				if (deck == null) {
					resolveOwnership()
					onBuilt(
						ReaderPageRecoveredDeckBuildResult.Failed(
							"recovered-decoded-window-unavailable"
						)
					)
					return@result
				}
				val pages = PreparedPages(profile, deck, logicalCenter)
				val generationId = nextDeckGeneration++
				val libraryDeck = runCatching {
					buildLibraryDeck(pages, logicalCenter, generationId)
				}.getOrElse { failure ->
					pages.obsolete = true
					deck.close()
					resolveOwnership()
					Logger.e(
						ReaderPlayLikeCurlFoliateControllerTag,
						"Failed to build recovered PlayLikeCurl deck",
						failure
					)
					onBuilt(
						ReaderPageRecoveredDeckBuildResult.Failed(
							"recovered-library-deck-build-failed"
						)
					)
					return@result
				}
				pages.generations += generationId
				preparedPageSets += pages
				generationOwners[generationId] = pages
				builtRecoveredDecks[generationId] = BuiltRecoveredDeck(
					pages = pages,
					ordinal = logicalCenter,
					deck = libraryDeck,
					preparationGeneration = buildPreparationGeneration
				)
				resolveOwnership()
				onBuilt(ReaderPageRecoveredDeckBuildResult.Built(generationId))
			},
			onFailure = failed@ { failure ->
				if (recoveredBuildOperations[requestId] !== operation) return@failed
				recoveredBuildOperations.remove(requestId)
				Logger.e(
					ReaderPlayLikeCurlFoliateControllerTag,
					"Failed to hydrate recovered PlayLikeCurl deck",
					failure
				)
				onBuilt(
					ReaderPageRecoveredDeckBuildResult.Failed(
						"recovered-decoded-window-failed"
					)
				)
			}
		)
		recoveredBuildOperations[requestId] = operation
		operation.start()
	}

	override fun cancelRecoveredDeckBuild(requestId: Long) {
		val operation = recoveredBuildOperations.remove(requestId) ?: return
		operation.cancel()
	}

	override fun currentRecoveredDeckRole(): ReaderDeckSubmissionRole {
		val operation = when (val state = deckRecoveryCoordinator.state) {
			is ReaderPageDeckRecoveryState.WaitingForBuild -> state.diagnosticOperation
			is ReaderPageDeckRecoveryState.WaitingForSubmissionCapacity ->
				state.diagnosticOperation
			else -> null
		}
		val repairAttemptId = operation?.attempt
		if (
			repairAttemptId != null &&
			repairAttemptId !in repairQaFaultCorrelations
		) {
			qaFaultRegistry?.consumeAndApply(
				ReaderPageQaFault.ForceRepairWithoutPreparedDeck,
				ReaderPageQaFaultOperationContext(
					repairAttemptId = repairAttemptId
				)
			)?.let { applied ->
				repairQaFaultCorrelations[repairAttemptId] = applied.correlation()
			}
		}
		if (
			repairAttemptId != null &&
			repairQaFaultCorrelations.containsKey(repairAttemptId)
		) {
			return ReaderDeckSubmissionRole.Active
		}
		return if (
			settlementMutationFence.hasUnreconciledSettlement ||
			surfaceView.isSettlementRunning
		) {
			ReaderDeckSubmissionRole.Pending
		} else {
			ReaderDeckSubmissionRole.Active
		}
	}

	override fun submitRecoveredDeck(
		generationId: Long,
		role: ReaderDeckSubmissionRole
	): ReaderPageRecoveredDeckSubmissionResult {
		val built = checkNotNull(builtRecoveredDecks[generationId]) {
			"Recovered deck generation is not owned by the build registry"
		}
		check(!built.pages.obsolete && generationOwners[generationId] === built.pages) {
			"Recovered deck generation is obsolete"
		}
		if (
			settlementMutationFence.blocksExternalDeckMutation(activeGestureId) ||
			recoveredDeckWouldSupersedeInFlightRelocation()
		) {
			return ReaderPageRecoveredDeckSubmissionResult.AwaitingRendererCapacity
		}
		val repairDiagnostic =
			(deckRecoveryCoordinator.state as?
				ReaderPageDeckRecoveryState.WaitingForPreparation)
				?.takeIf { state -> state.generationId == generationId }
				?.diagnosticOperation
		deckDiagnosticTracker?.begin(
			generation = generationId,
			repairAttempt = repairDiagnostic?.attempt,
			role = role,
			qaFaultCorrelation = repairDiagnostic?.let(::qaFaultCorrelationForRepair)
		)
		updateSurfaceBounds()
		setSurfaceReadingDirection(built.pages.profile)
		logActivationState(
			event = "recovered-deck-submitted",
			detail = "generation=$generationId ordinal=${built.ordinal} role=$role"
		)
		var ownershipTransferred = false
		val result = try {
			submissionCallbackFence.submit(generationId) {
				surfaceView.submitDeckWithResult(built.deck) {
					ownershipTransferred = true
					acceptRecoveredDeckOwnership(generationId, role)
					repairDiagnostic?.let { operation ->
						diagnostics?.repair(
							operation,
							ReaderPageRepairDiagnosticState.Submitted,
							qaFaultCorrelation = qaFaultCorrelationForRepair(operation)
						)
					}
				}
			}
		} catch (failure: Throwable) {
			deckDiagnosticTracker?.cancel(generationId)
			if (ownershipTransferred) {
				rollbackAcceptedRecoveredDeck(generationId, role, failure)
			}
			throw failure
		}
		if (result.status == PageSurfaceDeckSubmissionResult.Status.REJECTED) {
			deckDiagnosticTracker?.cancel(generationId)
			return if (result.rejectionReason == DeckRejectionReason.RESOURCE_CAPACITY) {
				ReaderPageRecoveredDeckSubmissionResult.AwaitingRendererCapacity
			} else {
				ReaderPageRecoveredDeckSubmissionResult.Rejected(
					checkNotNull(result.rejectionReason).name
				)
			}
		}
		check(
			result.status == PageSurfaceDeckSubmissionResult.Status.ACCEPTED &&
				ownershipTransferred
		) {
			"Fresh recovered deck submission did not transfer renderer ownership"
		}
		deckDiagnosticTracker?.submitted(
			generation = generationId,
			active = activeDeckGenerationId,
			pending = pendingDeckGenerationId
		)
		return ReaderPageRecoveredDeckSubmissionResult.Accepted
	}

	private fun acceptRecoveredDeckOwnership(
		generationId: Long,
		role: ReaderDeckSubmissionRole
	) {
		val accepted = checkNotNull(builtRecoveredDecks.remove(generationId))
		generationRoles[generationId] = role
		// onDeckPrepared ignores generations without a preparation generation; without this a
		// recovered deck never reported Prepared and the reader stayed BlockingProfileRegeneration.
		generationPreparationGenerations[generationId] = accepted.preparationGeneration
		recoveredDeckGenerations += generationId
		if (
			generationOwners[generationId] !== accepted.pages ||
			generationRoles[generationId] != role
		) {
			return
		}
		when (role) {
			ReaderDeckSubmissionRole.Active -> {
				activeDeckGenerationId = generationId
				notifyPreparedActiveDeckChanged(null)
				if (activePages !== accepted.pages) {
					activePages?.let { previous ->
						previous.obsolete = true
						closeIfUnused(previous)
					}
					activePages = accepted.pages
				}
			}
			ReaderDeckSubmissionRole.Pending -> {
				pendingDeckGenerationId = generationId
				pendingDeckOrdinal = accepted.ordinal
			}
		}
	}

	override fun releaseUnsubmittedRecoveredDeck(generationId: Long) {
		val built = builtRecoveredDecks.remove(generationId) ?: return
		built.pages.obsolete = true
		releaseGeneration(generationId)
	}

	private fun rollbackAcceptedRecoveredDeck(
		generationId: Long,
		role: ReaderDeckSubmissionRole,
		failure: Throwable
	) {
		try {
			tombstoneSubmittedRecoveredDeck(generationId, role)
		} catch (cleanupFailure: Throwable) {
			if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
		}
		if (role == ReaderDeckSubmissionRole.Active) {
			val strandedActive = activePages
			if (strandedActive != null && strandedActive !== generationOwners[generationId]) {
				activePages = null
				strandedActive.obsolete = true
				try {
					closeIfUnused(strandedActive)
				} catch (cleanupFailure: Throwable) {
					if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
				}
			}
		}
		try {
			surfaceView.releaseDeck(generationId)
		} catch (cleanupFailure: Throwable) {
			if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
		}
	}

	override fun cancelSubmittedRecoveredDeck(
		generationId: Long,
		role: ReaderDeckSubmissionRole
	) {
		val currentRole = generationRoles[generationId] ?: return
		if (!readerRecoveredDeckCancellationRoleMatches(role, currentRole)) return
		if (!tombstoneSubmittedRecoveredDeck(generationId, currentRole)) return
		surfaceView.releaseDeck(generationId)
	}

	private fun tombstoneSubmittedRecoveredDeck(
		generationId: Long,
		role: ReaderDeckSubmissionRole
	): Boolean {
		if (generationRoles[generationId] != role) return false
		val pages = generationOwners[generationId] ?: return false
		generationRoles.remove(generationId)
		preparedDeckGenerations -= generationId
		when (role) {
			ReaderDeckSubmissionRole.Active -> {
				if (activeDeckGenerationId == generationId) activeDeckGenerationId = null
				if (activePages === pages) {
					activePages = null
					pages.obsolete = true
				}
				notifyPreparedActiveDeckChanged(null)
			}
			ReaderDeckSubmissionRole.Pending -> {
				if (pendingDeckGenerationId == generationId) {
					pendingDeckGenerationId = null
					pendingDeckOrdinal = null
				}
			}
		}
		return true
	}

	override fun isPrepared(generationId: Long): Boolean =
		generationId in preparedDeckGenerations

	private fun publishUnownedRecoveredDeckFailure(
		generationId: Long,
		role: ReaderDeckSubmissionRole?,
		reason: RenderFailureReason
	) {
		when (role) {
			ReaderDeckSubmissionRole.Active -> updateReadiness(
				textureDeck = ReaderTextureDeckState.Failed,
				interaction = ReaderPageInteractionState.Failed,
				reason = "unowned-recovered-active-failed:$generationId:$reason"
			)
			ReaderDeckSubmissionRole.Pending -> updateReadiness(
				pendingTextureDeck = ReaderTextureDeckState.Failed,
				reason = "unowned-recovered-pending-failed:$generationId:$reason"
			)
			null -> Unit
		}
	}

	private fun qaFaultCorrelationForRepair(
		operation: ReaderPageDiagnosticOperation
	): ReaderPageQaFaultCorrelation? =
		repairQaFaultCorrelations[operation.attempt] ?: operation.qaFaultCorrelation

	private fun onDeckRecoveryStateChanged(state: ReaderPageDeckRecoveryState) {
		when (state) {
			ReaderPageDeckRecoveryState.Idle -> {
				if (hasPreparedActiveDeckOwnership()) {
					updateReadiness(
						textureDeck = ReaderTextureDeckState.Ready,
						pendingTextureDeck = ReaderTextureDeckState.Empty,
						interaction = preparedInteractionState(),
						reason = "deck-recovery-idle"
					)
				} else {
					updateReadiness(
						textureDeck = if (activeDeckGenerationId == null) {
							ReaderTextureDeckState.Empty
						} else {
							ReaderTextureDeckState.Preparing
						},
						pendingTextureDeck = ReaderTextureDeckState.Empty,
						interaction = blockingPreparationState(),
						reason = "deck-recovery-idle-without-active"
					)
				}
			}
			is ReaderPageDeckRecoveryState.WaitingForBuild -> {
				if (hasPreparedActiveDeckOwnership()) {
					updateReadiness(
						pendingTextureDeck = ReaderTextureDeckState.Preparing,
						interaction = preparedInteractionState(),
						reason = "deck-recovery-building-pending:${state.requestId}"
					)
				} else {
					updateReadiness(
						textureDeck = ReaderTextureDeckState.Preparing,
						pendingTextureDeck = ReaderTextureDeckState.Empty,
						interaction = blockingPreparationState(),
						reason = "deck-recovery-building-active:${state.requestId}"
					)
				}
			}
			is ReaderPageDeckRecoveryState.WaitingForSubmissionCapacity -> {
				if (hasPreparedActiveDeckOwnership()) {
					updateReadiness(
						textureDeck = ReaderTextureDeckState.Ready,
						pendingTextureDeck = ReaderTextureDeckState.Preparing,
						interaction = preparedInteractionState(),
						reason = "deck-recovery-waiting-capacity:${state.generationId}"
					)
				} else {
					updateReadiness(
						textureDeck = ReaderTextureDeckState.Preparing,
						pendingTextureDeck = ReaderTextureDeckState.Empty,
						interaction = blockingPreparationState(),
						reason = "deck-recovery-waiting-capacity:${state.generationId}"
					)
				}
			}
			is ReaderPageDeckRecoveryState.WaitingForPreparation -> when (state.role) {
				ReaderDeckSubmissionRole.Active -> updateReadiness(
					textureDeck = ReaderTextureDeckState.Preparing,
					pendingTextureDeck = ReaderTextureDeckState.Empty,
					interaction = activeDeckRebuildInteractionState(),
					reason = "deck-recovery-preparing-active:${state.generationId}"
				)
				ReaderDeckSubmissionRole.Pending -> updateReadiness(
					pendingTextureDeck = ReaderTextureDeckState.Preparing,
					interaction = preparedInteractionState(),
					reason = "deck-recovery-preparing-pending:${state.generationId}"
				)
			}
			is ReaderPageDeckRecoveryState.Ready -> {
				state.diagnosticOperation?.let { operation ->
					diagnostics?.repair(
						operation,
						ReaderPageRepairDiagnosticState.Completed,
						qaFaultCorrelation = qaFaultCorrelationForRepair(operation)
					)
					repairQaFaultCorrelations.remove(operation.attempt)
				}
				when (generationRoles[state.generationId]) {
					ReaderDeckSubmissionRole.Active -> updateReadiness(
						textureDeck = ReaderTextureDeckState.Ready,
						interaction = preparedInteractionState(),
						reason = "deck-recovery-ready-active:${state.generationId}"
					)
					ReaderDeckSubmissionRole.Pending -> updateReadiness(
						pendingTextureDeck = ReaderTextureDeckState.Ready,
						interaction = preparedInteractionState(),
						reason = "deck-recovery-ready-pending:${state.generationId}"
					)
					null -> Unit
				}
			}
			is ReaderPageDeckRecoveryState.Failed -> {
				state.diagnosticOperation?.let { operation ->
					diagnostics?.repair(
						operation,
						ReaderPageRepairDiagnosticState.Failed,
						qaFaultCorrelation = qaFaultCorrelationForRepair(operation)
					)
					repairQaFaultCorrelations.remove(operation.attempt)
				}
				if (hasPreparedActiveDeckOwnership()) {
					if (surfaceView.isSettlementRunning) {
						updateReadiness(
							pendingTextureDeck = ReaderTextureDeckState.Failed,
							reason = "deck-recovery-failed-pending:${state.reason}"
						)
					} else {
						updateReadiness(
							textureDeck = ReaderTextureDeckState.Ready,
							pendingTextureDeck = ReaderTextureDeckState.Failed,
							interaction = preparedInteractionState(),
							reason = "deck-recovery-failed-fallback:${state.reason}"
						)
					}
				} else {
					updateReadiness(
						textureDeck = ReaderTextureDeckState.Failed,
						pendingTextureDeck = ReaderTextureDeckState.Empty,
						interaction = ReaderPageInteractionState.Failed,
						reason = "deck-recovery-failed-active:${state.reason}"
					)
					finishActiveGesture(
						ReaderPageGestureTerminalOutcome.FailedRecovery,
						ReaderPageGestureTerminalDetail.RecoveryFailed
					)
				}
			}
		}
	}

	/** Records the living plates in a window region as drawn now; see [ReaderLivingPlateOverlay]. */
	private var livingPlateStills: ((android.graphics.Rect, Int, Int) -> Bitmap?)? = null

	/**
	 * Where living plates are on screen. The touch that starts a turn records them exactly as drawn
	 * (loop frame, ink half spread) onto the current page(s) of the curl, so the leaving page carries
	 * the plate on, frozen, instead of snapping to the raster's grey. The renderer keeps each page's
	 * recording, so turning back to it shows the plate as it was left. Null forgets them all
	 * (living plates turned off).
	 */
	fun setLivingPlateStills(renderer: ((android.graphics.Rect, Int, Int) -> Bitmap?)?) {
		livingPlateStills = renderer
		if (renderer == null) forgetLivingPlateRecordings()
	}

	// The case backdrop the renderer holds (identity of the shared half-resolution capture).
	private var sentCaseBackdrop: Bitmap? = null

	/**
	 * Main thread, before the turn is admitted: the curl draws the book's case behind its leaves
	 * from the current spread's own capture (its page blocks match this spread), sent once per
	 * spread. Decks without the case never draw it.
	 */
	private fun recordCaseBackdropForTurn() {
		if (destroyed || !enabled || !attached) return
		if (activeGestureId != null || surfaceView.isSettlementRunning) return
		val pages = activePages ?: return
		val ordinal = when (pages.profile.orientation) {
			ReaderPlayLikeCurlOrientation.Portrait -> currentOrdinal
			ReaderPlayLikeCurlOrientation.Landscape -> readerPlayLikeCurlVisualSpreadWindow(
				currentOrdinal = currentOrdinal,
				pageCount = pages.profile.pageCount,
				readerDirection = pages.profile.readerDirection
			).current.physicalLeftOrdinal
		}
		val image = pages.deck.value(ordinal)?.takeIf { it.layout.carriesCase } ?: return
		val shared = ReaderPlayLikeCurlCaseBackdrops.of(image.bitmap) ?: run {
			Logger.i(ReaderPlayLikeCurlFoliateControllerTag, "curl case backdrop missing ordinal=$ordinal")
			return
		}
		if (shared === sentCaseBackdrop) return
		val copy = ReaderPlayLikeCurlCaseBackdrops.copyFor(image.bitmap) ?: return
		surfaceView.setCaseBackdrop(copy)
		sentCaseBackdrop = shared
		Logger.i(ReaderPlayLikeCurlFoliateControllerTag, "curl case backdrop recorded ordinal=$ordinal")
	}

	// Task 8: leaf bitmaps whose reverse paper the renderer holds, by logical page id.
	private val sentReversePapers = HashMap<String, Bitmap>()
	private var sentReversePapersFor: PreparedPages? = null

	/**
	 * Main thread, before the turn is admitted (Task 8). In portrait the turning leaf fades to its
	 * back as it leaves; the renderer shows there the leaf's own paper and marks, mirrored. Both
	 * leaves that can turn (forward: the current page, back: the previous one) get theirs, once
	 * per leaf bitmap. Landscape turns show the real next page on the back and need none.
	 */
	private fun recordReversePapersForTurn() {
		if (destroyed || !enabled || !attached) return
		if (activeGestureId != null || surfaceView.isSettlementRunning) return
		val pages = activePages ?: return
		if (pages.profile.orientation != ReaderPlayLikeCurlOrientation.Portrait) return
		if (sentReversePapersFor !== pages) {
			sentReversePapers.clear()
			sentReversePapersFor = pages
		}
		val reverses = LinkedHashMap<String, Bitmap>()
		val missing = ArrayList<String>()
		for (ordinal in listOf(currentOrdinal, currentOrdinal - 1)) {
			if (ordinal !in 0 until pages.profile.pageCount) continue
			val image = pages.deck.value(ordinal) ?: run { missing += "$ordinal:no-image"; null } ?: continue
			val id = readerPlayLikeCurlLogicalPageId(pages.profile, ordinal)
			if (sentReversePapers[id] === image.bitmap) continue
			val reverse = ReaderPlayLikeCurlReversePapers.copyFor(image.bitmap)
				?: run { missing += "$ordinal:no-paper"; null } ?: continue
			reverses[id] = reverse
			sentReversePapers[id] = image.bitmap
		}
		if (missing.isNotEmpty()) {
			Logger.i(ReaderPlayLikeCurlFoliateControllerTag, "curl reverse papers missing ${missing.joinToString(",")}")
		}
		if (reverses.isEmpty()) return
		surfaceView.putPageReverses(reverses)
		Logger.i(
			ReaderPlayLikeCurlFoliateControllerTag,
			"curl reverse papers recorded pages=${reverses.keys.size}"
		)
	}

	/** The layout changed or living plates went off: no page carries an old recording. */
	fun forgetLivingPlateRecordings() {
		if (!destroyed) surfaceView.clearPagePlates()
	}

	/** Main thread, before the turn is admitted: queued ahead of the curl's first frame. */
	private fun recordLivingPlatesForTurn() {
		val renderer = livingPlateStills ?: return
		if (destroyed || !enabled || !attached) return
		// A turn already on screen keeps its recording; the next page's arrives with its own touch.
		if (activeGestureId != null || surfaceView.isSettlementRunning) return
		val started = System.nanoTime()
		val pages = activePages ?: return
		val ordinals = when (pages.profile.orientation) {
			ReaderPlayLikeCurlOrientation.Portrait -> listOf(currentOrdinal)
			ReaderPlayLikeCurlOrientation.Landscape -> readerPlayLikeCurlVisualSpreadWindow(
				currentOrdinal = currentOrdinal,
				pageCount = pages.profile.pageCount,
				readerDirection = pages.profile.readerDirection
			).current.let { listOf(it.physicalLeftOrdinal, it.physicalRightOrdinal).distinct() }
		}
		val location = IntArray(2).also(host::getLocationInWindow)
		val stills = LinkedHashMap<String, Bitmap>()
		for (ordinal in ordinals) {
			val image = pages.deck.value(ordinal) ?: continue
			val rect = runCatching { image.layout.displayRectInHost(image.leaf) }.getOrNull() ?: continue
			val region = android.graphics.Rect(
				rect.leftPx + location[0],
				rect.topPx + location[1],
				rect.rightPx + location[0],
				rect.bottomPx + location[1]
			)
			// Half the raster's resolution: the still is sampled through the page's coordinates.
			val width = (image.bitmap.width / 2).coerceAtLeast(1)
			val height = (image.bitmap.height / 2).coerceAtLeast(1)
			renderer(region, width, height)?.let { stills[readerPlayLikeCurlLogicalPageId(pages.profile, ordinal)] = it }
		}
		// Nothing shown (still settling, or no plate): a page keeps the recording it already had.
		if (stills.isEmpty()) return
		surfaceView.putPagePlates(stills)
		Logger.i(
			ReaderPlayLikeCurlFoliateControllerTag,
			"living-plate recorded for turn ordinals=${ordinals.joinToString(",")} pages=${stills.size} " +
				"took=${(System.nanoTime() - started) / 1_000}us"
		)
	}

	private fun publishLatestWhispersyncOverlayIfIdle() {
		if (destroyed || !enabled || !attached) return
		val generationId = activeDeckGenerationId ?: return
		val pages = activePages ?: return
		val receipt = latestWhispersyncAnchorReceipt
		val presentationProof = latestWhispersyncPresentationProof
		val sessionId = currentFoliateSessionId
		if (whispersyncOverlayClearPending) {
			clearWhispersyncOverlayIfNeeded(generationId)
			return
		}
		val targets = if (receipt != null && presentationProof != null && sessionId != null) {
			readerWhispersyncNativeOverlayTargets(
				receipt = receipt,
				presentationProof = latestWhispersyncPresentationProof,
				foliateSessionId = sessionId,
				profile = pages.profile,
				currentOrdinal = currentOrdinal,
				textureGeneration = generationId
			)
		} else {
			null
		}
		if (receipt == null || targets == null) {
			if (receipt != null) {
				Logger.w(
					ReaderPlayLikeCurlFoliateControllerTag,
					"WordSync native overlay state=rejected reason=targets " +
						"proofMatches=${receipt.nativePresentationProof() == presentationProof} " +
						"sessionMatches=${presentationProof?.foliateSessionId == sessionId} " +
						"rasterMatches=${presentationProof?.rasterGeneration == pages.profile.rasterGeneration} " +
						"textureMatches=${presentationProof?.textureGeneration == generationId}"
				)
			}
			inlineRasterShield.setWhispersyncOverlay(receipt = null, highlight = whispersyncHighlight)
			clearWhispersyncOverlayIfNeeded(generationId)
			return
		}
		if (
			inlineRasterShield.ownsPresentation() &&
			!inlineRasterShield.setWhispersyncOverlay(
				receipt = receipt,
				highlight = whispersyncHighlight
			)
		) {
			clearWhispersyncOverlayIfNeeded(generationId)
			return
		}
		val acceptedPresentationProof = presentationProof ?: return
		if (
			activeGestureId != null ||
			settlementMutationFence.hasUnreconciledSettlement ||
			surfaceView.isSettlementRunning
		) return
		val publication = ReaderWhispersyncOverlayPublication(
			proof = acceptedPresentationProof,
			pageLocalRects = receipt.pageLocalRects,
			highlight = whispersyncHighlight
		)
		if (publication == publishedWhispersyncOverlay) return

		val overlays = mutableListOf<PageOverlayImage<Bitmap>>()
		val masksReady = targets.all { target ->
			val image = pages.deck.value(target.logicalOrdinal) ?: return@all false
			if (!image.leaf.matches(target.role)) return@all false
			val mask = readerWhispersyncHighlightMask(
				receipt = receipt,
				target = target,
				bitmapWidth = image.bitmap.width,
				bitmapHeight = image.bitmap.height,
				shape = whispersyncHighlight.shape
			) ?: return@all false
			overlays += PageOverlayImage(
				generationId,
				receipt.destinationCommitToken,
				acceptedPresentationProof,
				receipt.visualPageOrdinal,
				target.role.pageLeafRole(),
				receipt.anchorGeneration,
				receipt.boundarySequence,
				target.logicalOrdinal,
				mask
			)
			true
		}
		if (!masksReady || overlays.size != targets.size) {
			Logger.w(
				ReaderPlayLikeCurlFoliateControllerTag,
				"WordSync native overlay state=rejected reason=masks " +
					"targets=${targets.size} masks=${overlays.size}"
			)
			overlays.recycleOverlayBitmaps()
			clearWhispersyncOverlayIfNeeded(generationId)
			return
		}
		// The flow masks carry reading order, not colour: the flow state must reach the renderer
		// first (same GL queue), so a new mask never draws without it.
		pushWhispersyncFlowHead(force = true)
		when (surfaceView.replacePageOverlays(generationId, overlays)) {
			PageOverlayUpdateResult.ACCEPTED -> {
				publishedWhispersyncOverlay = publication
				scheduleWhispersyncFlowFrameIfAnimating()
				Logger.i(
					ReaderPlayLikeCurlFoliateControllerTag,
					"WordSync native overlay state=accepted reason=surface " +
						"targets=${targets.size} masks=${overlays.size} " +
						"colorVisible=${(whispersyncHighlight.colorArgb ushr 24) != 0} " +
						"shape=${whispersyncHighlight.shape.value} multiply=${whispersyncHighlight.multiply} " +
						"shield=${inlineRasterShield.ownsPresentation()} " +
						"surfaceVisible=${surfaceView.alpha > 0f}"
				)
			}
			else -> {
				Logger.w(
					ReaderPlayLikeCurlFoliateControllerTag,
					"WordSync native overlay state=rejected reason=surface " +
						"targets=${targets.size} masks=${overlays.size}"
				)
				overlays.recycleOverlayBitmaps()
			}
		}
	}

	private fun clearWhispersyncOverlayIfNeeded(generationId: Long) {
		if (publishedWhispersyncOverlay == null && !whispersyncOverlayClearPending) return
		if (
			surfaceView.replacePageOverlays(generationId, emptyList()) ==
			PageOverlayUpdateResult.ACCEPTED
		) {
			whispersyncOverlayClearPending = false
			publishedWhispersyncOverlay = null
		}
	}

	private fun ReaderPageTurnPageRole.pageLeafRole(): PageLeafRole = when (this) {
		ReaderPageTurnPageRole.Full -> PageLeafRole.FULL
		ReaderPageTurnPageRole.Left -> PageLeafRole.LEFT
		ReaderPageTurnPageRole.Right -> PageLeafRole.RIGHT
	}

	private fun ReaderPlayLikeCurlFoliateLeaf.pageLeafRole(): PageLeafRole = when (this) {
		ReaderPlayLikeCurlFoliateLeaf.Full -> PageLeafRole.FULL
		ReaderPlayLikeCurlFoliateLeaf.Left -> PageLeafRole.LEFT
		ReaderPlayLikeCurlFoliateLeaf.Right -> PageLeafRole.RIGHT
	}

	private fun ReaderPlayLikeCurlFoliateLeaf.matches(role: ReaderPageTurnPageRole): Boolean =
		when (role) {
			ReaderPageTurnPageRole.Full -> this == ReaderPlayLikeCurlFoliateLeaf.Full
			ReaderPageTurnPageRole.Left -> this == ReaderPlayLikeCurlFoliateLeaf.Left
			ReaderPageTurnPageRole.Right -> this == ReaderPlayLikeCurlFoliateLeaf.Right
		}

	private fun List<PageOverlayImage<Bitmap>>.recycleOverlayBitmaps() {
		forEach { overlay ->
			overlay.content.takeUnless(Bitmap::isRecycled)?.recycle()
		}
	}

	private fun buildLibraryDeck(
		pages: PreparedPages,
		ordinal: Int,
		generationId: Long
	): PageDeck<Bitmap> {
		val referenceRects = pages.currentLeafRects(ordinal)
		return readerPlayLikeCurlLibraryDeck(
			orientation = pages.profile.orientation,
			generationId = generationId,
			currentOrdinal = ordinal,
			pageCount = pages.profile.pageCount,
			readerDirection = pages.profile.readerDirection,
			requireCompleteMaterial = true,
			closedBook = { pageGenerationId, leaf, fallbackOrdinal ->
				pages.closedBookPage(pageGenerationId, leaf, fallbackOrdinal)
			},
			filler = { pageGenerationId, slotRole, sourcePageIndex, leaf, fallbackOrdinal ->
				pages.filler(
					generationId = pageGenerationId,
					role = slotRole,
					sourcePageIndex = sourcePageIndex,
					leaf = leaf,
					fallbackOrdinal = fallbackOrdinal
				)
			},
			page = { pageGenerationId, pageOrdinal ->
				pages.page(pageGenerationId, pageOrdinal, referenceRects)
			}
		)
	}

	/** Each prepared leaf's own rectangle around [ordinal], for a deck that failed to build. */
	private fun PreparedPages.deckLeafRectSummary(ordinal: Int): String =
		(readerPlayLikeCurlAnchorLeafOrdinal(profile.orientation, (ordinal - 1).coerceAtLeast(0))..
			readerPlayLikeCurlAnchorLeafOrdinal(profile.orientation, ordinal + 1) +
			if (profile.orientation == ReaderPlayLikeCurlOrientation.Landscape) 1 else 0)
			.joinToString(" ") { leafOrdinal ->
				val image = deck.value(leafOrdinal)
				val rect = image?.let { runCatching { it.layout.displayRectInHost(it.leaf) }.getOrNull() }
				"$leafOrdinal=${rect?.let { "${it.leftPx},${it.topPx},${it.rightPx},${it.bottomPx}" } ?: "-"}"
			}

	/** The current page's (or spread's) leaf rectangles: the deck's shared placement per slot. */
	private fun PreparedPages.currentLeafRects(
		ordinal: Int
	): Map<ReaderPlayLikeCurlFoliateLeaf, karacken.curl.PageDisplayRect> {
		val ordinals = when (profile.orientation) {
			ReaderPlayLikeCurlOrientation.Portrait -> listOf(ordinal)
			ReaderPlayLikeCurlOrientation.Landscape -> readerPlayLikeCurlVisualSpreadWindow(
				currentOrdinal = ordinal,
				pageCount = profile.pageCount,
				readerDirection = profile.readerDirection
			).current.let { listOf(it.physicalLeftOrdinal, it.physicalRightOrdinal).distinct() }
		}
		return ordinals.mapNotNull { leafOrdinal ->
			val image = deck.value(leafOrdinal) ?: return@mapNotNull null
			runCatching { image.leaf to image.layout.displayRectInHost(image.leaf) }.getOrNull()
		}.toMap()
	}

	private fun setSurfaceReadingDirection(profile: ReaderPlayLikeCurlRasterProfile) {
		surfaceView.setReadingDirection(
			if (profile.readerDirection == ReaderPlayLikeCurlReaderDirection.Rtl) {
				ReadingDirection.RIGHT_TO_LEFT
			} else {
				ReadingDirection.LEFT_TO_RIGHT
			}
		)
	}

	private fun submitLibraryDeck(
		pages: PreparedPages,
		ordinal: Int,
		role: ReaderDeckSubmissionRole,
		preparationGeneration: Long = this.preparationGeneration
	) {
		if (
			pages.obsolete ||
				destroyed ||
				!enabled ||
				!attached ||
				preparationGeneration != this.preparationGeneration ||
				failedPreparationGeneration == preparationGeneration
		) return
		val generationId = nextDeckGeneration++
		val deck = runCatching {
			buildLibraryDeck(pages, ordinal, generationId)
		}.getOrElse { error ->
			if (role == ReaderDeckSubmissionRole.Active) {
				updateReadiness(
					textureDeck = ReaderTextureDeckState.Failed,
					interaction = ReaderPageInteractionState.Failed,
					reason = "deck-build-failed:$ordinal"
				)
			}
			Logger.e(
				ReaderPlayLikeCurlFoliateControllerTag,
				"Failed to build PlayLikeCurl deck ordinal=$ordinal phase=$preparationPhase " +
					"leaves=${pages.deckLeafRectSummary(ordinal)}",
				error
			)
			// The same prepared pages rebuild the same deck: retry a bounded number of times
			// instead of spinning on refresh (a deck can only change once its pages do).
			val failureKey = pages.profile to ordinal
			deckBuildFailures = if (deckBuildFailureKey == failureKey) deckBuildFailures + 1 else 1
			deckBuildFailureKey = failureKey
			if (deckBuildFailures <= ReaderPlayLikeCurlMaxDeckBuildRetries) {
				requestPrewarmIfIdle("deck-build-failed")
			} else if (deckBuildFailures == ReaderPlayLikeCurlMaxDeckBuildRetries + 1) {
				logActivationState(
					event = "deck-build-abandoned",
					detail = "ordinal=$ordinal failures=$deckBuildFailures"
				)
			}
			return
		}
		deckBuildFailureKey = null
		deckBuildFailures = 0
		deckDiagnosticTracker?.begin(
			generation = generationId,
			repairAttempt = null,
			role = role
		)
		updateSurfaceBounds()
		logActivationState(
			event = "deck-submitted",
			detail = "generation=$generationId ordinal=$ordinal role=$role " +
				"orientation=${pages.profile.orientation}"
		)
		setSurfaceReadingDirection(pages.profile)
		var ownershipTransferred = false
		val result = try {
			submissionCallbackFence.submit(generationId) {
				surfaceView.submitDeckWithResult(deck) {
					ownershipTransferred = true
					acceptLibraryDeckOwnership(
						pages,
						ordinal,
						generationId,
						role,
						preparationGeneration
					)
				}
			}
		} catch (failure: Throwable) {
			deckDiagnosticTracker?.cancel(generationId)
			if (ownershipTransferred) {
				rollbackAcceptedLibraryDeck(generationId, role, failure)
			}
			throw failure
		}
		if (result.status == PageSurfaceDeckSubmissionResult.Status.REJECTED) {
			deckDiagnosticTracker?.cancel(generationId)
			releaseRejectedLibraryDeck(pages, role)
			if (role == ReaderDeckSubmissionRole.Active) storedPageRelocationOrdinal = null
			when (role) {
				ReaderDeckSubmissionRole.Active -> updateReadiness(
					textureDeck = ReaderTextureDeckState.Failed,
					interaction = ReaderPageInteractionState.Failed,
					reason = "deck-rejected:$generationId:${result.rejectionReason}"
				)
				ReaderDeckSubmissionRole.Pending -> updateReadiness(
					pendingTextureDeck = ReaderTextureDeckState.Failed,
					reason = "pending-deck-rejected:$generationId:${result.rejectionReason}"
				)
			}
			Logger.w(
				ReaderPlayLikeCurlFoliateControllerTag,
				"PlayLikeCurl deck rejected generation=$generationId " +
					"reason=${result.rejectionReason}"
			)
			return
		}
		check(
			result.status == PageSurfaceDeckSubmissionResult.Status.ACCEPTED &&
				ownershipTransferred
		) { "Fresh library deck submission did not transfer renderer ownership" }
		deckDiagnosticTracker?.submitted(
			generation = generationId,
			active = activeDeckGenerationId,
			pending = pendingDeckGenerationId
		)
	}

	private fun acceptLibraryDeckOwnership(
		pages: PreparedPages,
		ordinal: Int,
		generationId: Long,
		role: ReaderDeckSubmissionRole,
		preparationGeneration: Long
	) {
		generationOwners[generationId] = pages
		pages.generations += generationId
		generationRoles[generationId] = role
		generationPreparationGenerations[generationId] = preparationGeneration
		when (role) {
			ReaderDeckSubmissionRole.Active -> {
				activeDeckGenerationId = generationId
				notifyPreparedActiveDeckChanged(null)
			}
			ReaderDeckSubmissionRole.Pending -> {
				pendingDeckGenerationId = generationId
				pendingDeckOrdinal = ordinal
				updateReadiness(
					pendingTextureDeck = ReaderTextureDeckState.Preparing,
					reason = "pending-deck-submitting:$generationId"
				)
			}
		}
	}

	private fun releaseRejectedLibraryDeck(
		pages: PreparedPages,
		role: ReaderDeckSubmissionRole
	) {
		if (role != ReaderDeckSubmissionRole.Active || activePages !== pages) return
		activePages = null
		pages.obsolete = true
		closeIfUnused(pages)
	}

	private fun rollbackAcceptedLibraryDeck(
		generationId: Long,
		role: ReaderDeckSubmissionRole,
		failure: Throwable
	) {
		try {
			if (generationRoles[generationId] == role || generationId in generationOwners) {
				releaseGeneration(generationId)
			}
		} catch (cleanupFailure: Throwable) {
			if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
		}
		try {
			surfaceView.releaseDeck(generationId)
		} catch (cleanupFailure: Throwable) {
			if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
		}
	}

	private fun updateSurfaceBounds() {
		val params = surfaceView.layoutParams ?: return
		if (
			params.width == ViewGroup.LayoutParams.MATCH_PARENT &&
			params.height == ViewGroup.LayoutParams.MATCH_PARENT
		) {
			return
		}
		params.width = ViewGroup.LayoutParams.MATCH_PARENT
		params.height = ViewGroup.LayoutParams.MATCH_PARENT
		surfaceView.layoutParams = params
		surfaceView.requestLayout()
		logActivationState(
			event = "surface-bounds-updated",
			detail = "width=match-parent height=match-parent host=${host.width}x${host.height}"
		)
	}

	private fun ReaderPlayLikeCurlRasterLayout.displayRectInHost(
		leaf: ReaderPlayLikeCurlFoliateLeaf
	) = run {
		val location = IntArray(2)
		host.getLocationInWindow(location)
		checkNotNull(
			displayRect(
				leaf = leaf,
				rendererLeftInWindow = location[0],
				rendererTopInWindow = location[1],
				rendererWidth = host.width,
				rendererHeight = host.height
			)
		) { "Physical page placement does not fit the renderer host" }
	}

	private fun ReaderPlayLikeCurlRasterLayout.clippingRectInHost() = run {
		val location = IntArray(2)
		host.getLocationInWindow(location)
		val left = surfaceRectInWindow.left.toLong() - location[0]
		val top = surfaceRectInWindow.top.toLong() - location[1]
		val right = surfaceRectInWindow.right.toLong() - location[0]
		val bottom = surfaceRectInWindow.bottom.toLong() - location[1]
		check(
			left >= 0L &&
				top >= 0L &&
				right <= host.width.toLong() &&
				bottom <= host.height.toLong() &&
				right > left &&
				bottom > top
		) { "Physical clipping geometry does not fit the renderer host" }
		karacken.curl.PageDisplayRect(
			left.toInt(),
			top.toInt(),
			right.toInt(),
			bottom.toInt()
		)
	}

	private fun ReaderPlayLikeCurlRasterLayout.pageBackingRectInHost(
		leaf: ReaderPlayLikeCurlFoliateLeaf
	) = run {
		val location = IntArray(2)
		host.getLocationInWindow(location)
		pageBackingRect(
			leaf = leaf,
			rendererLeftInWindow = location[0],
			rendererTopInWindow = location[1],
			rendererWidth = host.width,
			rendererHeight = host.height
		)
	}

	private fun PreparedPages.page(
		generationId: Long,
		ordinal: Int,
		referenceRects: Map<ReaderPlayLikeCurlFoliateLeaf, karacken.curl.PageDisplayRect> = emptyMap()
	): PageImage<Bitmap> {
		val image = checkNotNull(deck.value(ordinal)) {
			"Missing prepared Foliate page $ordinal for ${profile.orientation}"
		}
		val displayRect = readerPlayLikeCurlAlignedDisplayRect(
			image.layout.displayRectInHost(image.leaf),
			referenceRects[image.leaf]
		)
		val material = PageMaterial(
			generationId,
			image.material.frontPaperColorArgb,
			image.material.reversePaperColorArgb,
			image.material.fixedBorderColorArgb,
			if (image.layout.carriesCase) PageMaterial.TRANSPARENT_UNCOVERED_BACKGROUND
			else readerPlayLikeCurlBackCoverColorArgb(backCoverTint, image.paperColorArgb)
				?: image.material.uncoveredBackgroundColorArgb,
			image.leaf.pageLeafRole(),
			displayRect,
			image.layout.clippingRectInHost(),
			image.layout.pageBackingRectInHost(image.leaf),
			image.layout.fixedBorderWidthPx
		)
		return PageImage(
			generationId,
			readerPlayLikeCurlLogicalPageId(profile, ordinal),
			ordinal,
			image.bitmap.width,
			image.bitmap.height,
			displayRect,
			image.bitmap,
			material
		)
	}

	private fun PreparedPages.filler(
		generationId: Long,
		role: ReaderPlayLikeCurlDeckSlotRole,
		sourcePageIndex: Int,
		leaf: ReaderPlayLikeCurlPhysicalLeaf,
		fallbackOrdinal: Int
	): PageImage<Bitmap> {
		val borrowed = checkNotNull(deck.value(fallbackOrdinal)) {
			"Missing filler lease page $fallbackOrdinal for ${profile.orientation}"
		}
		val foliateLeaf = readerPlayLikeCurlFillerFoliateLeaf(profile.orientation, leaf)
		val displayRect = borrowed.layout.displayRectInHost(foliateLeaf)
		val material = PageMaterial(
			generationId,
			borrowed.material.frontPaperColorArgb,
			borrowed.material.reversePaperColorArgb,
			borrowed.material.fixedBorderColorArgb,
			if (borrowed.layout.carriesCase) PageMaterial.TRANSPARENT_UNCOVERED_BACKGROUND
			else readerPlayLikeCurlBackCoverColorArgb(backCoverTint, borrowed.paperColorArgb)
				?: borrowed.material.uncoveredBackgroundColorArgb,
			foliateLeaf.pageLeafRole(),
			displayRect,
			borrowed.layout.clippingRectInHost(),
			borrowed.layout.pageBackingRectInHost(foliateLeaf),
			borrowed.layout.fixedBorderWidthPx
		)
		return PageImage.filler(
			generationId,
			"filler-${role.name}-$sourcePageIndex-${leaf.name}",
			fallbackOrdinal,
			borrowed.bitmap.width,
			borrowed.bitmap.height,
			displayRect,
			borrowed.bitmap,
			material
		)
	}

	private fun PreparedPages.closedBookPage(
		generationId: Long,
		leaf: ReaderPlayLikeCurlPhysicalLeaf,
		fallbackOrdinal: Int
	): PageImage<Bitmap>? {
		if (closedBookDisabled) return null
		val renderer = closedBookPageRenderer ?: return null
		val borrowed = deck.value(fallbackOrdinal) ?: return null
		val foliateLeaf = readerPlayLikeCurlFillerFoliateLeaf(profile.orientation, leaf)
		val displayRect = borrowed.layout.displayRectInHost(foliateLeaf)
		val location = IntArray(2)
		host.getLocationInWindow(location)
		val region = android.graphics.Rect(
			displayRect.leftPx + location[0],
			displayRect.topPx + location[1],
			displayRect.rightPx + location[0],
			displayRect.bottomPx + location[1]
		)
		val width = borrowed.bitmap.width
		val height = borrowed.bitmap.height
		val key = "${renderer.revision}:${region.flattenToString()}:${width}x$height"
		val bitmap = closedBookBitmaps[key]?.takeUnless(Bitmap::isRecycled)
			?: renderer.render(region, width, height)?.also { rendered ->
				closedBookBitmaps[key] = rendered
				while (closedBookBitmaps.size > 2) {
					closedBookBitmaps.remove(closedBookBitmaps.keys.first())
				}
			}
			?: return null
		val material = PageMaterial(
			generationId,
			borrowed.material.frontPaperColorArgb,
			borrowed.material.reversePaperColorArgb,
			borrowed.material.fixedBorderColorArgb,
			if (borrowed.layout.carriesCase) PageMaterial.TRANSPARENT_UNCOVERED_BACKGROUND
			else readerPlayLikeCurlBackCoverColorArgb(backCoverTint, borrowed.paperColorArgb)
				?: borrowed.material.uncoveredBackgroundColorArgb,
			foliateLeaf.pageLeafRole(),
			displayRect,
			borrowed.layout.clippingRectInHost(),
			borrowed.layout.pageBackingRectInHost(foliateLeaf),
			borrowed.layout.fixedBorderWidthPx
		)
		return PageImage(
			generationId,
			"$ReaderPlayLikeCurlClosedBookPagePrefix${profile.sourceIdentity}:" +
				foliateLeaf.name.lowercase(),
			fallbackOrdinal,
			bitmap.width,
			bitmap.height,
			displayRect,
			bitmap,
			material
		).also {
			closedBookDeckGenerations += generationId
			while (closedBookDeckGenerations.size > 8) {
				closedBookDeckGenerations.remove(closedBookDeckGenerations.first())
			}
		}
	}

	/**
	 * The curl landed on the closed book before the first page. As with a boundary rejection nothing
	 * navigates: the native shell cover takes over. The surface keeps presenting the closed book
	 * (drawn from the shell cover's own pixels) until the cover's invalidation hides it, so page 1
	 * never flashes in between. If the cover does not appear, the escape hatch hides the surface and
	 * re-prepares the current page instead of leaving the closed book stranded.
	 */
	private fun completeClosedBookSettlement(gestureId: Long, generationId: Long) {
		if (!finishGesture(
				gestureId,
				ReaderPageGestureTerminalOutcome.RejectedBoundary,
				ReaderPageGestureTerminalDetail.RendererRejected(
					generationId,
					GestureRejectionReason.BOUNDARY
				)
			)
		) {
			return
		}
		discardPendingDeck("closed-book")
		Logger.i(
			ReaderPlayLikeCurlFoliateControllerTag,
			"PlayLikeCurl closed-book endpoint reached generation=$generationId ordinal=$currentOrdinal"
		)
		val requestGenerationAtEndpoint = requestGeneration
		onBoundaryTurn(ReaderPageTurnDirection.Previous)
		host.postDelayed({
			if (destroyed || requestGeneration != requestGenerationAtEndpoint) return@postDelayed
			invalidate("closed-book-cover-absent")
			onRequestPrewarm()
		}, ReaderClosedBookCoverHandoffTimeoutMillis)
	}

	private fun onHandoffAttemptEvent(
		event: ReaderWebViewVisualHandoffAttemptEvent
	) {
		when (event) {
			is ReaderWebViewVisualHandoffAttemptEvent.Started -> {
				handoffDiagnosticStarts[event.handoffAttemptId] =
					diagnostics?.now() ?: 0L
				relocationQueue.head()?.takeIf { request ->
					request.token.value == event.relocationToken
				}?.let { request ->
					handoffDiagnosticTargets[event.handoffAttemptId] =
						request.destinationOrdinal
				}
			}
			is ReaderWebViewVisualHandoffAttemptEvent.Terminal -> {
				val startedAt =
					handoffDiagnosticStarts.remove(event.handoffAttemptId) ?: return
				val target = handoffDiagnosticTargets.remove(event.handoffAttemptId)
					?: return
				diagnostics?.handoff(
					handoffAttemptId = event.handoffAttemptId,
					token = event.relocationToken,
					target = target,
					visualState = event.visualStateCompleted,
					nextFrame = event.nextFrameCompleted,
					result = event.result.toDiagnosticResult(),
					startedAtMs = startedAt,
					qaFaultCorrelation = event.qaFaultCorrelation
				)
				if (
					event.qaFaultCorrelation != null &&
					(event.result as? ReaderWebViewVisualHandoffResult.Failed)
						?.reason == ReaderWebViewVisualHandoffFailure.TimedOut
				) {
					staleHandoffDiagnosticStarts[event.handoffAttemptId] = startedAt
				}
			}
			is ReaderWebViewVisualHandoffAttemptEvent.StalePhysicalCallbackReleased -> {
				val startedAt = staleHandoffDiagnosticStarts.remove(
					event.handoffAttemptId
				) ?: return
				val request = relocationQueue.head()?.takeIf { candidate ->
					candidate.token.value == event.relocationToken
				} ?: return
				diagnostics?.handoff(
					handoffAttemptId = event.handoffAttemptId,
					token = event.relocationToken,
					target = request.destinationOrdinal,
					visualState = false,
					nextFrame = false,
					result =
						ReaderPageHandoffDiagnosticResult.StalePhysicalCallbackReleased,
					startedAtMs = startedAt,
					qaFaultCorrelation = event.qaFaultCorrelation
				)
			}
		}
	}

	private fun emitRelocationDiagnostic(
		request: ReaderPageRelocationRequest,
		state: ReaderPageRelocationDiagnosticState,
		terminal: Boolean = false,
		rejectionReason: ReaderPageRelocationDiagnosticRejectionReason =
			ReaderPageRelocationDiagnosticRejectionReason.None,
		qaFaultCorrelation: ReaderPageQaFaultCorrelation? = null
	) {
		val startedAt = relocationDiagnosticStarts[request.token.value] ?: return
		val correlation = qaFaultCorrelation
			?: relocationVisualHandoffCoordinator.qaFaultCorrelation(
				request.token.value
			)
			?: relocationQaFaultCorrelations[request.token.value]
		diagnostics?.relocation(
			request = request,
			state = state,
			queueDepth = relocationQueue.ownershipSnapshot().queued,
			startedAtMs = startedAt,
			rejectionReason = rejectionReason,
			qaFaultCorrelation = correlation
		)
		if (terminal) relocationDiagnosticStarts.remove(request.token.value)
		if (terminal) relocationQaFaultCorrelations.remove(request.token.value)
	}

	private fun validateLivePresentation(
		request: ReaderPageRelocationRequest,
		onValidated: (ReaderPageRelocationContentValidationResult) -> Unit
	): ReaderPageRelocationContentValidationHandle =
		validateLivePresentation(request, onValidated, hydrationBudget = 2)

	private fun validateLivePresentation(
		request: ReaderPageRelocationRequest,
		onValidated: (ReaderPageRelocationContentValidationResult) -> Unit,
		hydrationBudget: Int
	): ReaderPageRelocationContentValidationHandle {
		val webView = webViewProvider()?.takeIf { it.isAttachedToWindow }
		val generationOwner = generationOwners[request.textureGeneration]
		val profile = generationOwner?.profile
		val foregroundMutationGeneration =
			relocationLiveDispatchCoordinator.mutationGeneration(request)
		if (
			webView == null ||
			activeDeckGenerationId != request.textureGeneration ||
			generationOwner == null ||
			profile == null ||
			foregroundMutationGeneration == null ||
			profile.rasterGeneration != request.rasterGeneration ||
			!livePresentationValidationIsCurrent(
				request,
				generationOwner,
				foregroundMutationGeneration
			)
		) {
			invalidateLivePresentation(request, "preconditions", onValidated)
			return ReaderPageRelocationContentValidationHandle.Completed
		}
		val kind = profile.transitionKind()
		val snapshotPageIndices = runCatching {
			profile.sourcePageIndex(request.destinationOrdinal) to
				profile.sourcePageIndex(request.sourceOrdinal)
		}.getOrNull()
		if (snapshotPageIndices == null) {
			invalidateLivePresentation(request, "source-index", onValidated)
			return ReaderPageRelocationContentValidationHandle.Completed
		}
		val expectedTarget = bundleSource.retainedCurrentLayoutSnapshot(
			pageIndex = snapshotPageIndices.first,
			kind = kind,
			expectedGeneration = request.rasterGeneration,
			expectedQuality = profile.quality
		)
		if (expectedTarget == null) {
			if (hydrationBudget > 0) {
				return hydrateLivePresentationSnapshot(
					request = request,
					webView = webView,
					pageIndex = snapshotPageIndices.first,
					kind = kind,
					hydrationBudget = hydrationBudget,
					onValidated = onValidated
				)
			}
			invalidateLivePresentation(request, "target-snapshot", onValidated)
			return ReaderPageRelocationContentValidationHandle.Completed
		}
		val expectedSource = if (snapshotPageIndices.second == snapshotPageIndices.first) {
			null
		} else {
			val retained = bundleSource.retainedCurrentLayoutSnapshot(
				pageIndex = snapshotPageIndices.second,
				kind = kind,
				expectedGeneration = request.rasterGeneration,
				expectedQuality = profile.quality
			)
			if (retained == null) {
				expectedTarget.release()
				if (hydrationBudget > 0) {
					return hydrateLivePresentationSnapshot(
						request = request,
						webView = webView,
						pageIndex = snapshotPageIndices.second,
						kind = kind,
						hydrationBudget = hydrationBudget,
						onValidated = onValidated
					)
				}
				invalidateLivePresentation(request, "source-snapshot", onValidated)
				return ReaderPageRelocationContentValidationHandle.Completed
			}
			retained
		}
		if (
			!livePresentationValidationIsCurrent(
				request,
				generationOwner,
				foregroundMutationGeneration
			)
		) {
			expectedTarget.release()
			expectedSource?.release()
			invalidateLivePresentation(request, "stale-after-snapshots", onValidated)
			return ReaderPageRelocationContentValidationHandle.Completed
		}
		retainInlineHandoffSnapshot(request, expectedTarget)
		return try {
			bundleSource.validateLivePresentation(
				webView = webView,
				rendererSurface = surfaceView,
				request = request,
				foregroundMutationGeneration = foregroundMutationGeneration,
				expectedTarget = expectedTarget,
				expectedSource = expectedSource,
				isStillCurrent = {
					livePresentationValidationIsCurrent(
						request,
						generationOwner,
						foregroundMutationGeneration
					)
				},
				onValidated = { result ->
					val fencedResult = if (
						livePresentationValidationIsCurrent(
							request,
							generationOwner,
							foregroundMutationGeneration
						)
					) {
						result
					} else {
						ReaderPageRelocationContentValidationResult.Invalidated
					}
					if (fencedResult == ReaderPageRelocationContentValidationResult.Invalidated) {
						Logger.w(
							ReaderPlayLikeCurlFoliateControllerTag,
							"PlayLikeCurl live validation invalidated target=${request.destinationOrdinal} " +
								"reason=${if (result == fencedResult) "bundle" else "fence"}"
						)
						clearRetainedInlineHandoffSnapshot(request)
					}
					onValidated(fencedResult)
				}
			)
		} catch (failure: Throwable) {
			clearRetainedInlineHandoffSnapshot(request)
			throw failure
		}
	}

	/**
	 * The in-memory snapshot cache is small and shared with background prefetch, so a durable
	 * page can be absent when its turn is validated. Missing evidence is rehydrated from the
	 * persistent raster store instead of invalidating the turn (which would block the reader
	 * mid-chapter); only a genuine hydration miss invalidates.
	 */
	private fun hydrateLivePresentationSnapshot(
		request: ReaderPageRelocationRequest,
		webView: WebView,
		pageIndex: Int,
		kind: ReaderPageTurnTransitionKind,
		hydrationBudget: Int,
		onValidated: (ReaderPageRelocationContentValidationResult) -> Unit
	): ReaderPageRelocationContentValidationHandle {
		val reference = bundleSource.retainedReferenceSnapshot(pageIndex, kind)
		if (reference == null) {
			invalidateLivePresentation(request, "snapshot-reference-unavailable", onValidated)
			return ReaderPageRelocationContentValidationHandle.Completed
		}
		var cancelled = false
		var next: ReaderPageRelocationContentValidationHandle? = null
		val hydration = try {
			bundleSource.hydrateSnapshot(
				webView = webView,
				pageIndex = pageIndex,
				kind = kind,
				reference = reference
			) { hydrated ->
				hydrated?.release()
				if (cancelled) return@hydrateSnapshot
				next = if (hydrated == null) {
					invalidateLivePresentation(request, "snapshot-hydration-miss", onValidated)
					ReaderPageRelocationContentValidationHandle.Completed
				} else {
					validateLivePresentation(request, onValidated, hydrationBudget - 1)
				}
			}
		} finally {
			reference.release()
		}
		return ReaderPageRelocationContentValidationHandle {
			next?.cancel() ?: run {
				cancelled = true
				hydration.cancel()
				true
			}
		}
	}

	private fun invalidateLivePresentation(
		request: ReaderPageRelocationRequest,
		reason: String,
		onValidated: (ReaderPageRelocationContentValidationResult) -> Unit
	) {
		Logger.w(
			ReaderPlayLikeCurlFoliateControllerTag,
			"PlayLikeCurl live validation invalidated target=${request.destinationOrdinal} " +
				"reason=$reason activeDeck=$activeDeckGenerationId texture=${request.textureGeneration}"
		)
		onValidated(ReaderPageRelocationContentValidationResult.Invalidated)
	}

	private fun retainInlineHandoffSnapshot(
		request: ReaderPageRelocationRequest,
		snapshot: ReaderPageSlideSnapshot
	) {
		snapshot.retain()
		clearRetainedInlineHandoffSnapshot()
		retainedInlineHandoffSnapshot = RetainedInlineHandoffSnapshot(request, snapshot)
	}

	private fun takeInlineHandoffSnapshot(
		request: ReaderPageRelocationRequest
	): ReaderPageSlideSnapshot? {
		val retained = retainedInlineHandoffSnapshot ?: return null
		retainedInlineHandoffSnapshot = null
		return if (retained.request == request) {
			retained.snapshot
		} else {
			retained.snapshot.release()
			null
		}
	}

	private fun clearRetainedInlineHandoffSnapshot(
		request: ReaderPageRelocationRequest
	) {
		if (retainedInlineHandoffSnapshot?.request != request) return
		clearRetainedInlineHandoffSnapshot()
	}

	private fun clearRetainedInlineHandoffSnapshot() {
		retainedInlineHandoffSnapshot?.snapshot?.release()
		retainedInlineHandoffSnapshot = null
	}

	private fun livePresentationValidationIsCurrent(
		request: ReaderPageRelocationRequest,
		generationOwner: PreparedPages,
		foregroundMutationGeneration: ReaderForegroundWebViewMutationGeneration
	): Boolean =
		!destroyed &&
			enabled &&
			relocationLiveDispatchCoordinator.isCurrent(
				request,
				foregroundMutationGeneration
			) &&
			!hasStaticRasterShieldOwnership() &&
			surfaceView.isAttachedToWindow &&
			surfaceView.isShown &&
			surfaceView.visibility == View.VISIBLE &&
			surfaceView.alpha > 0f &&
			surfaceView.holder.surface.isValid &&
			activeDeckGenerationId == request.textureGeneration &&
			generationOwners[request.textureGeneration] === generationOwner &&
			generationOwner.profile.rasterGeneration == request.rasterGeneration &&
			relocationQueue.matchesAcknowledgedHead(
				token = request.token.value,
				rasterGeneration = request.rasterGeneration,
				textureGeneration = request.textureGeneration,
				foliateSessionId = request.foliateSessionId,
				destinationOrdinal = request.destinationOrdinal
			) &&
			relocationVisualState().let { state ->
				state.attached &&
					state.resumed &&
					state.foliateSessionId == request.foliateSessionId &&
					state.webViewOrdinal == request.destinationOrdinal &&
					state.rasterGeneration == request.rasterGeneration &&
					state.textureGeneration == request.textureGeneration
			}

	private fun relocationVisualState(): ReaderPageRelocationVisualState {
		val preparedGeneration = activeDeckGenerationId?.takeIf { generationId ->
			generationId in preparedDeckGenerations
		}?.let { generationId ->
			generationOwners[generationId]?.profile?.rasterGeneration?.let { rasterGeneration ->
				generationId to rasterGeneration
			}
		}
		return ReaderPageRelocationVisualState(
			attached = attached && webViewProvider()?.isAttachedToWindow == true,
			resumed = hostResumed,
			foliateSessionId = currentFoliateSessionId,
			webViewOrdinal = currentWebViewOrdinal,
			rasterGeneration = preparedGeneration?.second,
			textureGeneration = preparedGeneration?.first
		)
	}

	private fun retryRelocationVisualHandoffAttached() {
		val sessionId = currentFoliateSessionId ?: return
		val ordinal = currentWebViewOrdinal ?: return
		relocationVisualHandoffCoordinator.onRetryEvent(
			ReaderPageRelocationVisualRetryEvent.Attached(sessionId, ordinal)
		)
	}

	private fun retryRelocationVisualHandoffResumed() {
		val sessionId = currentFoliateSessionId ?: return
		val ordinal = currentWebViewOrdinal ?: return
		relocationVisualHandoffCoordinator.onRetryEvent(
			ReaderPageRelocationVisualRetryEvent.Resumed(sessionId, ordinal)
		)
	}

	private fun retryRelocationVisualHandoffForPreparedDeck(generationId: Long) {
		val state = relocationVisualState()
		if (state.textureGeneration != generationId) return
		val sessionId = state.foliateSessionId ?: return
		val ordinal = state.webViewOrdinal ?: return
		val rasterGeneration = state.rasterGeneration ?: return
		relocationVisualHandoffCoordinator.onRetryEvent(
			ReaderPageRelocationVisualRetryEvent.Reprepared(
				foliateSessionId = sessionId,
				destinationOrdinal = ordinal,
				rasterGeneration = rasterGeneration,
				textureGeneration = generationId
			)
		)
	}

	private fun replaceRelocationDiagnosticIdentity(
		original: ReaderPageRelocationRequest,
		replacement: ReaderPageRelocationRequest
	) {
		check(relocationLiveDispatchCoordinator.replace(original, replacement)) {
			"Recovery replacement lost exact foreground ownership"
		}
		if (failedLivePresentationGeneration?.matches(original) == true) {
			failedLivePresentationGeneration =
				FailedLivePresentationGeneration(replacement)
		}
		clearRetainedInlineHandoffSnapshot()
		relocationDiagnosticStarts.remove(original.token.value)?.let { startedAt ->
			relocationDiagnosticStarts[replacement.token.value] = startedAt
		}
		relocationQaFaultCorrelations.transfer(
			originalToken = original.token.value,
			replacementToken = replacement.token.value
		)
	}

	private fun completeRelocationVisualHandoff(
		request: ReaderPageRelocationRequest
	) {
		check(relocationLiveDispatchCoordinator.complete(request)) {
			"Committed WebView exposure lost exact foreground ownership"
		}
		emitRelocationDiagnostic(
			request,
			ReaderPageRelocationDiagnosticState.Completed,
			terminal = true
		)
		retainsRejectedSurfaceInputShield = false
		if (failedLivePresentationGeneration != null) {
			failedLivePresentationGeneration = null
			livePresentationRecoveryRequest.clear()
			updateReadiness(
				interaction = preparedInteractionState(),
				reason = "visual-handoff-replacement-validated"
			)
		}
		onOwnershipDiagnosticRequested(ReaderPageOwnershipPhase.SteadyState)
	}

	private fun releaseTerminalContentFailure(
		request: ReaderPageRelocationRequest,
		failure: ReaderWebViewVisualHandoffFailure
	) {
		val presentationFailed = failure == ReaderWebViewVisualHandoffFailure.PresentationFailed
		val rejectionReason = if (presentationFailed) {
			ReaderPageRelocationDiagnosticRejectionReason.PresentationFailed
		} else {
			ReaderPageRelocationDiagnosticRejectionReason.ContentRejected
		}
		check(
			relocationLiveDispatchCoordinator.fail(request, rejectionReason)
		) { "Content rejection lost exact foreground ownership" }
		emitRelocationDiagnostic(
			request = request,
			state = ReaderPageRelocationDiagnosticState.Rejected,
			rejectionReason = rejectionReason,
			terminal = true
		)
		takeInlineHandoffSnapshot(request)?.release()
		val recoveryStillCurrent =
			readerTerminalContentFailureRecoveryStillCurrent(
				destroyed = destroyed,
				failedGenerationMatches =
					failedLivePresentationGeneration?.matches(request) == true,
				currentOrdinal = currentOrdinal,
				destinationOrdinal = request.destinationOrdinal,
				hasNewerSurfacePresentationOwner =
					hasNewerSurfacePresentationOwner(request.gestureId)
			)
		if (!recoveryStillCurrent) {
			Logger.e(
				ReaderPlayLikeCurlFoliateControllerTag,
				"PlayLikeCurl terminal content rejection became stale " +
					"gestureId=${request.gestureId}"
			)
			// Escape hatch: the head is gone and a newer gesture owns the prepared page on screen,
			// so its failure must not keep the reader latched in Failed (rejecting every touch).
			if (failedLivePresentationGeneration?.matches(request) == true) {
				failedLivePresentationGeneration = null
				retainsRejectedSurfaceInputShield = false
				livePresentationRecoveryRequest.clear()
				updateReadiness(
					interaction = preparedInteractionState(),
					reason = "visual-handoff-failure-superseded"
				)
			}
			return
		}
		blockTerminalContentFailureRecovery(
			failedGestureId = request.gestureId,
			reason = if (presentationFailed) {
				"terminal-presentation-failed"
			} else {
				"terminal-content-rejected"
			}
		)
	}

	private fun releaseTerminalContentFailureAfterCancelledGesture(
		cancelledGestureId: Long,
		settledOrdinal: Int
	) {
		val failure = failedLivePresentationGeneration ?: return
		if (
			!readerCancelledGestureCanReleaseTerminalContentFailure(
				failedGestureId = failure.gestureId,
				cancelledGestureId = cancelledGestureId,
				currentOrdinal = currentOrdinal,
				settledOrdinal = settledOrdinal,
				presentedSurfaceGestureId = presentedSurfaceGestureId
			)
		) {
			return
		}
		blockTerminalContentFailureRecovery(
			failedGestureId = failure.gestureId,
			reason = "terminal-content-rejected-after-cancelled-gesture"
		)
	}

	private fun blockTerminalContentFailureRecovery(
		failedGestureId: Long,
		reason: String
	) {
		Logger.w(
			ReaderPlayLikeCurlFoliateControllerTag,
			"PlayLikeCurl terminal content rejection failed closed " +
				"gestureId=$failedGestureId reason=$reason"
		)
		retainsRejectedSurfaceInputShield = false
		failedLivePresentationGeneration = null
		livePresentationRecoveryRequest.request()
		inlineRasterShield.dismiss()
		hideSurface()
		// The rejected curl pixels are hidden and the live WebView is authoritative: keep reading
		// possible while the recovery deck rebuilds, and block only when no usable deck exists.
		updateReadiness(
			interaction = if (hasUsablePreparedActiveDeck()) {
				ReaderPageInteractionState.RefillingWorkingSet
			} else {
				ReaderPageInteractionState.BlockingProfileRegeneration
			},
			reason = "visual-handoff-content-rejection-blocked"
		)
		requestPrewarmIfIdle(reason)
		onOwnershipDiagnosticRequested(ReaderPageOwnershipPhase.SteadyState)
	}

	private fun publishRelocationVisualRecovery(
		request: ReaderPageRelocationRequest,
		reason: ReaderWebViewVisualHandoffFailure
	) {
		if (reason == ReaderWebViewVisualHandoffFailure.ContentRejected) {
			failedLivePresentationGeneration = FailedLivePresentationGeneration(request)
			retainsRejectedSurfaceInputShield = true
			onViewerContentInputSuppressed()
			Logger.e(
				ReaderPlayLikeCurlFoliateControllerTag,
				"PlayLikeCurl visual handoff content validation failed reason=$reason"
			)
			updateReadiness(
				interaction = ReaderPageInteractionState.Failed,
				reason = "visual-handoff-content-validation-failed"
			)
			// The rejected raster is stored: without discarding it every visit shows it again.
			onContentRejectedPage(request.destinationOrdinal)
			requestLivePresentationRecovery(reason)
			return
		}
		if (reason == ReaderWebViewVisualHandoffFailure.PresentationFailed) {
			failedLivePresentationGeneration = FailedLivePresentationGeneration(request)
			retainsRejectedSurfaceInputShield = true
			onViewerContentInputSuppressed()
			Logger.e(
				ReaderPlayLikeCurlFoliateControllerTag,
				"PlayLikeCurl visual handoff presentation failed reason=$reason"
			)
			updateReadiness(
				interaction = ReaderPageInteractionState.Failed,
				reason = "visual-handoff-presentation-failed"
			)
			// #55: retry on the deck that is current now; a newer deck ends the head terminally.
			relocationVisualState().textureGeneration
				?.let(::retryRelocationVisualHandoffForPreparedDeck)
			return
		}
		val state = relocationVisualState()
		Logger.w(
			ReaderPlayLikeCurlFoliateControllerTag,
			"PlayLikeCurl visual handoff invalidated reason=$reason " +
				"target=${request.destinationOrdinal} webView=${state.webViewOrdinal} " +
				"attached=${state.attached} resumed=${state.resumed} " +
				"session=${state.foliateSessionId == request.foliateSessionId} " +
				"raster=${request.rasterGeneration}/${state.rasterGeneration} " +
				"texture=${request.textureGeneration}/${state.textureGeneration} " +
				"activeDeck=$activeDeckGenerationId"
		)
		check(
			relocationLiveDispatchCoordinator.fail(
				request,
				ReaderPageRelocationDiagnosticRejectionReason.OwnershipInvalidated
			)
		) { "Visual handoff failure lost exact foreground ownership" }
	}

	private fun transferAndDispatchRelocation(
		request: ReaderPageRelocationRequest,
		claim: ReaderForegroundWebViewLiveClaim
	) {
		check(relocationLiveDispatchCoordinator.transfer(request, claim)) {
			"Committed relocation duplicated foreground ownership"
		}
		if (relocationQueue.occupiedCount() == 0) {
			check(
				relocationLiveDispatchCoordinator.fail(
					request,
					ReaderPageRelocationDiagnosticRejectionReason.OwnershipInvalidated
				)
			) { "Reentrant terminal drain lost exact foreground ownership" }
			return
		}
		// Browsing turns run on the raster deck; the live WebView catches up to the latest page
		// only once the reader stops turning, so its relocation, validation and handoff never
		// hold the next swipe.
		relocationQueue.supersedeUndispatched(request.token.value)
			.forEach(::retireSupersededRelocation)
		if (
			!relocationQueue.hasInFlightHead() &&
			relocationQueue.queuedCount() == 1 &&
			currentFoliateSessionId == request.foliateSessionId &&
			currentWebViewOrdinal == request.destinationOrdinal
		) {
			check(relocationQueue.cancelTransferred(request.token.value)) {
				"Coalesced relocation was already dispatched"
			}
			retireSupersededRelocation(request)
			Logger.i(
				ReaderPlayLikeCurlFoliateControllerTag,
				"PlayLikeCurl relocation coalesced to live page target=${request.destinationOrdinal}"
			)
			hideSurfaceAfterGesture(request.gestureId)
			return
		}
		restartBrowseIdleRelocationDispatch()
	}

	/**
	 * Browsing never waits for the live WebView. A swipe made while the catch-up to the last
	 * turned page is still loading or validating behind the curl surface abandons that
	 * catch-up; the turn runs on the prepared rasters and the catch-up restarts once browsing
	 * idles again. Where the WebView ended up is unknown, so the next catch-up always dispatches.
	 */
	private fun yieldLiveCatchUpToNewerTurn() {
		if (destroyed || !relocationQueue.hasInFlightHead()) return
		val head = relocationQueue.head() ?: return
		if (!relocationVisualHandoffCoordinator.yieldToNewerTurn(head)) return
		relocationDispatchTimeout.cancel(head)
		retireSupersededRelocation(head)
		currentWebViewOrdinal = null
		webViewPositionUnknownAfterYield = true
		Logger.i(
			ReaderPlayLikeCurlFoliateControllerTag,
			"PlayLikeCurl live catch-up yielded to newer turn target=${head.destinationOrdinal}"
		)
	}

	private fun retireSupersededRelocation(request: ReaderPageRelocationRequest) {
		check(relocationLiveDispatchCoordinator.complete(request)) {
			"Superseded relocation lost exact foreground ownership"
		}
		emitRelocationDiagnostic(
			request,
			ReaderPageRelocationDiagnosticState.Rejected,
			rejectionReason = ReaderPageRelocationDiagnosticRejectionReason.Superseded,
			terminal = true
		)
	}

	private fun restartBrowseIdleRelocationDispatch() {
		mainHandler.removeCallbacks(browseIdleRelocationDispatch)
		browseIdleRelocationPending = false
		if (
			destroyed ||
			relocationQueue.queuedCount() == 0 ||
			relocationQueue.hasInFlightHead()
		) {
			return
		}
		browseIdleRelocationPending =
			mainHandler.postDelayed(browseIdleRelocationDispatch, ReaderPageRelocationBrowseIdleMillis)
	}

	// Attachment, content-ready and similar host events retry a stalled dispatch; they must not
	// start the live catch-up while the reader is still turning pages.
	private fun dispatchNextRelocationUnlessBrowsing() {
		if (browseIdleRelocationPending) return
		dispatchNextRelocation()
	}

	private fun dispatchRelocationOnceBrowsingIdles() {
		browseIdleRelocationPending = false
		if (destroyed || relocationQueue.hasInFlightHead()) return
		val head = relocationQueue.head() ?: return
		// A paused reader keeps the catch-up queued; resuming restarts the idle wait.
		if (!hostResumed) return
		if (
			activeGestureId != null ||
			trackingDeferredSwipe != null ||
			queuedDeferredSwipes.isNotEmpty()
		) {
			restartBrowseIdleRelocationDispatch()
			return
		}
		dispatchQueuedRelocationNow(trigger = "browse-idle")
	}

	private fun dispatchQueuedRelocationNow(trigger: String) {
		browseIdleRelocationPending = false
		if (destroyed || relocationQueue.hasInFlightHead()) return
		val head = relocationQueue.head() ?: return
		Logger.i(
			ReaderPlayLikeCurlFoliateControllerTag,
			"PlayLikeCurl $trigger relocation dispatched target=${head.destinationOrdinal}"
		)
		try {
			dispatchNextRelocation()
		} catch (failure: Throwable) {
			relocationLiveDispatchCoordinator.fail(
				head,
				ReaderPageRelocationDiagnosticRejectionReason.JavascriptDispatchFailed
			)
			throw failure
		}
	}

	private fun dispatchRelocation(request: ReaderPageRelocationRequest) {
		check(relocationLiveDispatchCoordinator.dispatch(request)) {
			"Recovery relocation did not own exact foreground dispatch"
		}
	}

	private fun dispatchNextRelocation(): Boolean {
		val request = relocationQueue.commandToDispatch() ?: run {
			retryPassiveManifestAuthorityRecovery()
			return false
		}
		clearRetainedInlineHandoffSnapshot()
		return relocationLiveDispatchCoordinator.dispatch(request)
	}

	private fun relocationDispatchIsCurrent(
		request: ReaderPageRelocationRequest
	): Boolean =
		!destroyed &&
			enabled &&
			currentFoliateSessionId == request.foliateSessionId &&
			(
				relocationQueue.matchesDispatchedHead(
					token = request.token.value,
					rasterGeneration = request.rasterGeneration,
					textureGeneration = request.textureGeneration,
					foliateSessionId = request.foliateSessionId,
					destinationOrdinal = request.destinationOrdinal
				) ||
				relocationQueue.matchesAcknowledgedHead(
					token = request.token.value,
					rasterGeneration = request.rasterGeneration,
					textureGeneration = request.textureGeneration,
					foliateSessionId = request.foliateSessionId,
					destinationOrdinal = request.destinationOrdinal
				)
			)

	private fun dispatchExactVisualPage(
		request: ReaderPageRelocationRequest,
		generation: ReaderForegroundWebViewMutationGeneration
	): ReaderPageRelocationExactDispatchResult {
		clearRetainedInlineHandoffSnapshot()
		val webView = webViewProvider()?.takeIf { it.isAttachedToWindow }
			?: return ReaderPageRelocationExactDispatchResult.Rejected(
				ReaderPageRelocationDiagnosticRejectionReason.WebViewUnavailable
			)
		val command = JSONObject().apply {
			put("type", "goToVisualPage")
			put("pageIndex", request.destinationOrdinal)
			put("settleToken", request.token.value)
			put("settleGestureId", request.gestureId)
			put("settleSessionId", request.foliateSessionId)
			put("settleRasterGeneration", request.rasterGeneration)
			put("settleTextureGeneration", request.textureGeneration)
			put("settleForegroundMutationGeneration", generation.value)
		}
		Logger.i(
			ReaderPlayLikeCurlFoliateControllerTag,
			"PlayLikeCurl exact page dispatched pageIndex=${request.destinationOrdinal}"
		)
		try {
			webView.evaluateJavascript(ReaderWebRuntime.exactCatchUpScript(command.toString())) { }
		} catch (failure: Throwable) {
			Logger.e(
				ReaderPlayLikeCurlFoliateControllerTag,
				"PlayLikeCurl exact page dispatch failed " +
					"failureClass=${failure::class.simpleName ?: "unknown"}"
			)
			return ReaderPageRelocationExactDispatchResult.Rejected(
				ReaderPageRelocationDiagnosticRejectionReason.JavascriptDispatchFailed
			)
		}
		emitRelocationDiagnostic(
			request,
			ReaderPageRelocationDiagnosticState.Dispatched
		)
		relocationDispatchTimeout.arm(request)
		return ReaderPageRelocationExactDispatchResult.Dispatched
	}

	private fun rejectDispatchedRelocation(
		request: ReaderPageRelocationRequest,
		reason: ReaderPageRelocationDiagnosticRejectionReason
	) {
		val queueCurrent = relocationQueue.matchesDispatchedHead(
			token = request.token.value,
			rasterGeneration = request.rasterGeneration,
			textureGeneration = request.textureGeneration,
			foliateSessionId = request.foliateSessionId,
			destinationOrdinal = request.destinationOrdinal
		) || relocationQueue.matchesAcknowledgedHead(
			token = request.token.value,
			rasterGeneration = request.rasterGeneration,
			textureGeneration = request.textureGeneration,
			foliateSessionId = request.foliateSessionId,
			destinationOrdinal = request.destinationOrdinal
		)
		if (!queueCurrent) {
			return
		}
		cancelActiveGesture(
			ReaderPageLifecycleCancellationReason.RasterProfileInvalidated
		)
		currentOrdinal = readerPageRelocationDispatchRecoveryOrdinal(
			request = request,
			currentFoliateSessionId = currentFoliateSessionId,
			currentWebViewOrdinal = currentWebViewOrdinal
		)
		Logger.w(
			ReaderPlayLikeCurlFoliateControllerTag,
			"PlayLikeCurl dispatched relocation rejected " +
				"pageIndex=${request.destinationOrdinal} reason=$reason"
		)
		invalidate(
			reason = "relocation-dispatch-${reason.name}",
			relocationRejectionReason = reason
		)
		onOwnershipDiagnosticRequested(ReaderPageOwnershipPhase.SteadyState)
		if (enabled) onRequestPrewarm()
	}

	private fun confirmedDecklessPassiveAuthorityIsCurrent(): Boolean {
		val sessionId = currentFoliateSessionId
		val current = sessionId != null &&
			confirmedDecklessPassiveAuthority.isCurrent(
				foliateSessionId = sessionId,
				visualPageOrdinal = currentOrdinal,
				rasterGeneration = bundleSource.currentGeneration(),
				attached = attached && webViewProvider()?.isAttachedToWindow == true,
				foregroundMutationIsCurrent =
					foregroundWebViewOwnership::isMutationGenerationCurrent
			)
		if (!current) confirmedDecklessPassiveAuthority.clear()
		return current
	}

	private fun beginPassiveManifestAuthorityRecovery(recoveryToken: Long) {
		if (passiveManifestAuthorityRecoveryToken != recoveryToken) {
			cancelPassiveManifestAuthorityRecovery()
			releaseInitialLivePresentationAuthority()
			passiveManifestAuthorityRecoveryToken = recoveryToken
			val timeout = Runnable {
				if (passiveManifestAuthorityRecoveryToken != recoveryToken) {
					return@Runnable
				}
				passiveManifestAuthorityRecoveryToken = null
				passiveManifestAuthorityRecoveryTimeout = null
				releaseInitialLivePresentationAuthority()
				if (!destroyed) {
					onCanonicalLiveCommitRecoveryFailed(recoveryToken)
				}
			}
			passiveManifestAuthorityRecoveryTimeout = timeout
			val scheduled = mainHandler.postDelayed(
				timeout,
				PassiveManifestAuthorityRecoveryTimeoutMillis
			)
			if (!scheduled) {
				if (
					passiveManifestAuthorityRecoveryToken == recoveryToken &&
					passiveManifestAuthorityRecoveryTimeout === timeout
				) {
					passiveManifestAuthorityRecoveryToken = null
					passiveManifestAuthorityRecoveryTimeout = null
					releaseInitialLivePresentationAuthority()
					onCanonicalLiveCommitRecoveryFailed(recoveryToken)
				}
				return
			}
		}
		retryPassiveManifestAuthorityRecovery()
	}

	private fun retryPassiveManifestAuthorityRecovery() {
		if (
			passiveManifestAuthorityRecoveryToken == null ||
			!enabled ||
			destroyed
		) {
			return
		}
		if (activeDeckGenerationId == null) {
			requestInitialLivePresentationAuthorityForPassivePreparation()
		} else {
			requestInitialLivePresentationAuthorityForActiveDeck()
		}
	}

	private fun completePassiveManifestAuthorityRecovery() {
		if (passiveManifestAuthorityRecoveryToken == null) return
		passiveManifestAuthorityRecoveryToken = null
		passiveManifestAuthorityRecoveryTimeout?.let(mainHandler::removeCallbacks)
		passiveManifestAuthorityRecoveryTimeout = null
	}

	private fun cancelPassiveManifestAuthorityRecovery() {
		passiveManifestAuthorityRecoveryToken = null
		passiveManifestAuthorityRecoveryTimeout?.let(mainHandler::removeCallbacks)
		passiveManifestAuthorityRecoveryTimeout = null
	}

	private fun requestInitialLivePresentationAuthorityForPassivePreparation() {
		if (
			activeDeckGenerationId == null &&
			!confirmedDecklessPassiveAuthorityIsCurrent()
		) {
			val rasterGeneration = bundleSource.currentGeneration()
			val lifecycleGeneration = rasterGeneration.coerceAtLeast(1L)
			requestInitialLivePresentationAuthority(
				generationId = lifecycleGeneration,
				requiredDeckGenerationId = null
			)
		}
	}

	private fun requestInitialLivePresentationAuthorityForActiveDeck() {
		val generationId = activeDeckGenerationId ?: return
		if (generationId !in preparedDeckGenerations) return
		requestInitialLivePresentationAuthority(generationId)
	}

	private fun requestInitialLivePresentationAuthority(
		generationId: Long,
		requiredDeckGenerationId: Long? = generationId
	) {
		val pages = requiredDeckGenerationId?.let { requiredGeneration ->
			generationOwners[requiredGeneration] ?: return
		}
		val sessionId = currentFoliateSessionId ?: return
		val profile = pages?.profile
		val rasterGeneration = profile?.rasterGeneration ?: bundleSource.currentGeneration()
		val activeDeckIsCurrent =
			requiredDeckGenerationId == null || generationId == activeDeckGenerationId
		val requiredDeckIsCurrent = activeDeckIsCurrent && (
			requiredDeckGenerationId == null || (
				activePages === pages &&
				requiredDeckGenerationId in preparedDeckGenerations
			)
		)
		if (
			!requiredDeckIsCurrent ||
			destroyed ||
			!enabled ||
			!attached ||
			generationId !in 1L..ReaderPageTurnPresentationMaximumSafeInteger ||
			rasterGeneration !in 0L..ReaderPageTurnPresentationMaximumSafeInteger ||
			rasterGeneration != bundleSource.currentGeneration() ||
			currentOrdinal < 0 ||
			(profile != null && currentOrdinal !in 0 until profile.pageCount) ||
			relocationQueue.occupiedCount() != 0 ||
			relocationQueue.hasInFlightHead()
		) {
			return
		}
		val currentRequest = initialLivePresentationAuthority
		if (
			currentRequest?.generationId == generationId &&
			currentRequest.requiredDeckGenerationId == requiredDeckGenerationId &&
			initialLivePresentationAuthorityIsCurrent(currentRequest)
		) return
		releaseInitialLivePresentationAuthority()
		val claim = runCatching {
			foregroundWebViewOwnership.acquireExclusiveLive(generationId)
		}.getOrNull() ?: return
		val request = InitialLivePresentationAuthorityRequest(
			generationId = generationId,
			requiredDeckGenerationId = requiredDeckGenerationId,
			pageIndex = currentOrdinal,
			foliateSessionId = sessionId,
			rasterGeneration = rasterGeneration,
			claim = claim
		)
		initialLivePresentationAuthority = request
		try {
			foregroundWebViewOwnership.whenLiveReady(claim) { readiness ->
				if (initialLivePresentationAuthority !== request) return@whenLiveReady
				if (
					readiness != ReaderForegroundWebViewLiveReadiness.Ready ||
					!initialLivePresentationAuthorityIsCurrent(request)
				) {
					releaseInitialLivePresentationAuthority(request)
					return@whenLiveReady
				}
				val mutationGeneration =
					foregroundWebViewOwnership.beginLiveMutation(claim)
				if (
					mutationGeneration == null ||
					!foregroundWebViewOwnership.isCurrent(claim, mutationGeneration) ||
					!initialLivePresentationAuthorityIsCurrent(request)
				) {
					releaseInitialLivePresentationAuthority(request)
					return@whenLiveReady
				}
				val webView = webViewProvider()?.takeIf { it.isAttachedToWindow }
				if (webView == null) {
					releaseInitialLivePresentationAuthority(request)
					return@whenLiveReady
				}
				val target = ReaderPageTurnPresentationTarget.Live(
					token = "initial-live-$generationId-${mutationGeneration.value}",
					pageIndex = request.pageIndex.toLong(),
					foliateSessionId = request.foliateSessionId,
					rasterGeneration = request.rasterGeneration,
					textureGeneration = generationId,
					foregroundMutationGeneration = mutationGeneration.value
				)
				request.target = target
				val command = JSONObject().apply {
					put("type", "goToVisualPage")
					put("pageIndex", request.pageIndex)
					put("settleToken", target.token)
					put("settleGestureId", generationId)
					put("settleSessionId", request.foliateSessionId)
					put("settleRasterGeneration", request.rasterGeneration)
					put("settleTextureGeneration", generationId)
					put(
						"settleForegroundMutationGeneration",
						mutationGeneration.value
					)
				}
				Logger.i(
					ReaderPlayLikeCurlFoliateControllerTag,
					"PlayLikeCurl initial live page dispatched pageIndex=${request.pageIndex} " +
						"currentOrdinal=$currentOrdinal webViewOrdinal=$currentWebViewOrdinal"
				)
				try {
					webView.evaluateJavascript(
						"window.NavicReaderBridge?.dispatch?.($command)"
					) { }
				} catch (_: Throwable) {
					releaseInitialLivePresentationAuthority(request)
				}
			}
		} catch (_: Throwable) {
			releaseInitialLivePresentationAuthority(request)
		}
	}

	private fun initialLivePresentationAuthorityIsCurrent(
		request: InitialLivePresentationAuthorityRequest
	): Boolean {
		val pages = request.requiredDeckGenerationId?.let { requiredGeneration ->
			generationOwners[requiredGeneration] ?: return false
		}
		val requiredDeckIsCurrent = request.requiredDeckGenerationId == null || (
			activeDeckGenerationId == request.requiredDeckGenerationId &&
			activePages === pages &&
			request.requiredDeckGenerationId in preparedDeckGenerations
		)
		return !destroyed &&
			enabled &&
			attached &&
			requiredDeckIsCurrent &&
			currentFoliateSessionId == request.foliateSessionId &&
			currentOrdinal == request.pageIndex &&
			(pages == null || pages.profile.rasterGeneration == request.rasterGeneration) &&
			request.rasterGeneration == bundleSource.currentGeneration() &&
			relocationQueue.occupiedCount() == 0 &&
			!relocationQueue.hasInFlightHead()
	}

	private fun confirmInitialLivePresentationAuthority(
		pageIndex: Int,
		acknowledgement: ReaderPageTurnSettlementAck?
	) {
		val request = initialLivePresentationAuthority ?: return
		val target = request.target ?: return
		val settled = acknowledgement ?: return
		if (
			request.confirmationPending ||
			pageIndex != request.pageIndex ||
			settled.token != target.token ||
			settled.foliateSessionId != target.foliateSessionId ||
			settled.rasterGeneration != target.rasterGeneration ||
			settled.textureGeneration != target.textureGeneration ||
			!initialLivePresentationAuthorityIsCurrent(request) ||
			!foregroundWebViewOwnership.isCurrent(
				request.claim,
				ReaderForegroundWebViewMutationGeneration(
					target.foregroundMutationGeneration
				)
			)
		) {
			return
		}
		val webView = webViewProvider()?.takeIf { it.isAttachedToWindow }
		if (webView == null) {
			releaseInitialLivePresentationAuthority(request)
			return
		}
		request.confirmationPending = true
		val getter =
			"pageTurnLivePresentationReceiptAndRepublishActiveMediaOverlayAnchor"
		try {
			webView.evaluateJavascript(
				"JSON.stringify(window.NavicReaderBridge?.$getter?.() ?? null)"
			) { encodedReceipt ->
				if (initialLivePresentationAuthority !== request) {
					return@evaluateJavascript
				}
				request.confirmationPending = false
				val receipt = readerPageTurnPresentationReceipt(encodedReceipt)
				val confirmed = receipt?.matches(target) == true &&
					initialLivePresentationAuthorityIsCurrent(request) &&
					webView.isAttachedToWindow
				if (confirmed && request.requiredDeckGenerationId == null) {
					confirmedDecklessPassiveAuthority.confirm(
						foliateSessionId = target.foliateSessionId,
						visualPageOrdinal = request.pageIndex,
						rasterGeneration = target.rasterGeneration,
						liveTargetToken = target.token,
						foregroundMutationGeneration =
							target.foregroundMutationGeneration
					)
				}
				releaseInitialLivePresentationAuthority(request)
				if (confirmed) {
					completePassiveManifestAuthorityRecovery()
					val resumedDeferredPreparation = onCanonicalLiveCommitIssued()
					publishLatestWhispersyncOverlayIfIdle()
					if (
						request.requiredDeckGenerationId == null &&
						!resumedDeferredPreparation
					) {
						onRequestPrewarm()
					}
				}
			}
		} catch (_: Throwable) {
			releaseInitialLivePresentationAuthority(request)
		}
	}

	private fun releaseInitialLivePresentationAuthority(
		expected: InitialLivePresentationAuthorityRequest? = null
	): Boolean {
		val request = initialLivePresentationAuthority ?: return false
		if (expected != null && request !== expected) return false
		initialLivePresentationAuthority = null
		request.confirmationPending = false
		return foregroundWebViewOwnership.releaseLive(request.claim)
	}

	private fun releaseRendererOwnedGeneration(generationId: Long) {
		if (generationId !in generationOwners) return
		releaseGeneration(generationId)
		surfaceView.releaseDeck(generationId)
	}

	private fun releaseGeneration(generationId: Long) {
		deckDiagnosticTracker?.cancel(generationId)
		generationPreparationGenerations.remove(generationId)
		val pages = generationOwners.remove(generationId) ?: return
		val releasedCurrentActive = activeDeckGenerationId == generationId
		generationRoles.remove(generationId)
		preparedDeckGenerations -= generationId
		recoveredDeckGenerations -= generationId
		if (releasedCurrentActive) {
			releaseInitialLivePresentationAuthority()
				activeDeckGenerationId = null
			activeDeckPreparationGeneration = null
			if (activePages === pages) activePages = null
			notifyPreparedActiveDeckChanged(null)
		}
		if (pendingDeckGenerationId == generationId) {
			pendingDeckGenerationId = null
			pendingDeckOrdinal = null
		}
		pages.generations -= generationId
		if (pages.generations.isEmpty() && pages !== activePages) {
			pages.obsolete = true
		}
		closeIfUnused(pages)
	}

	private fun recoverRejectedSettlement(
		sourceOrdinal: Int,
		promotedGeneration: Long
	) {
		recoverRejectedReaderSettlement(
			sourceOrdinal = sourceOrdinal,
			promotedGeneration = promotedGeneration,
			rendererEnabled = enabled,
			restoreSourceOrdinal = { ordinal -> currentOrdinal = ordinal },
			invalidateRenderer = { reason -> invalidate(reason) },
			requestPrewarm = onRequestPrewarm
		)
	}

	private fun promotePendingDeck(currentPageOrdinal: Int): Long? {
		val promotedGeneration = pendingDeckGenerationId
			?.takeIf { pendingDeckOrdinal == currentPageOrdinal }
		if (promotedGeneration == null) {
			updateReadiness(
				textureDeck = ReaderTextureDeckState.Failed,
				interaction = ReaderPageInteractionState.Failed,
				reason = "settlement-missing-pending:$currentPageOrdinal"
			)
			requestPrewarmIfIdle("settlement-missing-pending")
			return null
		}
		val promotedPages = generationOwners[promotedGeneration]
		if (promotedPages != null && promotedPages !== activePages) {
			activePages?.let { previous ->
				previous.obsolete = true
				closeIfUnused(previous)
			}
			activePages = promotedPages
		}
		activeDeckGenerationId = promotedGeneration
		activeDeckPreparationGeneration = generationPreparationGenerations[promotedGeneration]
		pendingDeckGenerationId = null
		pendingDeckOrdinal = null
		generationRoles[promotedGeneration] = ReaderDeckSubmissionRole.Active
		val prepared = promotedGeneration in preparedDeckGenerations
		updateReadiness(
			textureDeck = if (prepared) ReaderTextureDeckState.Ready else ReaderTextureDeckState.Preparing,
			pendingTextureDeck = ReaderTextureDeckState.Empty,
			interaction = if (prepared) preparedInteractionState() else ReaderPageInteractionState.BackgroundPrefetch,
			reason = "settlement-promoted:$promotedGeneration:$currentPageOrdinal"
		)
		if (prepared) publishPreparedActiveDeck(currentPageOrdinal)
		else notifyPreparedActiveDeckChanged(null)
		return promotedGeneration
	}

	private fun discardPendingDeck(reason: String) {
		val generationId = pendingDeckGenerationId ?: return
		pendingDeckGenerationId = null
		pendingDeckOrdinal = null
		updateReadiness(
			pendingTextureDeck = ReaderTextureDeckState.Empty,
			reason = "pending-deck-discarded:$generationId:$reason"
		)
		Logger.i(
			ReaderPlayLikeCurlFoliateControllerTag,
			"PlayLikeCurl pending deck discarded generation=$generationId reason=$reason"
		)
		surfaceView.releaseDeck(generationId)
	}

	private fun closeIfUnused(pages: PreparedPages) {
		if (!pages.obsolete || pages.generations.isNotEmpty()) return
		preparedPageSets -= pages
		pages.deck.close()
	}

	private fun hideSurfaceAfterGesture(gestureId: Long) {
		if (relocationQueue.ownershipSnapshot().queued > 0) {
			returnSurfaceClaimToQueuedCatchUp(gestureId)
			return
		}
		if (webViewPositionUnknownAfterYield) return
		if (
			presentedFrameGestureId != gestureId &&
			presentedSurfaceGestureId != gestureId
		) {
			return
		}
		hideSurface()
	}

	/**
	 * A gesture that ended without turning (a drag that settled back, a cancel or a rejection)
	 * still showing the page the queued catch-up is heading to is not a newer owner: the surface
	 * claim goes back to that catch-up, otherwise its presentation fails and latches the reader.
	 */
	private fun returnSurfaceClaimToQueuedCatchUp(gestureId: Long) {
		val head = relocationQueue.head() ?: return
		if (
			activeGestureId == gestureId ||
			presentedSurfaceGestureId != gestureId ||
			head.gestureId >= gestureId ||
			head.destinationOrdinal != currentOrdinal
		) {
			return
		}
		presentedSurfaceGestureId = head.gestureId
	}

	private fun hasNewerSurfacePresentationOwner(gestureId: Long): Boolean =
		presentedFrameGestureId?.let { owner -> owner > gestureId } == true ||
			presentedSurfaceGestureId?.let { owner -> owner > gestureId } == true

	private fun finalizeHandoffPresentation(
		request: ReaderPageRelocationRequest,
		onFinalized: (Boolean) -> Unit
	) {
		val foregroundMutationGeneration =
			relocationLiveDispatchCoordinator.mutationGeneration(request)
		if (foregroundMutationGeneration == null) {
			onFinalized(false)
			return
		}
		val generationOwner = generationOwners[request.textureGeneration]
		if (
			generationOwner == null ||
			!handoffPresentationIsCurrent(
				request,
				generationOwner,
				foregroundMutationGeneration
			)
		) {
			onFinalized(false)
			return
		}
		if (inlineRasterShield.ownsPresentation()) {
			fadeInlineHandoffShield(
				request,
				generationOwner,
				foregroundMutationGeneration,
				onFinalized
			)
			return
		}
		val snapshot = takeInlineHandoffSnapshot(request)
		if (snapshot == null) {
			onFinalized(false)
			return
		}
		if (
			!handoffPresentationIsCurrent(
				request,
				generationOwner,
				foregroundMutationGeneration
			)
		) {
			snapshot.release()
			onFinalized(false)
			return
		}
		snapshot.retain()
		check(retainedInlineHandoffSnapshot == null)
		retainedInlineHandoffSnapshot = RetainedInlineHandoffSnapshot(request, snapshot)
		inlineRasterShield.present(snapshot) { presented ->
			val handoffStillCurrent = handoffPresentationIsCurrent(
				request,
				generationOwner,
				foregroundMutationGeneration
			)
			if (!handoffStillCurrent) {
				if (presented) inlineRasterShield.dismiss()
				clearRetainedInlineHandoffSnapshot(request)
				onFinalized(false)
				return@present
			}
			if (!presented) {
				Logger.w(
					ReaderPlayLikeCurlFoliateControllerTag,
					"PlayLikeCurl inline raster crossfade presentation failed"
				)
				onFinalized(false)
				return@present
			}
			clearRetainedInlineHandoffSnapshot(request)
			fadeInlineHandoffShield(
				request,
				generationOwner,
				foregroundMutationGeneration,
				onFinalized
			)
		}
	}

	private fun fadeInlineHandoffShield(
		request: ReaderPageRelocationRequest,
		generationOwner: PreparedPages,
		foregroundMutationGeneration: ReaderForegroundWebViewMutationGeneration,
		onFinalized: (Boolean) -> Unit
	) {
		if (
			!inlineRasterShield.ownsPresentation() ||
			!handoffPresentationIsCurrent(
				request,
				generationOwner,
				foregroundMutationGeneration
			)
		) {
			onFinalized(false)
			return
		}
		hideSurfaceBehindInlineRasterShield()
		inlineRasterShield.fadeOut(
			ReaderPageLiveHandoffCrossfadeMillis
		) { exposedFrameCommitted ->
			val finalized =
				exposedFrameCommitted &&
					handoffPresentationIsCurrent(
						request,
						generationOwner,
						foregroundMutationGeneration
					)
			if (finalized) inlineRasterShield.dismiss()
			onFinalized(finalized)
		}
	}

	private fun handoffPresentationIsCurrent(
		request: ReaderPageRelocationRequest,
		generationOwner: PreparedPages,
		foregroundMutationGeneration: ReaderForegroundWebViewMutationGeneration
	): Boolean =
		!destroyed &&
			enabled &&
			relocationLiveDispatchCoordinator.isCurrent(
				request,
				foregroundMutationGeneration
			) &&
			activeDeckGenerationId == request.textureGeneration &&
			generationOwners[request.textureGeneration] === generationOwner &&
			generationOwner.profile.rasterGeneration == request.rasterGeneration &&
			currentOrdinal == request.destinationOrdinal &&
			currentWebViewOrdinal == request.destinationOrdinal &&
			currentFoliateSessionId == request.foliateSessionId &&
			relocationQueue.matchesAcknowledgedHead(
				token = request.token.value,
				rasterGeneration = request.rasterGeneration,
				textureGeneration = request.textureGeneration,
				foliateSessionId = request.foliateSessionId,
				destinationOrdinal = request.destinationOrdinal
			) &&
			!hasNewerSurfacePresentationOwner(request.gestureId)

	private fun hideSurfaceBehindInlineRasterShield() {
		check(inlineRasterShield.ownsPresentation())
		hideCurlSurface()
	}

	private fun hideSurface() {
		if (
			!destroyed &&
			(retainsRejectedSurfaceInputShield || failedLivePresentationGeneration != null)
		) {
			return
		}
		hideCurlSurface()
		inlineRasterShield.dismiss()
		clearRetainedInlineHandoffSnapshot()
	}

	private fun hideCurlSurface() {
		presentedFrameRequestId?.let { requestId ->
			surfaceView.cancelPresentedFrameRequest(requestId)
		}
		presentedFrameRequestId = null
		presentedFrameGestureId = null
		presentedSurfaceGestureId = null
		surfaceView.animate().cancel()
		surfaceView.alpha = 0f
		Logger.i(
			ReaderPlayLikeCurlFoliateControllerTag,
			"PlayLikeCurl surface hidden currentOrdinal=$currentOrdinal " +
				"webViewOrdinal=$currentWebViewOrdinal shield=${inlineRasterShield.ownsPresentation()}"
		)
	}

	private fun preparedInteractionState(): ReaderPageInteractionState =
		if (failedLivePresentationGeneration != null) {
			ReaderPageInteractionState.Failed
		} else if (preparationPhase == ReaderPagePreparationPhase.Preparing) {
			ReaderPageInteractionState.BackgroundPrefetch
		} else {
			ReaderPageInteractionState.Ready
		}

	/**
	 * Replacing the active deck while a usable one of the same profile is on screen (a late page
	 * repair, a refresh after a jump) keeps the page readable. The preparation screen is only for
	 * when no usable deck exists: a few frames of it over a readable page is a glitch (tablet v1.6.77).
	 */
	private fun activeDeckRebuildInteractionState(storedRelocation: Boolean = false): ReaderPageInteractionState =
		if (storedRelocation || hasUsablePreparedActiveDeck()) {
			ReaderPageInteractionState.RefillingWorkingSet
		} else {
			blockingPreparationState()
		}

	private fun blockingPreparationState(): ReaderPageInteractionState =
		if (hasPreparedDeckBefore) {
			ReaderPageInteractionState.BlockingProfileRegeneration
		} else {
			ReaderPageInteractionState.BlockingInitialPreparation
		}

	private fun updateReadiness(
		textureDeck: ReaderTextureDeckState = readinessState.textureDeck,
		pendingTextureDeck: ReaderTextureDeckState = readinessState.pendingTextureDeck,
		interaction: ReaderPageInteractionState = readinessState.interaction,
		reason: String
	) {
		val latchedInteraction = readerPageLivePresentationInteractionState(
			hasFailedLivePresentation = failedLivePresentationGeneration != null,
			proposed = interaction
		)
		val next = ReaderPageRendererReadinessState(
			textureDeck = textureDeck,
			pendingTextureDeck = pendingTextureDeck,
			interaction = latchedInteraction
		)
		if (next == readinessState) return
		val previous = readinessState
		readinessState = next
		Logger.i(
			ReaderPlayLikeCurlFoliateControllerTag,
			"Readiness transition texture=${previous.textureDeck}->${next.textureDeck} " +
				"pending=${previous.pendingTextureDeck}->${next.pendingTextureDeck} " +
				"interaction=${previous.interaction}->${next.interaction} reason=$reason"
		)
		onReadinessStateChange(next)
		if (queuedDeferredSwipes.isNotEmpty()) {
			mainHandler.post { replayDeferredSwipeIfReady() }
		}
	}

	private fun requestLivePresentationRecovery(
		reason: ReaderWebViewVisualHandoffFailure
	) {
		require(
			reason == ReaderWebViewVisualHandoffFailure.ContentRejected ||
				reason == ReaderWebViewVisualHandoffFailure.PresentationFailed
		)
		livePresentationRecoveryRequest.request()
		requestPrewarmIfIdle(
			when (reason) {
				ReaderWebViewVisualHandoffFailure.ContentRejected ->
					"visual-handoff-content-validation-failed"
				ReaderWebViewVisualHandoffFailure.PresentationFailed ->
					"visual-handoff-presentation-failed"
			}
		)
		if (!preparationBlocksDeck()) {
			refreshPreparedDeck()
		}
	}

	/**
	 * Only chapter-entry (cover) preparation holds the deck back. Background sessions over a
	 * prepared chapter and retry sessions build from the pages already stored.
	 */
	private fun preparationBlocksDeck(): Boolean =
		preparationPhase == ReaderPagePreparationPhase.Preparing &&
			!retryPreparationInProgress &&
			!backgroundPreparationInProgress

	private fun requestPrewarmIfIdle(reason: String) {
		if (!preparationBlocksDeck()) {
			logActivationState("prewarm-requested", reason)
			onRequestPrewarm()
		} else {
			logActivationState("refresh-gated", "$reason phase=$preparationPhase")
		}
	}

	private fun logActivationState(event: String, detail: String? = null) {
		val relocation = relocationQueue.ownershipSnapshot()
		val trace = buildString {
			append("activation event=")
			append(event)
			if (!detail.isNullOrBlank()) {
				append(" detail=")
				append(detail)
			}
			append(" enabled=")
			append(enabled)
			append(" attached=")
			append(attached)
			append(" destroyed=")
			append(destroyed)
			append(" capabilities=")
			append(capabilitiesAvailable)
			append(" interaction=")
			append(readinessState.interaction)
			append(" textureDeck=")
			append(readinessState.textureDeck)
			append(" pendingTextureDeck=")
			append(readinessState.pendingTextureDeck)
			append(" relocationReserved=")
			append(relocation.reserved)
			append(" relocationQueued=")
			append(relocation.queued)
			append(" activePages=")
			append(activePages != null)
			append(" requestedProfile=")
			append(requestedProfile != null)
			append(" requestGeneration=")
			append(requestGeneration)
			append(" preparationPhase=")
			append(preparationPhase)
		}
		if (trace == lastActivationTrace) return
		lastActivationTrace = trace
		Logger.i(ReaderPlayLikeCurlFoliateControllerTag, trace)
	}

	private fun isRequestActive(request: Long, webView: WebView): Boolean =
		request == requestGeneration &&
			enabled &&
			attached &&
			!destroyed &&
			webView.isAttachedToWindow

	private fun elapsedMillis(startedAtNanos: Long): Long =
		((System.nanoTime() - startedAtNanos).coerceAtLeast(0L) / 1_000_000L)

	private fun completeSettlementReconciliation(
		gestureId: Long,
		sourceGenerationId: Long,
		retryDeferredRefresh: Boolean
	) {
		val refreshDeferred = settlementMutationFence.onSettlementReconciled(
			gestureId = gestureId,
			sourceGenerationId = sourceGenerationId,
			activeGestureId = activeGestureId
		)
		scheduleRecoveredDeckSubmissionRetry()
		publishLatestWhispersyncOverlayIfIdle()
		if (!refreshDeferred) return
		if (!retryDeferredRefresh) {
			logActivationState(
				"refresh-gated",
				"stale-refresh-awaiting-authoritative-relocation:$gestureId"
			)
			return
		}
		schedulePreparedDeckRefresh("settlement-reconciled:$gestureId")
	}

	private fun schedulePreparedDeckRefresh(reason: String) {
		val posted = mainHandler.post {
			if (!destroyed && enabled) refreshPreparedDeck()
		}
		if (!posted) {
			updateReadiness(
				interaction = ReaderPageInteractionState.Failed,
				reason = "refresh-dispatch-rejected:$reason"
			)
		}
	}

	private fun finishGesture(
		gestureId: Long,
		outcome: ReaderPageGestureTerminalOutcome,
		detail: ReaderPageGestureTerminalDetail
	): Boolean {
		discardDecodedWorkingSetPrefetch("gesture-finished", gestureId)
		if (!relocationGestureCoordinator.finish(gestureId, outcome, detail)) return false
		return publishGestureTerminal(gestureId, outcome, detail)
	}

	private fun publishGestureTerminal(
		gestureId: Long,
		outcome: ReaderPageGestureTerminalOutcome,
		detail: ReaderPageGestureTerminalDetail
	): Boolean {
		val activeGestureEnded = activeGestureId == gestureId
		if (activeGestureEnded) activeGestureId = null
		val tapSink = if (tapTurnGestureId == gestureId) {
			tapTurnGestureId = null
			tapTurnTerminalSink.also { tapTurnTerminalSink = null }
		} else {
			null
		}
		onTurnPhase(
			when (outcome) {
				ReaderPageGestureTerminalOutcome.CommittedForward,
				ReaderPageGestureTerminalOutcome.CommittedBackward -> ReaderPageCurlTurnPhase.Committed
				else -> ReaderPageCurlTurnPhase.Abandoned
			}
		)
		val published = when {
			gestureId in hostOwnedTerminalGestureIds -> true
			tapSink == null -> onGestureTerminal(gestureId, outcome, detail)
			else -> tapSink(outcome, detail)
		}
		if (activeGestureEnded && activeGestureId == null) {
			if (queuedDeferredSwipes.isNotEmpty()) {
				mainHandler.post { replayDeferredSwipeIfReady() }
			}
			scheduleRecoveredDeckSubmissionRetry()
			if (settlementMutationFence.takeDeferredRefreshIfUnblocked(activeGestureId)) {
				schedulePreparedDeckRefresh("gesture-terminal:$gestureId")
			}
			publishLatestWhispersyncOverlayIfIdle()
		}
		return published
	}

	private fun scheduleRecoveredDeckSubmissionRetry() {
		if (
			destroyed ||
			deckRecoveryCoordinator.state !is
				ReaderPageDeckRecoveryState.WaitingForSubmissionCapacity ||
			!recoveredDeckSubmissionRetryPosted.compareAndSet(false, true)
		) {
			return
		}
		val posted = mainHandler.post {
			recoveredDeckSubmissionRetryPosted.set(false)
			if (
				!destroyed &&
				enabled &&
				!settlementMutationFence.blocksExternalDeckMutation(activeGestureId) &&
				!recoveredDeckWouldSupersedeInFlightRelocation() &&
				!surfaceView.isSettlementRunning
			) {
				deckRecoveryCoordinator.onDeckSubmissionCapacityAvailable()
			}
		}
		if (!posted) {
			recoveredDeckSubmissionRetryPosted.set(false)
			deckRecoveryCoordinator.cancelAll()
		}
	}

	private fun finishActiveGesture(
		outcome: ReaderPageGestureTerminalOutcome,
		detail: ReaderPageGestureTerminalDetail
	) {
		activeGestureId?.let { gestureId -> finishGesture(gestureId, outcome, detail) }
	}
}
