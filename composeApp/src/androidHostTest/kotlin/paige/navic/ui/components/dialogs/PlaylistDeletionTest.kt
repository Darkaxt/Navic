package paige.navic.ui.components.dialogs

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import navic.composeapp.generated.resources.Res
import navic.composeapp.generated.resources.notice_playlist_deletion_queued
import org.jetbrains.compose.resources.StringResource
import paige.navic.ui.core.UiState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistDeletionTest {
	@Test
	fun theDialogWaitsForDurableSubmissionAndOnlyReportsQueuedDeletion() = runTest {
		Dispatchers.setMain(StandardTestDispatcher(testScheduler))
		val committed = CompletableDeferred<Unit>()
		val notices = mutableListOf<StringResource>()
		val viewModel = DeletionViewModel(
			submitDeletion = { endpoint, id ->
				assertEquals(DeletionEndpoint.PLAYLIST, endpoint)
				assertEquals("playlist", id)
				committed.await()
			},
			notify = { notices += it }
		)
		try {
			val completion = async { viewModel.events.first() }
			viewModel.delete(DeletionEndpoint.PLAYLIST, "playlist")
			runCurrent()
			assertIs<UiState.Loading<*>>(viewModel.state.value)
			assertEquals(emptyList(), notices)
			assertFalse(completion.isCompleted)

			committed.complete(Unit)
			runCurrent()
			assertEquals(listOf(Res.string.notice_playlist_deletion_queued), notices)
			assertEquals(DeletionViewModel.Event.Dismiss, completion.await())
		} finally {
			viewModel.viewModelScope.cancel()
			Dispatchers.resetMain()
		}
	}
}
