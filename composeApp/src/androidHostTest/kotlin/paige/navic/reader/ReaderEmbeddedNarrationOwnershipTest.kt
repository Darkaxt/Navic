package paige.navic.reader

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import paige.navic.shared.AudiobookPlaybackManager
import paige.navic.shared.AudiobookPlaybackTimelineSnapshot
import paige.navic.ui.core.AudiobookMiniPlayerUiState

class ReaderEmbeddedNarrationOwnershipTest {
	private class FakeAudiobookPlaybackManager : AudiobookPlaybackManager {
		private val _uiState = MutableStateFlow(AudiobookMiniPlayerUiState())
		override val uiState: StateFlow<AudiobookMiniPlayerUiState> = _uiState.asStateFlow()
		private val _playbackTimelineRevision = MutableStateFlow(0L)
		override val playbackTimelineRevision: StateFlow<Long> = _playbackTimelineRevision.asStateFlow()

		val loadCalls = mutableListOf<LoadCall>()
		val dispatchedCommands = mutableListOf<ReaderReadaloudPlaybackCommand>()
		private var activePlan: ReadaloudPlaybackPlan? = null
		private var currentPositionMs: Long = 0L
		private var currentTrackIndex: Int = 0
		private var currentMediaId: String? = null
		private var playing: Boolean = false

		data class LoadCall(
			val plan: ReadaloudPlaybackPlan?,
			val bookId: String,
			val versionRowId: String,
			val playWhenReady: Boolean
		)

		override fun currentPlaybackTimelineSnapshot(): AudiobookPlaybackTimelineSnapshot? {
			val plan = activePlan ?: return null
			val mediaId = currentMediaId ?: return null
			if (!readaloudPlanMatchesLoadedMedia(plan, mediaId)) return null
			return AudiobookPlaybackTimelineSnapshot(
				sessionGeneration = 1L,
				timelineRevision = _playbackTimelineRevision.value,
				position = ReadaloudPlaybackPosition(
					sessionId = plan.sessionId,
					trackIndex = currentTrackIndex,
					mediaId = mediaId,
					positionMs = currentPositionMs,
					durationMs = 120_000L,
					isPlaying = playing,
					playbackSpeed = plan.playbackSpeed,
					isAdvancing = playing
				)
			)
		}

		override fun load(
			playbackPlan: ReadaloudPlaybackPlan?,
			bookId: String,
			bookTitle: String,
			versionRowId: String,
			coverUrl: String?,
			coverCacheKey: String?,
			imageRequestHeaders: Map<String, String>,
			playWhenReady: Boolean
		) {
			loadCalls += LoadCall(playbackPlan, bookId, versionRowId, playWhenReady)
			activePlan = playbackPlan
			if (playbackPlan == null) {
				playing = false
				currentMediaId = null
				_uiState.value = AudiobookMiniPlayerUiState()
				return
			}
			currentTrackIndex = playbackPlan.startTrackIndex
			currentPositionMs = playbackPlan.startPositionMs
			currentMediaId = playbackPlan.mediaItems.getOrNull(currentTrackIndex)?.mediaId
			playing = playWhenReady
			_uiState.value = AudiobookMiniPlayerUiState(
				isAvailable = playbackPlan.mediaItems.isNotEmpty(),
				isPlaying = playWhenReady,
				bookId = bookId,
				bookTitle = bookTitle,
				versionRowId = versionRowId,
				trackIndex = currentTrackIndex,
				mediaId = currentMediaId,
				positionMs = currentPositionMs,
				playbackSpeed = playbackPlan.playbackSpeed
			)
			_playbackTimelineRevision.value += 1L
		}

		override fun dispatch(command: ReaderReadaloudPlaybackCommand) {
			dispatchedCommands += command
			when (command) {
				ReaderReadaloudPlaybackCommand.Play -> playing = true
				ReaderReadaloudPlaybackCommand.Pause -> playing = false
				ReaderReadaloudPlaybackCommand.StopAndReset -> {
					playing = false
					currentPositionMs = 0L
				}
				is ReaderReadaloudPlaybackCommand.SeekTo -> currentPositionMs = command.positionMs
				is ReaderReadaloudPlaybackCommand.SeekToTrack -> {
					currentTrackIndex = command.trackIndex
					currentPositionMs = command.positionMs
					currentMediaId = activePlan?.mediaItems?.getOrNull(command.trackIndex)?.mediaId
				}
				is ReaderReadaloudPlaybackCommand.SetSpeed -> Unit
				is ReaderReadaloudPlaybackCommand.SetSyncEnabled -> Unit
			}
			_uiState.value = _uiState.value.copy(
				isPlaying = playing,
				trackIndex = currentTrackIndex,
				mediaId = currentMediaId,
				positionMs = currentPositionMs
			)
			_playbackTimelineRevision.value += 1L
		}

		fun simulatePositionAdvance(positionMs: Long) {
			currentPositionMs = positionMs
			_uiState.value = _uiState.value.copy(positionMs = positionMs)
			_playbackTimelineRevision.value += 1L
		}
	}

	private fun plan(sessionId: String, title: String, mediaId: String) = ReadaloudPlaybackPlan(
		sessionId = sessionId,
		title = title,
		kind = ReaderPublicationKind.Readaloud,
		mediaItems = listOf(
			ReadaloudMediaItemDescriptor(
				mediaId = mediaId,
				uri = "https://example.test/$mediaId.mp3",
				title = "Chapter 1",
				subtitle = null,
				artist = null,
				albumTitle = title,
				albumArtist = null,
				trackNumber = 1,
				discNumber = 1,
				requestHeaders = emptyMap()
			)
		),
		startTrackIndex = 0,
		startPositionMs = 0L,
		playbackSpeed = 1f
	)

	@Test
	fun openingEmbeddedNarrationLeavesPlayingOrPausedAudiobookAloneAndNeverLeaksPositions() {
		for (initiallyPlaying in listOf(true, false)) {
			val manager = FakeAudiobookPlaybackManager()
			val standalonePlan = plan("audiobook-session", "Standalone Audiobook", "standalone-track-1")
			val embeddedPlan = plan("embedded-session", "Embedded EPUB", "embedded-track-1")
			manager.load(
				playbackPlan = standalonePlan,
				bookId = "audiobook-1",
				bookTitle = "Standalone Audiobook",
				versionRowId = "ab-row-1",
				coverUrl = null,
				coverCacheKey = null,
				imageRequestHeaders = emptyMap(),
				playWhenReady = initiallyPlaying
			)
			manager.simulatePositionAdvance(42_000L)

			// Preparing the embedded EPUB bridge does NOT load or dispatch anything.
			val bridge = EmbeddedReadaloudPlaybackBridge(
				audiobookPlaybackManager = manager,
				bookId = "epub-2",
				bookTitle = "Embedded EPUB",
				versionRowId = embeddedReadaloudVersionRowId("/opds/epub-2"),
				currentPlan = { embeddedPlan }
			)

			assertEquals(1, manager.loadCalls.size, "opening must not replace the standalone audiobook")
			assertEquals("audiobook-1", manager.uiState.value.bookId)
			assertEquals(initiallyPlaying, manager.uiState.value.isPlaying)
			assertFalse(bridge.isLoaded())
			assertNull(bridge.currentLoadedPosition(), "standalone audiobook position must never leak to EPUB")

			// Non-Play commands while another book owns the player must not touch the standalone audiobook.
			bridge.pause()
			bridge.stopAndReset()
			bridge.setPlaybackSpeed(1.5f)
			assertTrue(manager.dispatchedCommands.isEmpty())
			assertEquals("audiobook-1", manager.uiState.value.bookId)
			assertEquals(initiallyPlaying, manager.uiState.value.isPlaying)
		}
	}

	@Test
	fun playInReaderTakesOverAudiobookOwnerAndPublishesOnlyLoadedMediumPositions() {
		val manager = FakeAudiobookPlaybackManager()
		val standalonePlan = plan("audiobook-session", "Standalone Audiobook", "standalone-track-1")
		val embeddedPlan = plan("embedded-session", "Embedded EPUB", "embedded-track-1")
		manager.load(
			playbackPlan = standalonePlan,
			bookId = "audiobook-1",
			bookTitle = "Standalone Audiobook",
			versionRowId = "ab-row-1",
			coverUrl = null,
			coverCacheKey = null,
			imageRequestHeaders = emptyMap(),
			playWhenReady = true
		)

		val bridge = EmbeddedReadaloudPlaybackBridge(
			audiobookPlaybackManager = manager,
			bookId = "epub-2",
			bookTitle = "Embedded EPUB",
			versionRowId = embeddedReadaloudVersionRowId("/opds/epub-2"),
			currentPlan = { embeddedPlan }
		)

		// Existing reader audio controls expose Play when embedded narration route is active.
		val control = readerWhispersyncPlaybackControlState(
			status = ReaderWhispersyncStatus(),
			playbackState = ReaderReadaloudPlaybackUiState(isAvailable = true, isPlaying = false),
			hasPreparedVisibleTarget = false,
			embeddedNarrationActive = true
		)
		assertTrue(control.visible)
		assertTrue(control.enabled)
		assertEquals(ReaderReadaloudPlaybackCommand.Play, control.command)

		// Plain books without embedded narration stay hidden (no layout change).
		val plainControl = readerWhispersyncPlaybackControlState(
			status = ReaderWhispersyncStatus(),
			playbackState = null,
			hasPreparedVisibleTarget = false,
			embeddedNarrationActive = false
		)
		assertFalse(plainControl.visible)

		// Pressing Play takes over AudiobookPlaybackManager with playWhenReady = true.
		bridge.play()
		assertEquals(2, manager.loadCalls.size)
		assertEquals("epub-2", manager.loadCalls.last().bookId)
		assertTrue(manager.loadCalls.last().playWhenReady)
		assertTrue(bridge.isLoaded())
		assertTrue(manager.uiState.value.isPlaying)

		manager.simulatePositionAdvance(15_500L)
		val loadedPosition = assertNotNull(bridge.currentLoadedPosition())
		assertEquals("embedded-track-1", loadedPosition.mediaId)
		assertEquals(15_500L, loadedPosition.positionMs)

		// Pause drives the loaded embedded narration.
		bridge.pause()
		assertFalse(manager.uiState.value.isPlaying)
		assertEquals(
			listOf<ReaderReadaloudPlaybackCommand>(ReaderReadaloudPlaybackCommand.Pause),
			manager.dispatchedCommands
		)

		// If the standalone audiobook takes back over, positions no longer go to the embedded EPUB.
		manager.load(
			playbackPlan = standalonePlan,
			bookId = "audiobook-1",
			bookTitle = "Standalone Audiobook",
			versionRowId = "ab-row-1",
			coverUrl = null,
			coverCacheKey = null,
			imageRequestHeaders = emptyMap(),
			playWhenReady = true
		)
		assertFalse(bridge.isLoaded())
		assertNull(bridge.currentLoadedPosition())
	}

	@Test
	fun mediaMismatchGuardPreventsCrossBookPositionPublishing() {
		val bookA = plan("session-a", "Book A", "media-a")
		val bookB = plan("session-b", "Book B", "media-b")

		assertTrue(readaloudPlanMatchesLoadedMedia(bookA, "media-a"))
		assertFalse(readaloudPlanMatchesLoadedMedia(bookA, "media-b"))
		assertFalse(readaloudPlanMatchesLoadedMedia(bookB, "media-a"))
		assertFalse(readaloudPlanMatchesLoadedMedia(bookA, null))
		assertFalse(readaloudPlanMatchesLoadedMedia(null, "media-a"))

		val audioControllerSource = File(
			"src/androidMain/kotlin/paige/navic/reader/ReadaloudAudioController.android.kt"
		).readText()
		val managerSource = File(
			"src/androidMain/kotlin/paige/navic/shared/AndroidAudiobookPlaybackManager.kt"
		).readText()
		val runtimeHostSource = File(
			"src/androidMain/kotlin/paige/navic/ui/screens/reader/ReaderReadaloudRuntimeHost.android.kt"
		).readText()

		assertContains(audioControllerSource, "readaloudPlanMatchesLoadedMedia(currentPlan, currentMediaId)")
		assertContains(managerSource, "readaloudPlanMatchesLoadedMedia(plan, position.mediaId)")
		assertFalse(
			runtimeHostSource.contains("controller.load(loadedRuntime.playbackPlan"),
			"opening an embedded narration EPUB must not load into the player"
		)
	}

	/** What the full player's Play button computes. */
	private fun fullPlayerPlayEnabled(playback: ReaderReadaloudPlaybackUiState, pageHeld: Boolean): Boolean {
		val pageControl = readerWhispersyncPlaybackControlState(
			status = ReaderWhispersyncStatus(),
			playbackState = playback,
			hasPreparedVisibleTarget = false,
			pageHeld = pageHeld,
			embeddedNarrationActive = true
		)
		val canPlay = readerWhispersyncPlayerCanPlay(true, pageControl, whispersyncCanPlay = false)
		return readerWhispersyncTransportEnabled(playback, hasPreparedVisibleTarget = canPlay) &&
			(playback.isPlaying || canPlay)
	}

	@Test
	fun theFullPlayerOffersPlayForEmbeddedNarrationWhenThePageDoes() {
		val ready = ReaderReadaloudPlaybackUiState(isAvailable = true, isPlaying = false)
		assertTrue(fullPlayerPlayEnabled(ready, pageHeld = false))
		assertFalse(fullPlayerPlayEnabled(ready, pageHeld = true))
		assertTrue(fullPlayerPlayEnabled(ready.copy(isPlaying = true), pageHeld = true))
		assertFalse(fullPlayerPlayEnabled(ReaderReadaloudPlaybackUiState(isAvailable = false), pageHeld = false))

		// Whispersync keeps its own condition.
		val idle = ReaderWhispersyncPlaybackControlState(enabled = true)
		assertFalse(readerWhispersyncPlayerCanPlay(false, idle, whispersyncCanPlay = false))
		assertTrue(readerWhispersyncPlayerCanPlay(false, idle.copy(enabled = false), whispersyncCanPlay = true))
	}

	@Test
	fun aStepInAnEmbeddedBookBeforePlaySendsNothingToTheAudiobookPlayer() {
		val controller = ReaderController()
		val embedded = controller.withTransportAudioCarry(embeddedNarrationActive = true)
		assertNull(embedded.state.whispersync.navigationPauseCommand())
		assertNull(embedded.navigateToNextChapter().readaloudPlaybackCommand)
		assertNull(embedded.navigateToPreviousChapter().readaloudPlaybackCommand)
		assertEquals(
			ReaderReadaloudPlaybackCommand.Pause,
			controller.withTransportAudioCarry().state.whispersync.navigationPauseCommand()
		)

		val screen = File("src/commonMain/kotlin/paige/navic/ui/screens/reader/ReaderScreen.kt").readText()
		val dispatch = screen.substringAfter("step.readaloudPlaybackCommand?.let").substringBefore("step.wordSyncEffects")
		assertContains(dispatch, "if (embeddedNarrationActive) {")
	}
}
