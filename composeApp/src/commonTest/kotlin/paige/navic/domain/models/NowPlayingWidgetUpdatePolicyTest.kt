package paige.navic.domain.models

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NowPlayingWidgetUpdatePolicyTest {
	@Test
	fun androidScheduledRefreshCannotOverwritePlaybackMetadata() {
		assertFalse(isNowPlayingWidgetUpdate("android.appwidget.action.APPWIDGET_UPDATE", "example.navic"))
		assertTrue(isNowPlayingWidgetUpdate("example.navic.NOW_PLAYING_UPDATED", "example.navic"))
	}
	@Test
	fun widgetRefreshesWhenPlaybackItemChangesEvenIfPlayingStateDoesNot() {
		assertTrue(
			shouldSendNowPlayingWidgetUpdate(
				previousSongId = "one",
				currentSongId = "two",
				previousIsPlaying = true,
				currentIsPlaying = true
			)
		)
	}

	@Test
	fun widgetRefreshesWhenPlayingStateChangesForSameTrack() {
		assertTrue(
			shouldSendNowPlayingWidgetUpdate(
				previousSongId = "one",
				currentSongId = "one",
				previousIsPlaying = false,
				currentIsPlaying = true
			)
		)
	}

	@Test
	fun widgetDoesNotRefreshForUnchangedTrackAndPlayingState() {
		assertFalse(
			shouldSendNowPlayingWidgetUpdate(
				previousSongId = "one",
				currentSongId = "one",
				previousIsPlaying = true,
				currentIsPlaying = true
			)
		)
	}
}
