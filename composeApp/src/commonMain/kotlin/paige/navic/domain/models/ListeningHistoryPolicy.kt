package paige.navic.domain.models

fun shouldSubmitListeningHistory(
	enableScrobbling: Boolean,
	pauseListeningHistory: Boolean,
	songId: String?
): Boolean =
	enableScrobbling &&
		!pauseListeningHistory &&
		hasStableNavidromeSongId(songId)

internal fun meetsScrobbleMinimumLength(durationMs: Long, minimumSeconds: Float): Boolean =
	durationMs > 0 && durationMs >= minimumSeconds.toDouble() * 1_000.0
