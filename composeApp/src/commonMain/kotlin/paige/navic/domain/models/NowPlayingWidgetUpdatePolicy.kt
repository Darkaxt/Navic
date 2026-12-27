package paige.navic.domain.models

fun nowPlayingWidgetUpdateAction(packageName: String): String = "$packageName.NOW_PLAYING_UPDATED"

fun isNowPlayingWidgetUpdate(action: String?, packageName: String): Boolean =
	action == nowPlayingWidgetUpdateAction(packageName)

fun shouldSendNowPlayingWidgetUpdate(
	previousSongId: String?,
	currentSongId: String?,
	previousIsPlaying: Boolean,
	currentIsPlaying: Boolean
): Boolean =
	previousSongId != currentSongId || previousIsPlaying != currentIsPlaying
