package paige.navic.ui.screens.reader

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import paige.navic.reader.*

@Composable
internal fun KomikkuReadingSettingsPage(
	settings: ReaderSettings,
	settingsScope: ReaderSettingsScope,
	hasBookSettings: Boolean,
	onSettingsChange: (ReaderSettings) -> Unit,
	onSettingsScopeChange: (ReaderSettingsScope) -> Unit,
	onResetBookSettings: () -> Unit,
	pageCurlSupported: Boolean = true,
	paperOverride: ReaderPaperOverride? = null,
	paperAutomatic: ReaderPaperChoice? = null,
	onPaperOverrideChange: (ReaderPaperOverride) -> Unit = {}
) {
	KomikkuSettingsDialogPage(title = "For this book") {
		SettingsSelectableChipRow(
			title = "Scope",
			options = ReaderSupportedSettingsScopes.map { scope ->
				scope.name to readerSettingsScopeLabel(scope)
			},
			selectedValue = settingsScope.name,
			onSelect = { scopeName ->
				ReaderSettingsScope.entries
					.firstOrNull { scope -> scope.name == scopeName }
					?.let(onSettingsScopeChange)
			}
		)
		if (hasBookSettings) {
			TextButton(onClick = onResetBookSettings) {
				Text("Reset book")
			}
		}
		KomikkuSettingsReadingModeRow(
			settings = settings,
			onSelect = { option ->
				onSettingsChange(
					settings.copy(
						flowMode = option.flowMode,
						paged = option.paged,
						direction = option.direction
					)
				)
			}
		)
		SettingsSelectableChipRow(
			title = "Direction",
			options = ReaderSupportedDirections.map { direction ->
				direction to readerDirectionShortLabel(direction)
			},
			selectedValue = normalizedReaderDirection(settings.direction),
			onSelect = { direction -> onSettingsChange(settings.copy(direction = direction)) }
		)
		SettingsSelectableChipRow(
			title = "Progress rail",
			options = ReaderSupportedNavBarTypes.map { navBarType ->
				navBarType to readerNavBarTypeShortLabel(navBarType)
			},
			selectedValue = normalizedReaderNavBarType(settings.navBarType),
			onSelect = { navBarType -> onSettingsChange(settings.copy(navBarType = navBarType)) }
		)
		// Darkaxt/Navic#79: None = instant pages, Basic = page curl, Moderate = curl + living plates.
		// PDFs turn pages instantly, so these rows only apply to reflowable books.
		if (pageCurlSupported) {
		SettingsSelectableChipRow(
			title = "Animations",
			options = ReaderSupportedAnimationLevels.map { level ->
				level to readerAnimationLevelShortLabel(level)
			},
			selectedValue = readerEffectiveAnimationLevel(settings.dragAnimationMode, settings.animationLevel),
			onSelect = { level -> onSettingsChange(settings.withReaderAnimationLevel(level)) }
		)
		SettingsSelectableChipRow(
			title = "Page cache scope",
			options = ReaderPageCacheScope.entries.map { scope ->
				scope.persistedValue to readerPageCacheScopeShortLabel(scope.persistedValue)
			},
			selectedValue = normalizeReaderPageCacheScope(settings.pageCacheScope).persistedValue,
			onSelect = { scope -> onSettingsChange(settings.copy(pageCacheScope = scope)) }
		)
		SettingsSelectableChipRow(
			title = "Page cache layouts",
			options = ReaderPageCacheLayouts.entries.map { layouts ->
				layouts.persistedValue to readerPageCacheLayoutsShortLabel(layouts.persistedValue)
			},
			selectedValue = normalizeReaderPageCacheLayouts(settings.pageCacheLayouts).persistedValue,
			onSelect = { layouts -> onSettingsChange(settings.copy(pageCacheLayouts = layouts)) }
		)
		}
		SettingsSelectableChipRow(
			title = "Tap zones",
			options = KomikkuTapZoneOptions,
			selectedValue = normalizedReaderTapZone(settings.tapZone),
			onSelect = { tapZone -> onSettingsChange(settings.copy(tapZone = tapZone)) }
		)
		if (normalizedReaderTapZone(settings.tapZone) != ReaderTapZoneDisabled) {
			SettingsSelectableChipRow(
				title = "Tapping inversion",
				options = KomikkuTapZoneInvertOptions,
				selectedValue = normalizedReaderTapZoneInvertMode(settings.tapZoneInvertMode),
				onSelect = { tapZoneInvertMode ->
					onSettingsChange(settings.copy(tapZoneInvertMode = tapZoneInvertMode))
				}
			)
		}
		CheckboxItem(
			label = "Smaller tap zones",
			checked = settings.smallerTapZone == true,
			onClick = {
				onSettingsChange(settings.copy(smallerTapZone = settings.smallerTapZone != true))
			}
		)
		if (paperOverride != null) {
			KomikkuPaperSettingsSection(paperOverride, paperAutomatic, onPaperOverrideChange)
		}
	}
}

private const val ReaderHighlightMatchPaperValue = "paper"
private const val ReaderPaperAutomaticValue = "auto"
private const val ReaderPaperChosenValue = "chosen"

/** Paper for this book only (independent of the settings scope): stock by period, effects by genre. */
@Composable
private fun KomikkuPaperSettingsSection(
	override: ReaderPaperOverride,
	automatic: ReaderPaperChoice?,
	onChange: (ReaderPaperOverride) -> Unit
) {
	// Automatic shows what the book's plan picks (modern and no effects without a plan).
	val automaticChoice = automatic ?: ReaderPaperChoice(ReaderPaperDefaultStock, emptyList())
	val automaticEffects = automaticChoice.effects.joinToString(", ", transform = ::readerPaperLabel).ifEmpty { "none" }
	SettingsSelectableChipRow(
		title = "Paper",
		options = listOf(ReaderPaperAutomaticValue to "Automatic (${readerPaperLabel(automaticChoice.stock)})") +
			ReaderPaperStocks.map { stock -> stock to readerPaperLabel(stock) },
		selectedValue = override.stock ?: ReaderPaperAutomaticValue,
		onSelect = { stock ->
			onChange(override.copy(stock = stock.takeUnless { it == ReaderPaperAutomaticValue }))
		}
	)
	SettingsSelectableChipRow(
		title = "Paper effects",
		options = listOf(ReaderPaperAutomaticValue to "Automatic ($automaticEffects)", ReaderPaperChosenValue to "Choose"),
		selectedValue = if (override.effects == null) ReaderPaperAutomaticValue else ReaderPaperChosenValue,
		onSelect = { mode ->
			onChange(
				override.copy(
					effects = if (mode == ReaderPaperAutomaticValue) null else override.effects ?: emptyList()
				)
			)
		}
	)
	if (override.effects != null) {
		ReaderPaperEffects.forEach { effect ->
			CheckboxItem(
				label = readerPaperLabel(effect),
				checked = effect in override.effects,
				onClick = {
					val next = if (effect in override.effects) override.effects - effect else override.effects + effect
					onChange(override.copy(effects = next))
				}
			)
		}
	}
}

private fun readerPaperLabel(value: String): String = value.replaceFirstChar { it.uppercase() }

@Composable
internal fun KomikkuListeningSettingsPage(
	listeningSettings: ReaderListeningSettings,
	whispersyncCapable: Boolean,
	onListeningSettingsChange: (ReaderListeningSettings) -> Unit,
	onWhispersyncPlaybackCommand: (ReaderReadaloudPlaybackCommand) -> Unit
) {
	KomikkuSettingsDialogPage(title = "Listening mode") {
		// Built-in narration has the marks and the page boundary, not the audiobook sync controls.
		if (whispersyncCapable) {
			CheckboxItem(
				label = "Whispersync",
				checked = listeningSettings.listeningEnabled,
				onClick = {
					val nextEnabled = !listeningSettings.listeningEnabled
					onListeningSettingsChange(listeningSettings.copy(listeningEnabled = nextEnabled))
					onWhispersyncPlaybackCommand(
						if (nextEnabled) ReaderReadaloudPlaybackCommand.Play
						else ReaderReadaloudPlaybackCommand.StopAndReset
					)
				}
			)
			SettingsSelectableChipRow(
				title = "Playback speed",
				options = ReaderWhispersyncSpeedOptions.map { speed ->
					speed.toString() to readerReadaloudPlaybackSpeedLabel(speed)
				},
				selectedValue = listeningSettings.playbackSpeed.toString(),
				onSelect = { selected ->
					val speed = selected.toFloatOrNull() ?: return@SettingsSelectableChipRow
					onListeningSettingsChange(listeningSettings.copy(playbackSpeed = speed))
					onWhispersyncPlaybackCommand(ReaderReadaloudPlaybackCommand.SetSpeed(speed))
				}
			)
			SliderItem(
				label = "Whispersync lead",
				value = normalizedReaderWhispersyncHighlightLeadMs(listeningSettings.highlightLeadMs),
				valueRange = MinReaderWhispersyncHighlightLeadMs..MaxReaderWhispersyncHighlightLeadMs,
				steps = 5,
				valueString = readerMillisecondsAsSecondsString(
					normalizedReaderWhispersyncHighlightLeadMs(listeningSettings.highlightLeadMs)
				),
				onChange = { highlightLeadMs ->
					onListeningSettingsChange(listeningSettings.copy(highlightLeadMs = highlightLeadMs))
				}
			)
		}
		SettingsSelectableChipRow(
			title = "Highlight color",
			options = listOf(ReaderHighlightMatchPaperValue to "Match paper") +
				ReaderWhispersyncHighlightColorOptions.map { option ->
					option.argb.toString() to option.label
				},
			selectedValue = if (listeningSettings.highlightMatchPaper) {
				ReaderHighlightMatchPaperValue
			} else {
				listeningSettings.highlightColorArgb.toString()
			},
			onSelect = { selected ->
				if (selected == ReaderHighlightMatchPaperValue) {
					onListeningSettingsChange(listeningSettings.copy(highlightMatchPaper = true))
				} else {
					selected.toIntOrNull()?.let { color ->
						onListeningSettingsChange(
							listeningSettings.copy(highlightColorArgb = color, highlightMatchPaper = false)
						)
					}
				}
			}
		)
		SettingsSelectableChipRow(
			title = "Highlight loading",
			options = listOf(
				ReaderWhispersyncHighlightLoading.CurrentCue.value to "Current cue",
				ReaderWhispersyncHighlightLoading.PersistentPlayedText.value to "Persistent played text"
			),
			selectedValue = listeningSettings.highlightLoading.value,
			onSelect = { loading ->
				ReaderWhispersyncHighlightLoading.entries
					.firstOrNull { it.value == loading }
					?.let { onListeningSettingsChange(listeningSettings.copy(highlightLoading = it)) }
			}
		)
		SettingsSelectableChipRow(
			title = "Highlight style",
			options = listOf(
				ReaderWhispersyncHighlightStyle.Selection.value to "Selection",
				ReaderWhispersyncHighlightStyle.Marker.value to "Marker"
			),
			selectedValue = listeningSettings.highlightStyle.value,
			onSelect = { style ->
				ReaderWhispersyncHighlightStyle.entries
					.firstOrNull { it.value == style }
					?.let { onListeningSettingsChange(listeningSettings.copy(highlightStyle = it)) }
			}
		)
		SettingsSelectableChipRow(
			title = "Page boundary",
			options = listOf(
				ReaderWhispersyncPageBoundaryBehavior.PauseAtVisiblePageEnd.value to "Pause at page end",
				ReaderWhispersyncPageBoundaryBehavior.TurnPageAutomatically.value to "Turn page"
			),
			selectedValue = listeningSettings.pageBoundaryBehavior.value,
			onSelect = { behavior ->
				ReaderWhispersyncPageBoundaryBehavior.entries
					.firstOrNull { it.value == behavior }
					?.let { onListeningSettingsChange(listeningSettings.copy(pageBoundaryBehavior = it)) }
			}
		)
		if (whispersyncCapable) {
			SettingsSelectableChipRow(
				title = "Long press",
				options = listOf("seek-audio-to-text" to "Seek audio to text"),
				selectedValue = listeningSettings.longPressBehavior.value,
				onSelect = {}
			)
		}
	}
}
