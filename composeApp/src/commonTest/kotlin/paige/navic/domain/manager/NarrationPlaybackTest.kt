package paige.navic.domain.manager

import com.russhwolf.settings.MapSettings
import paige.navic.reader.ReadaloudMediaItemDescriptor
import paige.navic.reader.ReadaloudPlaybackPlan
import paige.navic.reader.ReadaloudPlaybackPosition
import paige.navic.reader.ReaderPublicationKind
import paige.navic.ui.screens.bindery.binderyAudiobookSavedProgress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NarrationPlaybackTest {
	@Test
	fun backgroundCheckpointsSurviveReopenButCannotRestoreRemovedHistory() {
		val settings = MapSettings()
		val preferences = PreferenceManager(settings).apply { binderyOpdsBaseUrl = firstLibrary }
		val recorder = AudiobookProgressRecorder(preferences) { 1_000L }
		val plan = ReadaloudPlaybackPlan(
			sessionId = "plan", title = "Book", kind = ReaderPublicationKind.Ebook,
			mediaItems = listOf(ReadaloudMediaItemDescriptor(
				mediaId = "readaloud:one", uri = "https://example.test/one.mp3", title = "One", subtitle = null,
				artist = null, albumTitle = "Book", albumArtist = null, trackNumber = 1, discNumber = null,
				requestHeaders = emptyMap()
			)),
			startTrackIndex = 0, startPositionMs = 0, playbackSpeed = 1f
		)
		fun report(positionMs: Long, playing: Boolean, advancing: Boolean) {
			recorder.onPosition("book", "version", plan, ReadaloudPlaybackPosition(
				sessionId = "plan", trackIndex = 0, mediaId = "readaloud:one", positionMs = positionMs,
				durationMs = 600_000, isPlaying = playing, playbackSpeed = 1f, isAdvancing = advancing
			))
		}
		fun reopenedPosition() = binderyAudiobookSavedProgress(
			PreferenceManager(settings).binderyAudiobookProgressJson, "book", "version"
		)?.positionMs

		recorder.beginSession("book")
		report(10_000, playing = true, advancing = true)
		// These are session callbacks; no audiobook sheet is attached.
		report(35_000, playing = true, advancing = true)
		report(35_700, playing = false, advancing = false)
		assertEquals(35_700L, reopenedPosition())

		recorder.removeFromHistory("book")
		report(55_000, playing = true, advancing = true)
		report(56_000, playing = false, advancing = false)
		assertNull(reopenedPosition())

		recorder.beginSession("book")
		report(0, playing = true, advancing = false)
		assertNull(reopenedPosition())
		report(1_200, playing = true, advancing = true)
		assertEquals(1_200L, reopenedPosition())
	}

	@Test
	fun switchingLibrariesDoesNotMixPositionsForTheSameBookAndVersionIds() {
		val preferences = PreferenceManager(MapSettings()).apply { binderyOpdsBaseUrl = firstLibrary }
		val recorder = AudiobookProgressRecorder(preferences) { 1_000L }
		val plan = ReadaloudPlaybackPlan(
			sessionId = "plan", title = "Book", kind = ReaderPublicationKind.Ebook,
			mediaItems = listOf(ReadaloudMediaItemDescriptor(
				mediaId = "readaloud:one", uri = "https://example.test/one.mp3", title = "One", subtitle = null,
				artist = null, albumTitle = "Book", albumArtist = null, trackNumber = 1, discNumber = null,
				requestHeaders = emptyMap()
			)),
			startTrackIndex = 0, startPositionMs = 0, playbackSpeed = 1f
		)
		fun report(positionMs: Long) = recorder.onPosition("book", "version", plan, ReadaloudPlaybackPosition(
			sessionId = "plan", trackIndex = 0, mediaId = "readaloud:one", positionMs = positionMs,
			durationMs = 600_000, isPlaying = true, playbackSpeed = 1f
		))
		fun saved() = binderyAudiobookSavedProgress(preferences.binderyAudiobookProgressJson, "book", "version")?.positionMs

		recorder.beginSession("book")
		report(40_000L)
		preferences.binderyOpdsBaseUrl = "https://another.example.test/opds"
		assertNull(saved())
		report(60_000L) // Last progress pulse from the outgoing playback session.
		assertNull(saved())
		recorder.beginSession("book")
		report(20_000L)
		assertEquals(20_000L, saved())
		preferences.binderyOpdsBaseUrl = firstLibrary
		assertEquals(60_000L, saved())
	}

	private companion object {
		const val firstLibrary = "https://example.test/opds"
	}
}
