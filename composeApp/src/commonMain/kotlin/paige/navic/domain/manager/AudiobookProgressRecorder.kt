package paige.navic.domain.manager

import paige.navic.reader.ReadaloudPlaybackPlan
import paige.navic.reader.ReadaloudPlaybackPosition
import paige.navic.ui.screens.bindery.BinderyAudiobookPlaybackProgress
import paige.navic.ui.screens.bindery.binderyAudiobookProgressForPosition
import paige.navic.ui.screens.bindery.binderyAudiobookProgressJsonWithUpdate
import paige.navic.ui.screens.bindery.binderyAudiobookProgressJsonWithoutBook
import paige.navic.ui.screens.bindery.shouldAutosaveBinderyAudiobookProgress
import kotlin.time.Clock

/**
 * The only writer of the listening position. It belongs to the playback owner, so narration started
 * in the reader resumes where it stopped even when no audiobook screen was open.
 */
class AudiobookProgressRecorder(
	private val preferenceManager: PreferenceManager,
	private val nowEpochMs: () -> Long = { Clock.System.now().toEpochMilliseconds() }
) {
	private var lastSaved: BinderyAudiobookPlaybackProgress? = null
	private var listened = false
	private var activeBookId: String? = null
	private var activeLibraryId: String? = null
	private var historyRemoved = false

	fun belongsToConfiguredLibrary(): Boolean = activeLibraryId == preferenceManager.binderyPlaybackLibraryId

	fun beginSession(bookId: String) {
		reset()
		activeBookId = bookId.trim()
		activeLibraryId = preferenceManager.binderyPlaybackLibraryId
		historyRemoved = false
	}

	/** Forget this book and ignore any later checkpoint from the same listening session. */
	fun removeFromHistory(bookId: String) {
		val libraryId = preferenceManager.binderyPlaybackLibraryId ?: return
		if (activeLibraryId == libraryId && activeBookId == bookId.trim()) historyRemoved = true
		preferenceManager.writeBinderyAudiobookProgress(libraryId, binderyAudiobookProgressJsonWithoutBook(
			preferenceManager.readBinderyAudiobookProgress(libraryId), bookId
		))
	}

	/** Loading, stopping or resetting moves the player without the user having listened. */
	fun reset() {
		lastSaved = null
		listened = false
	}

	fun onPosition(
		bookId: String?,
		versionRowId: String?,
		plan: ReadaloudPlaybackPlan?,
		position: ReadaloudPlaybackPosition
	) {
		val libraryId = activeLibraryId ?: return
		if (historyRemoved || bookId == null || bookId.trim() != activeBookId || versionRowId == null) return
		// Validate the installed media before accepting an advancement as listening.
		if (plan == null || plan.mediaItems.none { it.mediaId == position.mediaId }) return
		if (position.isAdvancing && (position.positionMs > 0L || position.trackIndex > 0)) listened = true
		if (!listened) return
		val next = binderyAudiobookProgressForPosition(
			bookId = bookId,
			versionRowId = versionRowId,
			position = position.copy(sessionId = null),
			updatedAtMs = nowEpochMs()
		) ?: return
		val previous = lastSaved
		val moved = previous?.positionMs != next.positionMs || previous.mediaId != next.mediaId
		val due = if (position.isPlaying) shouldAutosaveBinderyAudiobookProgress(previous, next) else moved
		if (!due) return
		preferenceManager.writeBinderyAudiobookProgress(libraryId, binderyAudiobookProgressJsonWithUpdate(
			json = preferenceManager.readBinderyAudiobookProgress(libraryId),
			progress = next
		))
		lastSaved = next
	}
}
