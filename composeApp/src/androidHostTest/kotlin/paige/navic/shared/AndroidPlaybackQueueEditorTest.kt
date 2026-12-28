package paige.navic.shared

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import paige.navic.domain.manager.PlaybackAccountBoundary
import paige.navic.domain.models.DomainExplicitStatus
import paige.navic.domain.models.DomainSong
import paige.navic.ui.core.PlayerUiState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AndroidPlaybackQueueEditorTest {
	private inner class Fixture(scope: TestScope, shown: List<String>, index: Int = 0) {
		val player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
		val connected = MutableStateFlow<Player?>(null)
		val failed = MutableStateFlow(false)
		val initialState = CompletableDeferred<Unit>()
		val state = MutableStateFlow(PlayerUiState(queue = shown.map(::song), currentIndex = if (shown.isEmpty()) -1 else index,
			isPaused = true, playbackOwnerId = "account"))
		val boundary = PlaybackAccountBoundary("account", dispatcher = StandardTestDispatcher(scope.testScheduler))
		val synchronizer = DefaultAndroidPlaybackStateSynchronizer(scope, { connected.value }, ::item, {},
			StandardTestDispatcher(scope.testScheduler))
		var notices = 0
		val editor = AndroidPlaybackQueueEditor(scope, connected, failed, state, boundary, { initialState.await() },
			synchronizer, { state.update { it.copy(currentIndex = player.currentMediaItemIndex) } }, synchronizer::sync, {},
			::item, StandardTestDispatcher(scope.testScheduler))

		fun add(id: String, next: Boolean = false) = editor.enqueue(listOf(song(id)), next) { notices++ }
		fun shown() = state.value.queue.map { it.id }
		fun engine() = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
	}

	private fun check(shown: List<String>, index: Int = 0, block: TestScope.(Fixture) -> Unit) = runTest {
		val fixture = Fixture(this, shown, index)
		try { block(fixture) } finally { fixture.player.release() }
	}

	@Test
	fun editsWaitForALateConnectionToAPlayingEngineAndKeepTheirOrder() = check(listOf("a", "b")) { f ->
		f.player.setMediaItems(listOf(item(song("a")), item(song("b"))), 1, 17_000L)
		f.initialState.complete(Unit)
		f.add("c")
		f.add("d")
		runCurrent()
		assertEquals(listOf("a", "b"), f.shown())
		assertEquals(0, f.notices)
		f.connected.value = f.player
		runCurrent()
		assertEquals(listOf("a", "b", "c", "d"), f.engine())
		assertEquals(f.engine(), f.shown())
		assertEquals(17_000L, f.player.currentPosition)
		assertEquals(2, f.notices)
	}

	@Test
	fun editsWaitForALateConnectionToAnEmptyEngineAndTheSavedQueue() = check(listOf("a", "b"), index = 1) { f ->
		f.initialState.complete(Unit)
		f.add("next", next = true)
		runCurrent()
		f.connected.value = f.player
		runCurrent()
		assertEquals(listOf("a", "b", "next"), f.engine())
		assertEquals(f.engine(), f.shown())
		assertEquals(1, f.player.currentMediaItemIndex)
	}

	@Test
	fun clearingTheQueueDropsEditsThatStillWait() = check(listOf("a")) { f ->
		f.initialState.complete(Unit)
		f.add("old")
		runCurrent()
		f.editor.onQueueCleared()
		f.state.update { it.copy(queue = emptyList(), currentIndex = -1) }
		f.add("new")
		f.connected.value = f.player
		runCurrent()
		assertEquals(listOf("new"), f.engine())
		assertEquals(f.engine(), f.shown())
		assertEquals(1, f.notices)
	}

	@Test
	fun anEditResumedInsideTheClearIsAlreadyDropped() = check(listOf("a")) { f ->
		// The clear cancels a restore, and on the main thread the edit waiting for it resumes at once.
		val restore = CompletableDeferred<Unit>()
		val waiting = object : AndroidPlaybackStateSynchronizer by f.synchronizer {
			override suspend fun awaitQueue(state: () -> PlayerUiState) = restore.await()
		}
		val immediate = UnconfinedTestDispatcher(testScheduler)
		val editor = AndroidPlaybackQueueEditor(CoroutineScope(immediate), f.connected, f.failed, f.state, f.boundary,
			{}, waiting, {}, {}, {}, ::item, immediate)
		f.player.setMediaItem(item(song("a")))
		f.connected.value = f.player
		editor.enqueue(listOf(song("x")), next = false) { f.notices++ }
		editor.onQueueCleared()
		restore.complete(Unit)
		assertEquals(listOf("a"), f.engine())
		assertEquals(listOf("a"), f.shown())
		assertEquals(0, f.notices)
	}

	@Test
	fun clearingBeforeTheConnectionAlsoClearsAPlayerThatStillHoldsTheOldQueue() = check(listOf("a", "b")) { f ->
		f.player.setMediaItems(listOf(item(song("a")), item(song("b"))))
		f.initialState.complete(Unit)
		f.editor.onQueueCleared()
		f.state.update { it.copy(queue = emptyList(), currentIndex = -1) }
		f.add("x")
		f.editor.onConnected(f.player)
		f.connected.value = f.player
		runCurrent()
		assertEquals(listOf("x"), f.engine())
		assertEquals(f.engine(), f.shown())
		// A later reconnection finds nothing left to clear.
		f.editor.onConnected(f.player)
		assertEquals(listOf("x"), f.engine())
	}

	@Test
	fun playNextUsesTheIndexOfAPlayerThatConnectedBeforeTheSavedStateWasRead() = check(listOf("a", "b", "c")) { f ->
		f.player.setMediaItems(listOf("a", "b", "c").map { item(song(it)) }, 1, 0L)
		f.connected.value = f.player
		f.add("x", next = true)
		runCurrent()
		assertEquals(listOf("a", "b", "c"), f.engine())
		// The saved state still says "a"; the player is at "b".
		f.initialState.complete(Unit)
		runCurrent()
		assertEquals(listOf("a", "b", "x", "c"), f.engine())
		assertEquals(f.engine(), f.shown())
	}

	@Test
	fun failedConnectionKeepsTheSongInTheShownQueue() = check(listOf("a")) { f ->
		f.initialState.complete(Unit)
		f.add("b")
		f.failed.value = true
		runCurrent()
		assertEquals(listOf("a", "b"), f.shown())
		assertEquals(1, f.notices)
	}

	private fun item(song: DomainSong) = MediaItem.Builder().setMediaId(song.id).setUri("file:///music/${song.id}.flac").build()
	private fun song(id: String) = DomainSong(id = id, title = id, artistName = "Artist", artistId = null,
		albumTitle = null, albumId = null, parentId = null, comment = null, trackNumber = null, discNumber = null,
		isrc = emptyList(), year = null, genre = null, genres = emptyList(), moods = emptyList(), duration = 100.seconds,
		bpm = null, contributors = emptyList(), userRating = null, averageRating = null, bitRate = null,
		bitDepth = null, sampleRate = null, audioChannelCount = null, replayGain = null, fileSize = 100,
		fileExtension = "flac", mimeType = "audio/flac", filePath = null, starredAt = null, coverArtId = null,
		musicBrainzId = null, explicitStatus = DomainExplicitStatus.Unknown)
}
