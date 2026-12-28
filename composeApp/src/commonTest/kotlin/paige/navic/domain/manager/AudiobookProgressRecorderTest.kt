package paige.navic.domain.manager

import com.russhwolf.settings.MapSettings
import paige.navic.reader.ReadaloudMediaItemDescriptor
import paige.navic.reader.ReadaloudPlaybackPlan
import paige.navic.reader.ReadaloudPlaybackPosition
import paige.navic.reader.ReaderPublicationKind
import paige.navic.reader.embeddedReadaloudVersionRowId
import paige.navic.reader.resumedAt
import paige.navic.ui.screens.bindery.binderyAudiobookProgressEntries
import paige.navic.ui.screens.bindery.binderyAudiobookSavedProgress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AudiobookProgressRecorderTest {
	private val preferences = PreferenceManager(MapSettings())
	private val recorder = AudiobookProgressRecorder(preferences) { 1_000L }.apply { beginSession("book") }
	private val plan = ReadaloudPlaybackPlan(
		sessionId = "session", title = "Book", kind = ReaderPublicationKind.Ebook,
		mediaItems = listOf(ReadaloudMediaItemDescriptor(
			mediaId = "readaloud:one", uri = "https://example.test/one.mp3", title = "One", subtitle = null,
			artist = null, albumTitle = "Book", albumArtist = null, trackNumber = 1, discNumber = null,
			requestHeaders = emptyMap()
		)),
		startTrackIndex = 0, startPositionMs = 0, playbackSpeed = 1f
	)

	private fun report(positionMs: Long, playing: Boolean, mediaId: String = "readaloud:one") =
		recorder.onPosition("book", "version", plan, ReadaloudPlaybackPosition(
			sessionId = "session", trackIndex = 0, mediaId = mediaId, positionMs = positionMs,
			durationMs = 600_000, isPlaying = playing, playbackSpeed = 1f
		))

	private fun saved() = binderyAudiobookSavedProgress(
		preferences.binderyAudiobookProgressJson, "book", "version"
	)?.positionMs

	@Test
	fun savesWhileListeningAndTheExactPlaceOnPause() {
		report(10_000, playing = true)
		assertEquals(10_000, saved())
		report(10_500, playing = true)
		assertEquals(10_000, saved())
		report(10_700, playing = false)
		assertEquals(10_700, saved())
	}

	@Test
	fun loadingOrResettingWithoutListeningSavesNothing() {
		report(5_000, playing = false)
		assertNull(saved())
		report(10_000, playing = true)
		recorder.reset()
		report(0, playing = false)
		assertEquals(10_000, saved())
	}

	@Test
	fun embeddedNarrationSavesNoListeningPositionAndKeepsTheAudiobooksOwn() {
		report(10_000, playing = true)
		recorder.beginSession("book")
		recorder.onPosition("book", embeddedReadaloudVersionRowId("/opds/book"), plan, ReadaloudPlaybackPosition(
			sessionId = "session", trackIndex = 0, mediaId = "readaloud:one", positionMs = 90_000,
			durationMs = 600_000, isPlaying = true, playbackSpeed = 1f
		))
		assertEquals(10_000, saved())
		assertEquals(1, binderyAudiobookProgressEntries(preferences.binderyAudiobookProgressJson).size)
	}

	@Test
	fun bufferingIsNotListening() {
		recorder.onPosition("book", "version", plan, ReadaloudPlaybackPosition(
			sessionId = "session", trackIndex = 0, mediaId = "readaloud:one", positionMs = 5_000,
			durationMs = 600_000, isPlaying = true, playbackSpeed = 1f, isAdvancing = false
		))
		assertNull(saved())
	}

	@Test
	fun aReconnectedPlayerStartsAtTheLastPlaceOfTheSamePlan() {
		val position = ReadaloudPlaybackPosition(
			sessionId = "session", trackIndex = 0, mediaId = "readaloud:one", positionMs = 90_000,
			durationMs = 600_000, isPlaying = false, playbackSpeed = 1f
		)
		assertEquals(90_000, plan.resumedAt(position).startPositionMs)
		assertEquals(plan, plan.resumedAt(position.copy(mediaId = "readaloud:other")))
		assertEquals(plan, plan.resumedAt(null))
	}

	@Test
	fun anotherBooksAudioInTheSharedPlayerIsNotSaved() {
		report(10_000, playing = true, mediaId = "readaloud:other")
		assertNull(saved())
	}
}
