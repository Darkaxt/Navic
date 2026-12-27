package paige.navic.domain.manager

import paige.navic.reader.ReadaloudPlaybackPlan
import paige.navic.reader.ReadaloudPlaybackPosition
import paige.navic.ui.screens.bindery.BinderyAudiobookPlaybackProgress
import paige.navic.ui.screens.bindery.binderyAudiobookProgressForPosition
import paige.navic.ui.screens.bindery.binderyAudiobookProgressJsonWithUpdate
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
		if (position.isAdvancing) listened = true
		if (!listened || bookId == null || versionRowId == null) return
		// The player is shared: another book's audio must not be saved as this one's position.
		if (plan == null || plan.mediaItems.none { it.mediaId == position.mediaId }) return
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
		preferenceManager.binderyAudiobookProgressJson = binderyAudiobookProgressJsonWithUpdate(
			json = preferenceManager.binderyAudiobookProgressJson,
			progress = next
		)
		lastSaved = next
	}
}
