package paige.navic.ui.screens.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import navic.composeapp.generated.resources.Res
import navic.composeapp.generated.resources.action_next_chapter
import navic.composeapp.generated.resources.action_previous_chapter
import org.jetbrains.compose.resources.stringResource
import paige.navic.icons.Icons
import paige.navic.icons.outlined.SkipNext
import paige.navic.icons.outlined.SkipPrevious

@Composable
internal fun KomikkuChapterNavigator(
	isRtl: Boolean,
	isVerticalSlider: Boolean,
	onNextChapter: () -> Unit,
	enabledNext: Boolean,
	onPreviousChapter: () -> Unit,
	enabledPrevious: Boolean,
	currentPage: Int,
	currentPageText: String,
	totalPages: Int,
	onPageIndexChange: (Int) -> Unit,
	modifier: Modifier = Modifier
) {
	if (isVerticalSlider) {
		KomikkuChapterNavigatorVertical(
			onNextChapter = onNextChapter,
			enabledNext = enabledNext,
			onPreviousChapter = onPreviousChapter,
			enabledPrevious = enabledPrevious,
			currentPage = currentPage,
			currentPageText = currentPageText,
			totalPages = totalPages,
			onPageIndexChange = onPageIndexChange,
			modifier = modifier
		)
		return
	}

	val isTabletUi = komikkuReaderIsTabletUi()
	val horizontalPadding = if (isTabletUi) 24.dp else 8.dp
	val backgroundColor = MaterialTheme.colorScheme
		.surfaceColorAtElevation(3.dp)
		.copy(alpha = if (isSystemInDarkTheme()) 0.9f else 0.95f)
	// Frosted menu: the buttons' fill is the frosted surface behind them.
	val buttonFill = if (readerMenuIsFrosted()) Color.Transparent else backgroundColor
	val buttonSurface = Modifier.readerMenuGlass(CircleShape, backgroundColor)
	val buttonColor = IconButtonDefaults.filledIconButtonColors(
		containerColor = buttonFill,
		disabledContainerColor = buttonFill,
		contentColor = if (readerMenuIsFrosted()) ReaderFrostedMenuLook.Ink else MaterialTheme.colorScheme.primary
	)
	val textColor = MaterialTheme.colorScheme.onSurface
	val layoutDirection = if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr

	CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
		Row(
			modifier = modifier
				.fillMaxWidth()
				.padding(horizontal = horizontalPadding),
			// The glass pieces stand apart, as in the lab: the slider never touches the buttons.
			horizontalArrangement = Arrangement.spacedBy(ReaderChapterNavigatorGap),
			verticalAlignment = Alignment.CenterVertically
		) {
			FilledIconButton(
				enabled = if (isRtl) enabledNext else enabledPrevious,
				onClick = if (isRtl) onNextChapter else onPreviousChapter,
				colors = buttonColor,
				modifier = buttonSurface
			) {
				Icon(
					Icons.Outlined.SkipPrevious,
					contentDescription = stringResource(
						if (isRtl) Res.string.action_next_chapter else Res.string.action_previous_chapter
					)
				)
			}

			if (readerShouldShowChapterProgressSlider(totalPages)) {
				CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
					Row(
						modifier = Modifier
							.weight(1f)
							.readerMenuGlass(RoundedCornerShape(24.dp), backgroundColor)
							.padding(horizontal = 16.dp),
						verticalAlignment = Alignment.CenterVertically
					) {
						var previewPage by remember { mutableStateOf<Int?>(null) }
						Box(contentAlignment = Alignment.CenterEnd) {
							Text(
								text = previewPage?.toString() ?: currentPageText,
								color = textColor
							)
							Text(text = totalPages.toString(), color = Color.Transparent)
						}
						val haptic = LocalHapticFeedback.current
						val interactionSource = remember { MutableInteractionSource() }
						val sliderDragged by interactionSource.collectIsDraggedAsState()
						LaunchedEffect(previewPage ?: currentPage) {
							if (sliderDragged) {
								haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
							}
						}
						KomikkuChapterProgressSlider(
							modifier = Modifier
								.weight(1f)
								.padding(horizontal = 8.dp)
								.semantics(mergeDescendants = true) {
									contentDescription = "Chapter page slider"
								},
							value = currentPage,
							valueRange = 1..totalPages,
							onValueChange = { page ->
								if (page != currentPage) {
									onPageIndexChange(page - 1)
								}
							},
							onPreviewChange = { previewPage = it },
							interactionSource = interactionSource
						)
						Text(
							text = totalPages.toString(),
							color = textColor
						)
					}
				}
			} else {
				Spacer(Modifier.weight(1f))
			}

			FilledIconButton(
				enabled = if (isRtl) enabledPrevious else enabledNext,
				onClick = if (isRtl) onPreviousChapter else onNextChapter,
				colors = buttonColor,
				modifier = buttonSurface
			) {
				Icon(
					Icons.Outlined.SkipNext,
					contentDescription = stringResource(
						if (isRtl) Res.string.action_previous_chapter else Res.string.action_next_chapter
					)
				)
			}
		}
	}
}

internal fun readerShouldShowChapterProgressSlider(totalPages: Int): Boolean = totalPages > 1

/** The space between the chapter buttons and the page slider. */
internal val ReaderChapterNavigatorGap = 8.dp

@Composable
private fun KomikkuChapterProgressSlider(
	value: Int,
	valueRange: IntProgression,
	onValueChange: (Int) -> Unit,
	modifier: Modifier = Modifier,
	enabled: Boolean = true,
	onPreviewChange: (Int?) -> Unit = {},
	interactionSource: MutableInteractionSource = remember { MutableInteractionSource() }
) {
	// A book jump takes seconds to land. Seeking on every drag step queued a stream of jumps that
	// landed late and out of order while the thumb followed them, so follow the finger and jump once.
	var dragValue by remember { mutableStateOf<Int?>(null) }
	// The thumb and label stay on the chosen page until the jump lands, instead of springing back.
	LaunchedEffect(value) {
		dragValue = null
		onPreviewChange(null)
	}
	KomikkuIntegerSlider(
		value = dragValue ?: value,
		onValueChange = { page ->
			dragValue = page
			onPreviewChange(page)
		},
		onValueChangeFinished = {
			val target = dragValue
			if (target == null || target == value) {
				dragValue = null
				onPreviewChange(null)
			} else {
				onValueChange(target)
			}
		},
		modifier = modifier,
		enabled = enabled,
		valueRange = valueRange,
		steps = (valueRange.last - valueRange.first - 1).coerceAtLeast(0),
		colors = readerMenuSliderColors(),
		interactionSource = interactionSource
	)
}

@Composable
private fun KomikkuChapterNavigatorVertical(
	onNextChapter: () -> Unit,
	enabledNext: Boolean,
	onPreviousChapter: () -> Unit,
	enabledPrevious: Boolean,
	currentPage: Int,
	currentPageText: String,
	totalPages: Int,
	onPageIndexChange: (Int) -> Unit,
	modifier: Modifier = Modifier
) {
	val isTabletUi = komikkuReaderIsTabletUi()
	val verticalPadding = if (isTabletUi) 24.dp else 8.dp
	val backgroundColor = MaterialTheme.colorScheme
		.surfaceColorAtElevation(3.dp)
		.copy(alpha = if (isSystemInDarkTheme()) 0.9f else 0.95f)
	// Frosted menu: the buttons' fill is the frosted surface behind them.
	val buttonFill = if (readerMenuIsFrosted()) Color.Transparent else backgroundColor
	val buttonSurface = Modifier.readerMenuGlass(CircleShape, backgroundColor)
	val buttonColor = IconButtonDefaults.filledIconButtonColors(
		containerColor = buttonFill,
		disabledContainerColor = buttonFill,
		contentColor = if (readerMenuIsFrosted()) ReaderFrostedMenuLook.Ink else MaterialTheme.colorScheme.primary
	)
	val textColor = MaterialTheme.colorScheme.onSurface

	Column(
		modifier = modifier
			.fillMaxHeight()
			.padding(vertical = verticalPadding, horizontal = 8.dp),
		verticalArrangement = Arrangement.spacedBy(ReaderChapterNavigatorGap),
		horizontalAlignment = Alignment.CenterHorizontally
	) {
		FilledIconButton(
			enabled = enabledPrevious,
			onClick = onPreviousChapter,
			colors = buttonColor,
			modifier = buttonSurface
		) {
			Icon(
				Icons.Outlined.SkipPrevious,
				contentDescription = stringResource(Res.string.action_previous_chapter),
				modifier = Modifier.rotate(90f)
			)
		}

		if (readerShouldShowChapterProgressSlider(totalPages)) {
			Column(
				modifier = Modifier
					.weight(1f)
					.readerMenuGlass(RoundedCornerShape(24.dp), backgroundColor)
					.padding(vertical = 16.dp),
				horizontalAlignment = Alignment.CenterHorizontally
			) {
				var previewPage by remember { mutableStateOf<Int?>(null) }
				Text(
					text = previewPage?.toString() ?: currentPageText,
					color = textColor
				)
				KomikkuVerticalChapterProgressRail(
					modifier = Modifier
						.semantics(mergeDescendants = true) {
							contentDescription = "Chapter page slider"
						},
					currentPage = currentPage,
					totalPages = totalPages,
					onPageChange = { page -> onPageIndexChange(page - 1) },
					onPreviewChange = { previewPage = it }
				)
				Text(
					text = totalPages.toString(),
					color = textColor
				)
			}
		} else {
			Spacer(Modifier.weight(1f))
		}

		FilledIconButton(
			enabled = enabledNext,
			onClick = onNextChapter,
			colors = buttonColor,
			modifier = buttonSurface
		) {
			Icon(
				Icons.Outlined.SkipNext,
				contentDescription = stringResource(Res.string.action_next_chapter),
				modifier = Modifier.rotate(90f)
			)
		}
	}
}

@Composable
private fun ColumnScope.KomikkuVerticalChapterProgressRail(
	currentPage: Int,
	totalPages: Int,
	onPageChange: (Int) -> Unit,
	onPreviewChange: (Int?) -> Unit,
	modifier: Modifier = Modifier
) {
	val haptic = LocalHapticFeedback.current
	val pageCount = totalPages.coerceAtLeast(1)
	val currentValue = currentPage.coerceIn(1, pageCount)
	val interactionSource = remember { MutableInteractionSource() }
	val sliderDragged by interactionSource.collectIsDraggedAsState()
	var railPreview by remember { mutableStateOf<Int?>(null) }

	LaunchedEffect(railPreview ?: currentValue) {
		if (sliderDragged) {
			haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
		}
	}

	KomikkuChapterProgressSlider(
		modifier = modifier
			.padding(vertical = 8.dp)
			.graphicsLayer {
				rotationZ = 90f
				transformOrigin = TransformOrigin(0f, 0f)
			}
			.layout { measurable, constraints ->
				val placeable = measurable.measure(
					Constraints(
						minWidth = constraints.minHeight,
						maxWidth = constraints.maxHeight,
						minHeight = constraints.minWidth,
						maxHeight = constraints.maxWidth
					)
				)
				layout(placeable.height, placeable.width) {
					placeable.place(0, -placeable.height)
				}
			}
			.weight(1f),
		value = currentValue,
		valueRange = 1..pageCount,
		onValueChange = { page ->
			if (page != currentValue) {
				onPageChange(page)
			}
		},
		onPreviewChange = { page ->
			railPreview = page
			onPreviewChange(page)
		},
		interactionSource = interactionSource
	)
}
