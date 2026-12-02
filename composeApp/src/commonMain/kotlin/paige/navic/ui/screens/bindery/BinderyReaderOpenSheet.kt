package paige.navic.ui.screens.bindery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import navic.composeapp.generated.resources.Res
import navic.composeapp.generated.resources.action_reader_cache_this_chapter
import navic.composeapp.generated.resources.action_reader_cache_whole_book
import navic.composeapp.generated.resources.action_reader_open_read
import navic.composeapp.generated.resources.action_reader_open_read_and_listen
import navic.composeapp.generated.resources.action_illustrations_request
import navic.composeapp.generated.resources.action_illustrations_withdraw
import navic.composeapp.generated.resources.info_illustrations_declined
import navic.composeapp.generated.resources.info_illustrations_failed
import navic.composeapp.generated.resources.info_illustrations_in_progress
import navic.composeapp.generated.resources.info_illustrations_none
import navic.composeapp.generated.resources.info_illustrations_partial
import navic.composeapp.generated.resources.info_illustrations_ready
import navic.composeapp.generated.resources.info_illustrations_request_failed
import navic.composeapp.generated.resources.info_illustrations_requested
import navic.composeapp.generated.resources.label_reader_open_illustrations
import navic.composeapp.generated.resources.ic_whispersync
import navic.composeapp.generated.resources.info_reader_cache_coverage
import navic.composeapp.generated.resources.info_reader_cache_coverage_none
import navic.composeapp.generated.resources.info_reader_cache_coverage_ready
import navic.composeapp.generated.resources.info_reader_cache_coverage_unknown
import navic.composeapp.generated.resources.info_reader_open_not_started
import navic.composeapp.generated.resources.info_reader_open_read_fraction
import navic.composeapp.generated.resources.label_reader_open_audio_language
import navic.composeapp.generated.resources.label_reader_open_book_language
import navic.composeapp.generated.resources.label_reader_open_edition
import navic.composeapp.generated.resources.label_reader_open_cache_type
import navic.composeapp.generated.resources.label_reader_open_media_type
import navic.composeapp.generated.resources.label_reader_open_narrator
import navic.composeapp.generated.resources.label_reader_open_start_at
import navic.composeapp.generated.resources.label_reader_open_this_edition
import navic.composeapp.generated.resources.option_reader_open_audiobook
import navic.composeapp.generated.resources.option_reader_open_ebook
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import paige.navic.data.remote.bindery.binderyApiKeyHeaders
import paige.navic.domain.manager.PreferenceManager
import paige.navic.domain.repositories.BinderyRepository
import paige.navic.icons.Icons
import paige.navic.icons.outlined.Book
import paige.navic.reader.ReaderEngineCapability
import paige.navic.reader.ReaderPageCacheScope
import paige.navic.reader.supportsReaderEngineCapability
import paige.navic.reader.decodeReaderReadingProgress
import paige.navic.reader.readerPageCacheScopeForBook
import paige.navic.reader.setReaderPageCacheScopeForBook
import paige.navic.ui.components.common.CoverArt
import paige.navic.ui.navigation.Screen
import paige.navic.ui.screens.reader.ReaderPageCacheCoverage
import paige.navic.ui.screens.reader.rememberReaderPageCacheCoverage
import kotlin.math.roundToInt

/**
 * The one sheet an ebook opens through. A header (cover, edition, how far it has been read), then one
 * compact line per choice: media type, narrator, languages, where to start (this edition or the
 * position carried over from a more recently read edition), and the cache type with how much is
 * already cached. One button opens the reader, which then starts without questions. Choices are
 * remembered per book.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BinderyReaderOpenSheet(
	bookId: String,
	bookTitle: String,
	coverImageUrl: String?,
	initialRow: BinderyBookVersionRow,
	editions: List<BinderyBookVersionRow>,
	opdsBaseUrl: String,
	readerLaunchTargetAspectRatio: Double?,
	onDismissRequest: () -> Unit,
	onOpenReader: (Screen.Reader) -> Unit
) {
	val preferenceManager = koinInject<PreferenceManager>()
	val allEditions = remember(editions, initialRow) {
		(listOf(initialRow) + editions).distinctBy { row -> row.id }
	}
	val progresses = remember(bookId) {
		decodeReaderReadingProgress(preferenceManager.readerReadingProgressJson)
			.filter { progress -> progress.bookId.trim() == bookId.trim() }
	}
	val rememberedChoice = remember(bookId) {
		binderyBookLanguageChoice(preferenceManager.binderyBookLanguageChoicesJson, bookId)
	}
	var row by remember(initialRow) { mutableStateOf(initialRow) }
	var audioLanguage by remember(bookId) { mutableStateOf(rememberedChoice.audio) }
	var wantsAudiobook by remember(bookId) { mutableStateOf(rememberedChoice.audiobook ?: true) }
	var narratorIndex by remember(bookId) { mutableStateOf(0) }
	var cacheScope by remember(bookId) { mutableStateOf(preferenceManager.readerPageCacheScopeForBook(bookId)) }
	val bookLanguages = binderyEditionLanguages(allEditions)
	// Several editions in one language (publisher, EPUB/PDF): the reader picks one, nothing is auto-chosen silently.
	val languageEditions = binderyEditionsInLanguage(
		allEditions.filter { edition -> edition.kind == row.kind },
		row.language,
		progresses
	)
	val allMatches = row.whispersyncAudiobookLaunchMatches()
	val audioLanguages = binderyMatchLanguages(allMatches)
	val matches = binderyMatchesForLanguage(allMatches, audioLanguage)
	val ebookDestination = binderyReaderDestinationForVersionRow(
		row = row,
		bookId = bookId,
		bookTitle = bookTitle,
		opdsBaseUrl = opdsBaseUrl,
		fullscreenCoverTargetAspectRatio = readerLaunchTargetAspectRatio
	)
	val matchDestinations = matches.mapNotNull { match ->
		binderyWhispersyncReaderDestinationForMatch(
			ebookRow = row,
			match = match,
			bookId = bookId,
			bookTitle = bookTitle,
			opdsBaseUrl = opdsBaseUrl,
			fullscreenCoverTargetAspectRatio = readerLaunchTargetAspectRatio
		)?.let { destination -> match to destination }
	}
	val audiobook = wantsAudiobook && matchDestinations.isNotEmpty()
	val selectedMatch = matchDestinations.getOrNull(narratorIndex) ?: matchDestinations.firstOrNull()
	val destination = if (audiobook) selectedMatch?.second else ebookDestination
	val ownFraction = remember(row.id, progresses) { binderyEditionProgressFraction(row, progresses) }
	val importSuggestion = remember(row.id, progresses) {
		binderyProgressImportSuggestion(row, allEditions, progresses)
	}
	var startFromOtherEdition by remember(row.id) { mutableStateOf(importSuggestion?.selectedByDefault == true) }
	val coverage = rememberReaderPageCacheCoverage(
		listOfNotNull(ebookDestination) + matchDestinations.map { (_, target) -> target }
	)
	// #84: the book's illustrated edition and its request, straight from Bindery's manifest.
	val binderyRepository = koinInject<BinderyRepository>()
	val illustrationsScope = rememberCoroutineScope()
	val binderyBookId = remember(bookId) { binderyBookRouteId(bookId) }
	var illustrations by remember(bookId) { mutableStateOf<BinderyIllustrationsInfo?>(null) }
	var illustrationsBusy by remember(bookId) { mutableStateOf(false) }
	var illustrationsFailed by remember(bookId) { mutableStateOf(false) }
	suspend fun loadIllustrations(cachedFirst: Boolean) {
		if (cachedFirst) {
			withContext(Dispatchers.IO) { binderyRepository.getCachedManifest(binderyBookId).getOrNull() }
				?.let { manifest -> illustrations = manifest.illustrationsInfo(binderyBookId) }
		}
		withContext(Dispatchers.IO) { binderyRepository.getManifest(binderyBookId, forceRefresh = true).getOrNull() }
			?.let { manifest -> illustrations = manifest.illustrationsInfo(binderyBookId) }
	}
	LaunchedEffect(binderyBookId) { loadIllustrations(cachedFirst = true) }

	fun changeIllustrationsRequest(path: String, withdraw: Boolean) {
		if (illustrationsBusy) return
		illustrationsBusy = true
		illustrationsFailed = false
		illustrationsScope.launch {
			val result = withContext(Dispatchers.IO) {
				if (withdraw) binderyRepository.withdrawAction(path) else binderyRepository.performAction(path)
			}
			illustrationsFailed = result.isFailure
			loadIllustrations(cachedFirst = false)
			illustrationsBusy = false
		}
	}

	fun open(target: Screen.Reader) {
		preferenceManager.binderyBookLanguageChoicesJson = binderyBookLanguageChoicesJsonWithUpdate(
			json = preferenceManager.binderyBookLanguageChoicesJson,
			bookId = bookId,
			choice = BinderyBookLanguageChoice(
				ebook = row.language ?: rememberedChoice.ebook,
				audio = audioLanguage,
				audiobook = if (matchDestinations.isNotEmpty()) wantsAudiobook else rememberedChoice.audiobook
			)
		)
		val suggestion = importSuggestion
		onOpenReader(
			if (startFromOtherEdition && suggestion != null) {
				target.copy(startCfi = null, startHref = null, startProgress = suggestion.fraction)
			} else {
				target
			}
		)
	}

	ModalBottomSheet(onDismissRequest = onDismissRequest) {
		Column(
			modifier = Modifier
				.fillMaxWidth()
				.verticalScroll(rememberScrollState())
				.padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
			verticalArrangement = Arrangement.spacedBy(16.dp)
		) {
			BinderyReaderOpenHeader(
				bookTitle = bookTitle,
				coverImageUrl = coverImageUrl,
				row = row,
				ownFraction = ownFraction
			)
			HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
			Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
				if (matchDestinations.isNotEmpty()) {
					BinderyReaderOpenLine(stringResource(Res.string.label_reader_open_media_type)) {
						BinderyReaderOpenSegments(
							options = listOf(
								stringResource(Res.string.option_reader_open_ebook),
								stringResource(Res.string.option_reader_open_audiobook)
							),
							selectedIndex = if (audiobook) 1 else 0,
							onSelect = { index -> wantsAudiobook = index == 1 }
						)
					}
				}
				if (audiobook && matchDestinations.size > 1) {
					BinderyReaderOpenLine(stringResource(Res.string.label_reader_open_narrator)) {
						BinderyReaderOpenChips(
							labels = matchDestinations.map { (match, _) -> match.oppositeTitle },
							selectedIndex = matchDestinations.indexOf(selectedMatch),
							onSelect = { index -> narratorIndex = index }
						)
					}
				}
				if (bookLanguages.size > 1) {
					BinderyReaderOpenLine(stringResource(Res.string.label_reader_open_book_language)) {
						BinderyReaderOpenChips(
							labels = bookLanguages.map(::binderyLanguageFlagLabel),
							selectedIndex = bookLanguages.indexOf(row.language),
							onSelect = { index ->
								row = binderyEditionForLanguage(allEditions, bookLanguages[index], row, progresses)
								narratorIndex = 0
							}
						)
					}
				}
				if (languageEditions.size > 1) {
					BinderyReaderOpenLine(stringResource(Res.string.label_reader_open_edition)) {
						BinderyReaderOpenChips(
							labels = languageEditions.map(::binderyEditionLabel),
							selectedIndex = languageEditions.indexOfFirst { edition -> edition.id == row.id },
							onSelect = { index ->
								row = languageEditions[index]
								narratorIndex = 0
							}
						)
					}
				}
				if (audiobook && audioLanguages.size > 1) {
					BinderyReaderOpenLine(stringResource(Res.string.label_reader_open_audio_language)) {
						BinderyReaderOpenChips(
							labels = audioLanguages.map(::binderyLanguageFlagLabel),
							selectedIndex = audioLanguages.indexOf(audioLanguage),
							onSelect = { index ->
								audioLanguage = audioLanguages[index]
								narratorIndex = 0
							}
						)
					}
				}
				importSuggestion?.let { suggestion ->
					BinderyReaderOpenLine(stringResource(Res.string.label_reader_open_start_at)) {
						BinderyReaderOpenSegments(
							options = listOf(
								stringResource(Res.string.label_reader_open_this_edition) + " · " +
									binderyPercentLabel(suggestion.ownFraction ?: 0.0),
								suggestion.sourceTitle + " · " + binderyPercentLabel(suggestion.fraction)
							),
							selectedIndex = if (startFromOtherEdition) 1 else 0,
							onSelect = { index -> startFromOtherEdition = index == 1 },
							modifier = Modifier.fillMaxWidth()
						)
					}
				}
				// Prepared page images (and so the cache type) exist only for reflowable books, not PDFs.
				if (row.format.supportsReaderEngineCapability(ReaderEngineCapability.PageCurl)) {
				BinderyReaderOpenLine(stringResource(Res.string.label_reader_open_cache_type)) {
					Row(
						horizontalArrangement = Arrangement.spacedBy(12.dp),
						verticalAlignment = Alignment.CenterVertically
					) {
						BinderyReaderOpenSegments(
							options = listOf(
								stringResource(Res.string.action_reader_cache_this_chapter),
								stringResource(Res.string.action_reader_cache_whole_book)
							),
							selectedIndex = if (cacheScope == ReaderPageCacheScope.FullBook) 1 else 0,
							onSelect = { index ->
								val scope = if (index == 1) ReaderPageCacheScope.FullBook else ReaderPageCacheScope.PerChapter
								cacheScope = scope
								preferenceManager.setReaderPageCacheScopeForBook(bookId, scope)
							}
						)
						BinderyReaderOpenCoverageLabel(coverage = coverage)
					}
				}
				}
				illustrations?.takeUnless { info -> info.isEmpty }?.let { info ->
					BinderyReaderOpenLine(stringResource(Res.string.label_reader_open_illustrations)) {
						BinderyReaderOpenIllustrations(
							info = info,
							busy = illustrationsBusy,
							failed = illustrationsFailed,
							onRequest = { path -> changeIllustrationsRequest(path, withdraw = false) },
							onWithdraw = { path -> changeIllustrationsRequest(path, withdraw = true) }
						)
					}
				}
			}
			Button(
				onClick = { destination?.let(::open) },
				enabled = destination != null,
				modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
				contentPadding = ButtonDefaults.ButtonWithIconContentPadding
			) {
				if (audiobook) {
					Icon(
						painter = painterResource(Res.drawable.ic_whispersync),
						contentDescription = null,
						tint = Color.Unspecified,
						modifier = Modifier.size(22.dp)
					)
				} else {
					Icon(Icons.Outlined.Book, contentDescription = null, modifier = Modifier.size(22.dp))
				}
				Text(
					text = stringResource(
						if (audiobook) Res.string.action_reader_open_read_and_listen else Res.string.action_reader_open_read
					),
					style = MaterialTheme.typography.titleMedium,
					modifier = Modifier.padding(start = 10.dp)
				)
			}
		}
	}
}

@Composable
private fun BinderyReaderOpenHeader(
	bookTitle: String,
	coverImageUrl: String?,
	row: BinderyBookVersionRow,
	ownFraction: Double?
) {
	val preferenceManager = koinInject<PreferenceManager>()
	Row(
		horizontalArrangement = Arrangement.spacedBy(18.dp),
		verticalAlignment = Alignment.CenterVertically
	) {
		CoverArt(
			coverArtId = null,
			imageUrl = coverImageUrl,
			imageRequestHeaders = binderyApiKeyHeaders(preferenceManager.binderyApiKey),
			contentDescription = bookTitle,
			fallbackKind = "Book",
			modifier = Modifier.width(72.dp).aspectRatio(2f / 3f),
			square = false,
			contentScale = ContentScale.Fit
		)
		Column(
			modifier = Modifier.weight(1f),
			verticalArrangement = Arrangement.spacedBy(4.dp)
		) {
			Text(
				text = bookTitle,
				style = MaterialTheme.typography.titleLarge,
				fontWeight = FontWeight.SemiBold,
				maxLines = 2,
				overflow = TextOverflow.Ellipsis
			)
			Text(
				text = listOfNotNull(
					row.title.trim().takeIf { it.isNotEmpty() },
					row.language?.let(::binderyLanguageFlagLabel)
				).joinToString(" · "),
				style = MaterialTheme.typography.bodyMedium,
				color = MaterialTheme.colorScheme.onSurfaceVariant,
				maxLines = 1,
				overflow = TextOverflow.Ellipsis
			)
			Row(
				horizontalArrangement = Arrangement.spacedBy(10.dp),
				verticalAlignment = Alignment.CenterVertically,
				modifier = Modifier.padding(top = 6.dp)
			) {
				LinearProgressIndicator(
					progress = { (ownFraction ?: 0.0).toFloat() },
					modifier = Modifier.weight(1f),
					drawStopIndicator = {}
				)
				Text(
					text = ownFraction?.let { fraction ->
						stringResource(Res.string.info_reader_open_read_fraction, binderyPercentLabel(fraction))
					} ?: stringResource(Res.string.info_reader_open_not_started),
					style = MaterialTheme.typography.labelMedium,
					color = MaterialTheme.colorScheme.onSurfaceVariant
				)
			}
		}
	}
}

/** "Label:  [choice]" on one line. */
@Composable
private fun BinderyReaderOpenLine(
	label: String,
	content: @Composable () -> Unit
) {
	Row(verticalAlignment = Alignment.CenterVertically) {
		Text(
			text = "$label:",
			style = MaterialTheme.typography.bodyLarge,
			color = MaterialTheme.colorScheme.onSurfaceVariant,
			modifier = Modifier.width(140.dp)
		)
		Box(modifier = Modifier.weight(1f)) { content() }
	}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BinderyReaderOpenSegments(
	options: List<String>,
	selectedIndex: Int,
	onSelect: (Int) -> Unit,
	modifier: Modifier = Modifier
) {
	SingleChoiceSegmentedButtonRow(modifier = modifier) {
		options.forEachIndexed { index, label ->
			SegmentedButton(
				shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
				onClick = { onSelect(index) },
				selected = index == selectedIndex,
				label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
			)
		}
	}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BinderyReaderOpenChips(
	labels: List<String>,
	selectedIndex: Int,
	onSelect: (Int) -> Unit
) {
	FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
		labels.forEachIndexed { index, label ->
			FilterChip(
				selected = index == selectedIndex,
				onClick = { onSelect(index) },
				label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
			)
		}
	}
}

/** "Ready", "Not illustrated · Requested", with Request or Withdraw when Bindery allows it. */
@Composable
private fun BinderyReaderOpenIllustrations(
	info: BinderyIllustrationsInfo,
	busy: Boolean,
	failed: Boolean,
	onRequest: (String) -> Unit,
	onWithdraw: (String) -> Unit
) {
	val status = stringResource(
		when (info.status) {
			BinderyIllustrationsStatus.Ready -> Res.string.info_illustrations_ready
			BinderyIllustrationsStatus.Partial -> Res.string.info_illustrations_partial
			BinderyIllustrationsStatus.Failed -> Res.string.info_illustrations_failed
			null -> Res.string.info_illustrations_none
		}
	)
	// Done and cancelled requests are history; the status already says what came of them.
	val request = when (info.requestState) {
		BinderyIllustrationsRequestState.Requested -> stringResource(Res.string.info_illustrations_requested)
		BinderyIllustrationsRequestState.InProgress -> stringResource(Res.string.info_illustrations_in_progress)
		BinderyIllustrationsRequestState.Declined -> stringResource(Res.string.info_illustrations_declined)
		else -> null
	}
	Column {
		Row(verticalAlignment = Alignment.CenterVertically) {
			Text(
				text = listOfNotNull(status, request).joinToString(" · "),
				style = MaterialTheme.typography.bodyMedium,
				color = if (info.status == BinderyIllustrationsStatus.Ready) {
					MaterialTheme.colorScheme.tertiary
				} else {
					MaterialTheme.colorScheme.onSurfaceVariant
				},
				modifier = Modifier.weight(1f, fill = false)
			)
			info.withdrawPath?.let { path ->
				TextButton(onClick = { onWithdraw(path) }, enabled = !busy) {
					Text(stringResource(Res.string.action_illustrations_withdraw))
				}
			} ?: info.requestPath?.let { path ->
				TextButton(onClick = { onRequest(path) }, enabled = !busy) {
					Text(stringResource(Res.string.action_illustrations_request))
				}
			}
		}
		if (failed) {
			Text(
				text = stringResource(Res.string.info_illustrations_request_failed),
				style = MaterialTheme.typography.bodySmall,
				color = MaterialTheme.colorScheme.error
			)
		}
	}
}

@Composable
private fun BinderyReaderOpenCoverageLabel(coverage: ReaderPageCacheCoverage?) {
	// The raster cache itself is the authority: the "prepared" preference outlives evicted pages.
	val fullyPrepared = coverage != null && coverage.totalPages > 0 && coverage.cachedPages >= coverage.totalPages
	val label = when {
		fullyPrepared -> stringResource(Res.string.info_reader_cache_coverage_ready)
		coverage == null -> null
		coverage.cachedPages == 0 -> stringResource(Res.string.info_reader_cache_coverage_none)
		coverage.totalPages > 0 -> stringResource(Res.string.info_reader_cache_coverage, "${coverage.percent}%")
		else -> stringResource(Res.string.info_reader_cache_coverage_unknown, coverage.cachedPages.toString())
	} ?: return
	Text(
		text = label,
		style = MaterialTheme.typography.bodySmall,
		color = if (fullyPrepared) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
	)
}

private fun binderyPercentLabel(fraction: Double): String = "${(fraction * 100.0).roundToInt()}%"
