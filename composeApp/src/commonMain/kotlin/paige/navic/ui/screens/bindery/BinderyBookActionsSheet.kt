package paige.navic.ui.screens.bindery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import navic.composeapp.generated.resources.Res
import navic.composeapp.generated.resources.action_book_remove_history
import navic.composeapp.generated.resources.action_illustrations_request
import navic.composeapp.generated.resources.action_illustrations_withdraw
import navic.composeapp.generated.resources.info_artwork_count
import navic.composeapp.generated.resources.info_artwork_declined
import navic.composeapp.generated.resources.info_artwork_failed
import navic.composeapp.generated.resources.info_artwork_generated
import navic.composeapp.generated.resources.info_artwork_generating
import navic.composeapp.generated.resources.info_artwork_generating_percent
import navic.composeapp.generated.resources.info_artwork_loading
import navic.composeapp.generated.resources.info_artwork_none
import navic.composeapp.generated.resources.info_artwork_partial
import navic.composeapp.generated.resources.info_artwork_plates
import navic.composeapp.generated.resources.info_artwork_requested
import navic.composeapp.generated.resources.info_illustrations_request_failed
import navic.composeapp.generated.resources.label_book_actions_clips
import navic.composeapp.generated.resources.label_book_actions_cover
import navic.composeapp.generated.resources.label_reader_open_illustrations
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import paige.navic.data.remote.bindery.binderyApiKeyHeaders
import paige.navic.domain.manager.PreferenceManager
import paige.navic.domain.repositories.BinderyRepository
import paige.navic.ui.components.common.CoverArt
import kotlin.math.roundToInt

/** The book a long press on a shelf card acts on. [row] is the ebook edition being read, if any. */
data class BinderyBookActionsTarget(
	val key: String,
	val bookId: String,
	val title: String,
	val imageUrl: String?,
	val row: BinderyBookVersionRow?
)

/**
 * Long press on a book of the hub shelves: how far Bindery's generated artwork has come (the landscape
 * cover, the illustrated edition and its living clips), the illustrations request, and removing the
 * book from the reading or listening history.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BinderyBookActionsSheet(
	target: BinderyBookActionsTarget,
	onDismissRequest: () -> Unit,
	onRemoveFromHistory: () -> Unit
) {
	val preferenceManager = koinInject<PreferenceManager>()
	val binderyRepository = koinInject<BinderyRepository>()
	val scope = rememberCoroutineScope()
	val binderyBookId = remember(target.bookId) { binderyBookRouteId(target.bookId) }
	var illustrations by remember(target.key) { mutableStateOf<BinderyIllustrationsInfo?>(null) }
	var loaded by remember(target.key) { mutableStateOf(false) }
	var busy by remember(target.key) { mutableStateOf(false) }
	var failed by remember(target.key) { mutableStateOf(false) }
	suspend fun load(cachedFirst: Boolean) {
		if (cachedFirst) {
			withContext(Dispatchers.IO) { binderyRepository.getCachedManifest(binderyBookId).getOrNull() }
				?.let { manifest -> illustrations = manifest.illustrationsInfo(binderyBookId) }
		}
		withContext(Dispatchers.IO) { binderyRepository.getManifest(binderyBookId, forceRefresh = true).getOrNull() }
			?.let { manifest -> illustrations = manifest.illustrationsInfo(binderyBookId) }
		loaded = true
	}
	LaunchedEffect(binderyBookId) { load(cachedFirst = true) }

	fun changeRequest(path: String, withdraw: Boolean) {
		if (busy) return
		busy = true
		failed = false
		scope.launch {
			val result = withContext(Dispatchers.IO) {
				if (withdraw) binderyRepository.withdrawAction(path) else binderyRepository.performAction(path)
			}
			failed = result.isFailure
			load(cachedFirst = false)
			busy = false
		}
	}

	ModalBottomSheet(onDismissRequest = onDismissRequest) {
		Column(
			modifier = Modifier
				.fillMaxWidth()
				.verticalScroll(rememberScrollState())
				.padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
			verticalArrangement = Arrangement.spacedBy(16.dp)
		) {
			Row(
				horizontalArrangement = Arrangement.spacedBy(18.dp),
				verticalAlignment = Alignment.CenterVertically
			) {
				CoverArt(
					coverArtId = null,
					imageUrl = target.imageUrl,
					imageRequestHeaders = binderyApiKeyHeaders(preferenceManager.binderyApiKey),
					contentDescription = target.title,
					fallbackKind = "Book",
					modifier = Modifier.width(56.dp).aspectRatio(2f / 3f),
					square = false,
					contentScale = ContentScale.Fit
				)
				Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
					Text(
						text = target.title,
						style = MaterialTheme.typography.titleLarge,
						fontWeight = FontWeight.SemiBold,
						maxLines = 2,
						overflow = TextOverflow.Ellipsis
					)
					target.row?.let { row ->
						Text(
							text = listOfNotNull(
								binderyEditionLabel(row),
								row.language?.let(::binderyLanguageFlagLabel)
							).joinToString(" · "),
							style = MaterialTheme.typography.bodyMedium,
							color = MaterialTheme.colorScheme.onSurfaceVariant,
							maxLines = 1,
							overflow = TextOverflow.Ellipsis
						)
					}
				}
			}
			HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
			Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
				target.row?.let { row ->
					BinderyBookActionsLine(stringResource(Res.string.label_book_actions_cover)) {
						BinderyArtworkStatusText(binderyCoverStatus(row.coverxStatus, row.coverRequestState))
					}
				}
				val info = illustrations
				BinderyBookActionsLine(stringResource(Res.string.label_reader_open_illustrations)) {
					if (info == null) {
						BinderyArtworkLoadingText(loaded)
					} else {
						Row(verticalAlignment = Alignment.CenterVertically) {
							BinderyArtworkStatusText(info.platesStatus(), modifier = Modifier.weight(1f, fill = false))
							info.withdrawPath?.let { path ->
								TextButton(onClick = { changeRequest(path, withdraw = true) }, enabled = !busy) {
									Text(stringResource(Res.string.action_illustrations_withdraw))
								}
							} ?: info.requestPath?.let { path ->
								TextButton(onClick = { changeRequest(path, withdraw = false) }, enabled = !busy) {
									Text(stringResource(Res.string.action_illustrations_request))
								}
							}
						}
					}
				}
				BinderyBookActionsLine(stringResource(Res.string.label_book_actions_clips)) {
					if (info == null) BinderyArtworkLoadingText(loaded) else BinderyArtworkStatusText(info.clipsStatus())
				}
				if (failed) {
					Text(
						text = stringResource(Res.string.info_illustrations_request_failed),
						style = MaterialTheme.typography.bodySmall,
						color = MaterialTheme.colorScheme.error
					)
				}
			}
			HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
			OutlinedButton(
				onClick = onRemoveFromHistory,
				colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
				modifier = Modifier.fillMaxWidth()
			) {
				Text(stringResource(Res.string.action_book_remove_history))
			}
		}
	}
}

@Composable
private fun BinderyBookActionsLine(label: String, content: @Composable () -> Unit) {
	Row(verticalAlignment = Alignment.CenterVertically) {
		Text(
			text = "$label:",
			style = MaterialTheme.typography.bodyLarge,
			color = MaterialTheme.colorScheme.onSurfaceVariant,
			modifier = Modifier.width(140.dp)
		)
		Row(modifier = Modifier.weight(1f)) { content() }
	}
}

@Composable
private fun BinderyArtworkLoadingText(loaded: Boolean) {
	Text(
		text = stringResource(if (loaded) Res.string.info_artwork_none else Res.string.info_artwork_loading),
		style = MaterialTheme.typography.bodyMedium,
		color = MaterialTheme.colorScheme.onSurfaceVariant
	)
}

@Composable
private fun BinderyArtworkStatusText(status: BinderyArtworkStatus, modifier: Modifier = Modifier) {
	val state = when (status.state) {
		BinderyArtworkState.Generated -> stringResource(Res.string.info_artwork_generated)
		BinderyArtworkState.Partial -> stringResource(Res.string.info_artwork_partial)
		BinderyArtworkState.Generating -> status.progress?.let { progress ->
			stringResource(Res.string.info_artwork_generating_percent, "${(progress * 100.0).roundToInt()}%")
		} ?: stringResource(Res.string.info_artwork_generating)
		BinderyArtworkState.Requested -> stringResource(Res.string.info_artwork_requested)
		BinderyArtworkState.Declined -> stringResource(Res.string.info_artwork_declined)
		BinderyArtworkState.Failed -> stringResource(Res.string.info_artwork_failed)
		BinderyArtworkState.None -> stringResource(Res.string.info_artwork_none)
	}
	val count = when {
		status.done != null && status.total != null ->
			stringResource(Res.string.info_artwork_count, status.done.toString(), status.total.toString())
		status.total != null && status.total > 0 -> stringResource(Res.string.info_artwork_plates, status.total.toString())
		else -> null
	}
	Text(
		text = listOfNotNull(state, count).joinToString(" · "),
		style = MaterialTheme.typography.bodyMedium,
		color = if (status.state == BinderyArtworkState.Generated) {
			MaterialTheme.colorScheme.tertiary
		} else {
			MaterialTheme.colorScheme.onSurfaceVariant
		},
		modifier = modifier
	)
}
