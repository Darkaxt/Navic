package paige.navic.ui.screens.reader

import paige.navic.reader.ReadaloudPlaybackPlan
import paige.navic.reader.ReaderCoordinator
import paige.navic.reader.ReaderReadaloudPlaybackCommand
import paige.navic.reader.WhispersyncSyncLogTag
import paige.navic.reader.whispersyncPlayBlocker
import paige.navic.reader.whispersyncPlaybackCommandLogValue
import paige.navic.shared.AudiobookPlaybackTimelineSnapshot
import paige.navic.util.core.Logger

internal fun logWhispersyncPlaybackCommand(
	coordinator: ReaderCoordinator,
	command: ReaderReadaloudPlaybackCommand
) {
	Logger.i(
		WhispersyncSyncLogTag,
		"Whispersync playback command state=controller-owned active=true " +
			"command=${command.whispersyncPlaybackCommandLogValue()}" +
			if (command == ReaderReadaloudPlaybackCommand.Play) {
				" blocker=${coordinator.controller.whispersyncPlayBlocker() ?: "none"}"
			} else {
				""
			}
	)
}

internal fun AudiobookPlaybackTimelineSnapshot?.wordSyncTimelineLogReason(
	playbackPlan: ReadaloudPlaybackPlan?
): String {
	val snapshot = this ?: return "no-snapshot"
	val plan = playbackPlan ?: return "no-plan"
	if (snapshot.position.sessionId != plan.sessionId) return "session-mismatch"
	if (snapshot.position.trackIndex !in plan.mediaItems.indices) return "track-mismatch"
	val item = plan.mediaItems[snapshot.position.trackIndex]
	if (snapshot.position.mediaId != null && snapshot.position.mediaId != item.mediaId) {
		return "media-mismatch"
	}
	if (item.resourceKey?.trim().isNullOrEmpty()) return "resource-missing"
	return "ready"
}
