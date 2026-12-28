package paige.navic.reader

import paige.navic.shared.AudiobookPlaybackManager
import paige.navic.ui.core.AudiobookMiniPlayerUiState

/** True when [loadedMediaId] belongs to [plan]; guards against cross-book position leakage. */
fun readaloudPlanMatchesLoadedMedia(
	plan: ReadaloudPlaybackPlan?,
	loadedMediaId: String?
): Boolean {
	if (plan == null || plan.mediaItems.isEmpty()) return false
	val mediaId = loadedMediaId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
	return plan.mediaItems.any { item -> item.mediaId == mediaId }
}

fun isEmbeddedReadaloudRouteActive(
	kind: ReaderPublicationKind,
	mediaOverlayEnabled: Boolean
): Boolean = kind == ReaderPublicationKind.Readaloud && mediaOverlayEnabled

private const val EmbeddedReadaloudVersionRowIdPrefix = "embedded-readaloud:"

fun embeddedReadaloudVersionRowId(resourceHref: String): String =
	EmbeddedReadaloudVersionRowIdPrefix + resourceHref

/** Embedded narration follows the reading position; it has no audiobook to continue listening to. */
fun isEmbeddedReadaloudVersionRowId(versionRowId: String): Boolean =
	versionRowId.startsWith(EmbeddedReadaloudVersionRowIdPrefix)

fun audiobookUiStateMatchesEmbeddedPlan(
	uiState: AudiobookMiniPlayerUiState,
	bookId: String,
	versionRowId: String,
	plan: ReadaloudPlaybackPlan?
): Boolean =
	uiState.isAvailable &&
		uiState.bookId == bookId &&
		uiState.versionRowId == versionRowId &&
		readaloudPlanMatchesLoadedMedia(plan, uiState.mediaId)

/**
 * Drives embedded EPUB narration through the single [AudiobookPlaybackManager] owner.
 * Opening only prepares the plan; Play is what loads it into the shared player.
 */
class EmbeddedReadaloudPlaybackBridge(
	private val audiobookPlaybackManager: AudiobookPlaybackManager,
	private val bookId: String,
	private val bookTitle: String,
	private val versionRowId: String,
	private val currentPlan: () -> ReadaloudPlaybackPlan?
) {
	private var pendingTrackIndex: Int? = null
	private var pendingPositionMs: Long? = null
	private var pendingSpeed: Float? = null

	fun isLoaded(): Boolean =
		audiobookUiStateMatchesEmbeddedPlan(
			uiState = audiobookPlaybackManager.uiState.value,
			bookId = bookId,
			versionRowId = versionRowId,
			plan = currentPlan()
		)

	fun play() {
		val plan = currentPlan() ?: return
		if (isLoaded()) {
			audiobookPlaybackManager.dispatch(ReaderReadaloudPlaybackCommand.Play)
			return
		}
		val effectivePlan = plan.copy(
			startTrackIndex = (pendingTrackIndex ?: plan.startTrackIndex)
				.coerceIn(0, (plan.mediaItems.size - 1).coerceAtLeast(0)),
			startPositionMs = (pendingPositionMs ?: plan.startPositionMs).coerceAtLeast(0L),
			playbackSpeed = pendingSpeed ?: plan.playbackSpeed
		)
		audiobookPlaybackManager.load(
			playbackPlan = effectivePlan,
			bookId = bookId,
			bookTitle = bookTitle,
			versionRowId = versionRowId,
			coverUrl = null,
			coverCacheKey = null,
			imageRequestHeaders = emptyMap(),
			playWhenReady = true
		)
	}

	fun pause() {
		if (!isLoaded()) return
		audiobookPlaybackManager.dispatch(ReaderReadaloudPlaybackCommand.Pause)
	}

	fun stopAndReset() {
		pendingTrackIndex = null
		pendingPositionMs = null
		if (!isLoaded()) return
		audiobookPlaybackManager.dispatch(ReaderReadaloudPlaybackCommand.StopAndReset)
	}

	fun seekTo(positionMs: Long) {
		val clamped = positionMs.coerceAtLeast(0L)
		if (isLoaded()) {
			audiobookPlaybackManager.dispatch(ReaderReadaloudPlaybackCommand.SeekTo(clamped))
		} else {
			pendingPositionMs = clamped
		}
	}

	fun seekTo(trackIndex: Int, positionMs: Long) {
		val clampedTrack = trackIndex.coerceAtLeast(0)
		val clampedPosition = positionMs.coerceAtLeast(0L)
		if (isLoaded()) {
			audiobookPlaybackManager.dispatch(
				ReaderReadaloudPlaybackCommand.SeekToTrack(clampedTrack, clampedPosition)
			)
		} else {
			pendingTrackIndex = clampedTrack
			pendingPositionMs = clampedPosition
		}
	}

	fun setPlaybackSpeed(speed: Float) {
		val normalized = normalizedReadaloudPlaybackSpeed(speed)
		pendingSpeed = normalized
		if (isLoaded()) {
			audiobookPlaybackManager.dispatch(ReaderReadaloudPlaybackCommand.SetSpeed(normalized))
		}
	}

	/**
	 * Releases the shared player's handles on this embedded session's files before the session lease
	 * deletes them, without touching any other book that may be loaded instead.
	 */
	fun release() {
		if (!isLoaded()) return
		audiobookPlaybackManager.load(
			playbackPlan = null,
			bookId = "",
			bookTitle = "",
			versionRowId = "",
			coverUrl = null,
			coverCacheKey = null,
			imageRequestHeaders = emptyMap(),
			playWhenReady = false
		)
	}

	/** Returns the player's position only when this embedded narration is really loaded. */
	fun currentLoadedPosition(): ReadaloudPlaybackPosition? {
		val plan = currentPlan() ?: return null
		if (!isLoaded()) return null
		val position = audiobookPlaybackManager.currentPlaybackTimelineSnapshot()?.position
			?: return null
		return position.takeIf { readaloudPlanMatchesLoadedMedia(plan, it.mediaId) }
	}
}
