package paige.navic.ui.components.dialogs

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import navic.composeapp.generated.resources.Res
import navic.composeapp.generated.resources.action_cancel
import navic.composeapp.generated.resources.action_delete
import navic.composeapp.generated.resources.info_action_is_permanent
import navic.composeapp.generated.resources.info_error
import navic.composeapp.generated.resources.notice_playlist_deletion_queued
import navic.composeapp.generated.resources.notice_deleted_share
import navic.composeapp.generated.resources.title_delete_playlist
import navic.composeapp.generated.resources.title_delete_share
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import paige.navic.icons.Icons
import paige.navic.icons.outlined.Delete
import paige.navic.ui.components.common.FormButton
import paige.navic.ui.core.UiState

enum class DeletionEndpoint(
	val questionText: StringResource,
	val submittedText: StringResource
) {
	PLAYLIST(Res.string.title_delete_playlist, Res.string.notice_playlist_deletion_queued),
	SHARE(Res.string.title_delete_share, Res.string.notice_deleted_share)
}

class DeletionViewModel(
	private val submitDeletion: suspend (DeletionEndpoint, String) -> Unit,
	private val notify: (StringResource) -> Unit
) : ViewModel() {
	val state: StateFlow<UiState<Nothing?>>
		field = MutableStateFlow<UiState<Nothing?>>(UiState.Success(null))

	private val _events = Channel<Event>()
	val events = _events.receiveAsFlow()

	fun delete(
		endpoint: DeletionEndpoint,
		id: String
	) {
		if (state.value is UiState.Loading) return
		viewModelScope.launch {
			state.value = UiState.Loading()
			try {
				submitDeletion(endpoint, id)
				state.value = UiState.Success(null)
				notify(endpoint.submittedText)
				_events.send(Event.Dismiss)
			} catch (cancelled: CancellationException) {
				throw cancelled
			} catch (error: Exception) {
				state.value = UiState.Error(error = error)
			}
		}
	}

	sealed class Event {
		object Dismiss : Event()
	}
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
fun DeletionDialog(
	endpoint: DeletionEndpoint,
	id: String?,
	onIdClear: () -> Unit,
	onRefresh: () -> Unit
) {
	val viewModel = koinViewModel<DeletionViewModel>()
	val state by viewModel.state.collectAsState()

	LaunchedEffect(Unit) {
		viewModel.events.collect { event ->
			when (event) {
				is DeletionViewModel.Event.Dismiss -> {
					onIdClear()
					onRefresh()
				}
			}
		}
	}

	id?.let {
		FormDialog(
			onDismissRequest = {
				if (state !is UiState.Loading) {
					onIdClear()
				}
			},
			icon = { Icon(Icons.Outlined.Delete, null) },
			title = { Text(stringResource(endpoint.questionText)) },
			buttons = {
				FormButton(
					onClick = { viewModel.delete(endpoint, id) },
					color = MaterialTheme.colorScheme.error,
					enabled = state !is UiState.Loading
				) {
					if (state is UiState.Loading) {
						CircularProgressIndicator(Modifier.size(20.dp))
					}
					Text(stringResource(Res.string.action_delete))
				}
				FormButton(onClick = onIdClear, enabled = state !is UiState.Loading) {
					Text(stringResource(Res.string.action_cancel))
				}
			},
			content = {
				(state as? UiState.Error)?.error?.let {
					SelectionContainer {
						Text("$it")
					}
				}
				Text(
					stringResource(
						if (state !is UiState.Error)
							Res.string.info_action_is_permanent
						else Res.string.info_error
					)
				)
			}
		)
	}
}
