package paige.navic.reader

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import paige.navic.domain.manager.PreferenceManager
import kotlin.math.roundToInt

private val ReaderPreferenceSettingsJson = Json {
	ignoreUnknownKeys = true
	isLenient = true
}

fun PreferenceManager.readerDefaultSettings(): ReaderSettings {
	val paragraphSpacingPercent = when {
		readerParagraphSpacingPercent == LegacyReaderParagraphSpacingPercent &&
			(!readerParagraphSpacingDefaultMigrated || !readerParagraphSpacingReadableDefaultMigrated) -> {
			readerParagraphSpacingPercent = DefaultReaderParagraphSpacingPercent
			readerParagraphSpacingDefaultMigrated = true
			readerParagraphSpacingReadableDefaultMigrated = true
			DefaultReaderParagraphSpacingPercent
		}
		else -> {
			if (!readerParagraphSpacingDefaultMigrated) readerParagraphSpacingDefaultMigrated = true
			if (!readerParagraphSpacingReadableDefaultMigrated) readerParagraphSpacingReadableDefaultMigrated = true
			readerParagraphSpacingPercent
		}
	}
	val dragAnimationMode = normalizedReaderDragAnimationMode(readerDragAnimationMode)
	if (readerDragAnimationMode != dragAnimationMode) {
		readerDragAnimationMode = dragAnimationMode
	}
	// The old 50% default blurred text during the curl; the paper/text split made full
	// resolution pages light enough, so the old default moves to 100% once.
	if (!readerPageBitmapQualityNativeDefaultMigrated) {
		if (readerPageBitmapQuality == ReaderPageBitmapQuality.Balanced.persistedValue) {
			readerPageBitmapQuality = ReaderPageBitmapQuality.Native.persistedValue
		}
		readerPageBitmapQualityNativeDefaultMigrated = true
	}
	val pageBitmapQuality = normalizeReaderPageBitmapQuality(readerPageBitmapQuality).persistedValue
	if (readerPageBitmapQuality != pageBitmapQuality) {
		readerPageBitmapQuality = pageBitmapQuality
	}
	val pageCacheScope = normalizeReaderPageCacheScope(readerPageCacheScope).persistedValue
	if (readerPageCacheScope != pageCacheScope) {
		readerPageCacheScope = pageCacheScope
	}
	val pageCacheLayouts = normalizeReaderPageCacheLayouts(readerPageCacheLayouts).persistedValue
	if (readerPageCacheLayouts != pageCacheLayouts) {
		readerPageCacheLayouts = pageCacheLayouts
	}

	return normalizedReaderSettings(
		fontFamily = readerFontFamily,
		fontSource = readerFontSource,
		customFontFamily = readerCustomFontFamily,
		customFontUrl = readerCustomFontUrl,
		fontSizePercent = readerFontSizePercent,
		lineHeightPercent = readerLineHeightPercent,
		paragraphSpacingPercent = paragraphSpacingPercent,
		marginPercent = readerMarginPercent,
		fontWeight = readerFontWeight.toDouble(),
		letterSpacing = readerLetterSpacing.toDouble(),
		wordSpacing = readerWordSpacing.toDouble(),
		sideMargin = readerSideMargin.toDouble(),
		topMargin = readerTopMargin.toDouble(),
		bottomMargin = readerBottomMargin.toDouble(),
		indent = readerTextIndent.toDouble(),
		headingFontSize = readerHeadingFontSize.toDouble(),
		maxColumnCount = readerMaxColumnCount,
		columnThreshold = readerColumnThreshold.toDouble(),
		dimOverlayPercent = readerDimOverlayPercent,
		colorFilterEnabled = readerColorFilterEnabled,
		colorFilterArgb = readerColorFilterArgb,
		colorFilterMode = readerColorFilterMode,
		grayscaleEnabled = readerGrayscaleEnabled,
		invertedColors = readerInvertedColors,
		orientation = readerOrientation,
		direction = readerDirection,
		paperTextureEnabled = readerPaperTextureEnabled,
		pageEdgesEnabled = readerPageEdgesEnabled,
		pageNumberStyle = readerPageNumberStyle,
		pageNumberTotal = readerPageNumberTotal,
		pageNumberPosition = readerPageNumberPosition,
		paperStainsEnabled = readerPaperStainsEnabled,
		illustrationsEnabled = readerIllustrationsEnabled,
		animationLevel = readerAnimationLevel,
		coverBackdropEnabled = readerCoverBackdropEnabled,
		navBarType = readerNavBarType,
		dragAnimationMode = dragAnimationMode,
		pageBitmapQuality = pageBitmapQuality,
		pageCacheScope = pageCacheScope,
		pageCacheLayouts = pageCacheLayouts,
		flowMode = readerFlowMode,
		paged = readerPaged,
		tapZone = readerTapZone,
		tapZoneInvertMode = readerTapZoneInvertMode,
		smallerTapZone = readerSmallerTapZone,
		showTapZones = readerShowTapZones,
		pdfFitMode = readerPdfFitMode,
		pdfCropBorders = readerPdfCropBorders,
		pdfPageGapPercent = readerPdfPageGapPercent,
		publisherStyles = readerPublisherStylesEnabled,
		fullscreen = readerFullscreen,
		keepScreenOn = readerKeepScreenOn,
		readaloudSyncEnabled = readerReadaloudSyncEnabled,
		whispersyncHighlightLeadMs = readerWhispersyncHighlightLeadMs,
		volumeKeyPageTurns = readerVolumeKeyPageTurns,
		webContentsDebuggingEnabled = readerWebContentsDebuggingEnabled
	)
}

fun PreferenceManager.setReaderDefaultSettings(settings: ReaderSettings) {
	val normalized = settings.normalizedReaderSettings()
	readerFontFamily = normalized.fontFamily ?: ReaderSansFontFamily
	readerFontSource = normalized.fontSource ?: ReaderFontSourceNavic
	readerCustomFontFamily = normalized.customFontFamily.orEmpty()
	readerCustomFontUrl = normalized.customFontUrl.orEmpty()
	readerFontSizePercent = normalized.fontSizePercent ?: DefaultReaderFontSizePercent
	readerLineHeightPercent = (((normalized.lineHeight ?: DefaultReaderLineHeight) * 100.0).roundToInt())
	readerParagraphSpacingPercent = normalized.paragraphSpacingPercent ?: DefaultReaderParagraphSpacingPercent
	readerParagraphSpacingDefaultMigrated = true
	readerParagraphSpacingReadableDefaultMigrated = true
	readerMarginPercent = normalized.marginPercent ?: 0
	readerFontWeight = (normalized.fontWeight ?: 400.0).toFloat()
	readerLetterSpacing = (normalized.letterSpacing ?: 0.0).toFloat()
	readerWordSpacing = (normalized.wordSpacing ?: 0.0).toFloat()
	readerSideMargin = (normalized.sideMargin ?: 6.0).toFloat()
	readerTopMargin = (normalized.topMargin ?: 90.0).toFloat()
	readerBottomMargin = (normalized.bottomMargin ?: 50.0).toFloat()
	readerTextIndent = (normalized.indent ?: 0.0).toFloat()
	readerHeadingFontSize = (normalized.headingFontSize ?: 1.0).toFloat()
	readerMaxColumnCount = normalized.maxColumnCount ?: 0
	readerColumnThreshold = (normalized.columnThreshold ?: 720.0).toFloat()
	readerDimOverlayPercent = normalized.dimOverlayPercent ?: 0
	readerColorFilterEnabled = normalized.colorFilterEnabled ?: false
	readerColorFilterArgb = normalized.colorFilterArgb ?: 0
	readerColorFilterMode = normalized.colorFilterMode ?: ReaderColorFilterModeSrcOver
	readerGrayscaleEnabled = normalized.grayscaleEnabled ?: false
	readerInvertedColors = normalized.invertedColors ?: false
	readerOrientation = normalized.orientation ?: ReaderOrientationDefault
	readerDirection = normalized.direction ?: ReaderDirectionDefault
	readerPaperTextureEnabled = normalized.paperTextureEnabled ?: true
	readerPageEdgesEnabled = normalized.pageEdgesEnabled ?: true
	readerPageNumberStyle = normalizedReaderPageNumberStyle(normalized.pageNumberStyle)
	readerPageNumberTotal = normalized.pageNumberTotal ?: true
	readerPageNumberPosition = normalizedReaderPageNumberPosition(normalized.pageNumberPosition)
	readerPaperStainsEnabled = normalized.paperStainsEnabled ?: true
	readerIllustrationsEnabled = normalized.illustrationsEnabled ?: true
	readerAnimationLevel = normalizedReaderAnimationLevel(normalized.animationLevel)
	readerCoverBackdropEnabled = normalized.coverBackdropEnabled ?: true
	readerNavBarType = normalized.navBarType ?: ReaderNavBarTypeVerticalRight
	readerDragAnimationMode = normalized.dragAnimationMode ?: ReaderDragAnimationNone
	readerPageBitmapQuality = normalizeReaderPageBitmapQuality(normalized.pageBitmapQuality).persistedValue
	readerPageCacheScope = normalizeReaderPageCacheScope(normalized.pageCacheScope).persistedValue
	readerPageCacheLayouts = normalizeReaderPageCacheLayouts(normalized.pageCacheLayouts).persistedValue
	readerFlowMode = normalized.flowMode ?: ReaderFlowPaged
	readerPaged = normalized.paged ?: true
	readerTapZone = normalized.tapZone ?: ReaderTapZoneDefault
	readerTapZoneInvertMode = normalized.tapZoneInvertMode ?: ReaderTapZoneInvertNone
	readerSmallerTapZone = normalized.smallerTapZone ?: false
	readerShowTapZones = normalized.showTapZones ?: false
	readerPdfFitMode = normalized.pdfFitMode ?: ReaderPdfFitWidth
	readerPdfCropBorders = normalized.pdfCropBorders ?: false
	readerPdfPageGapPercent = normalized.pdfPageGapPercent ?: 0
	readerPublisherStylesEnabled = normalized.publisherStyles ?: false
	readerFullscreen = normalized.fullscreen ?: true
	readerKeepScreenOn = normalized.keepScreenOn ?: false
	readerReadaloudSyncEnabled = normalized.readaloudSyncEnabled ?: true
	readerWhispersyncHighlightLeadMs = normalized.whispersyncHighlightLeadMs
		?: DefaultReaderWhispersyncHighlightLeadMs
	readerVolumeKeyPageTurns = normalized.volumeKeyPageTurns ?: false
	readerWebContentsDebuggingEnabled = normalized.webContentsDebuggingEnabled ?: false
}

fun PreferenceManager.readerBookSettings(bookId: String): ReaderSettings? {
	val key = readerBookSettingsKey(bookId) ?: return null
	return migratedReaderBookSettings()[key]
}

fun PreferenceManager.readerSettingsForBook(bookId: String): ReaderSettings {
	val defaults = readerDefaultSettings()
	val override = readerBookSettings(bookId) ?: return defaults
	return defaults.withReaderSettingsOverride(override).normalizedReaderSettings()
}

fun PreferenceManager.setReaderBookSettings(bookId: String, settings: ReaderSettings) {
	val key = readerBookSettingsKey(bookId) ?: return
	val nextSettings = migratedReaderBookSettings().toMutableMap()
	nextSettings[key] = settings.normalizedReaderOverrideSettings()
	readerBookSettingsJson = encodeReaderBookSettings(nextSettings)
}

fun PreferenceManager.clearReaderBookSettings(bookId: String) {
	val key = readerBookSettingsKey(bookId) ?: return
	val nextSettings = migratedReaderBookSettings().toMutableMap()
	nextSettings.remove(key)
	readerBookSettingsJson = encodeReaderBookSettings(nextSettings)
}

private fun readerBookSettingsKey(bookId: String): String? =
	bookId.trim().takeIf { it.isNotEmpty() }

private fun PreferenceManager.migratedReaderBookSettings(): Map<String, ReaderSettings> {
	val decoded = decodeReaderBookSettings(readerBookSettingsJson)
	val migrated = decoded.mapValues { (_, settings) ->
		val mode = settings.dragAnimationMode ?: return@mapValues settings
		settings.copy(dragAnimationMode = normalizedReaderDragAnimationMode(mode))
	}
	if (migrated != decoded) {
		readerBookSettingsJson = encodeReaderBookSettings(migrated)
	}
	return migrated
}

private fun ReaderSettings.withReaderSettingsOverride(override: ReaderSettings): ReaderSettings =
	copy(
		fontFamily = override.fontFamily ?: fontFamily,
		fontSource = override.fontSource ?: fontSource,
		customFontFamily = override.customFontFamily ?: customFontFamily,
		customFontUrl = override.customFontUrl ?: customFontUrl,
		fontSizePercent = override.fontSizePercent ?: fontSizePercent,
		lineHeight = override.lineHeight ?: lineHeight,
		paragraphSpacingPercent = override.paragraphSpacingPercent ?: paragraphSpacingPercent,
		marginPercent = override.marginPercent ?: marginPercent,
		fontWeight = override.fontWeight ?: fontWeight,
		letterSpacing = override.letterSpacing ?: letterSpacing,
		wordSpacing = override.wordSpacing ?: wordSpacing,
		sideMargin = override.sideMargin ?: sideMargin,
		topMargin = override.topMargin ?: topMargin,
		bottomMargin = override.bottomMargin ?: bottomMargin,
		indent = override.indent ?: indent,
		headingFontSize = override.headingFontSize ?: headingFontSize,
		maxColumnCount = override.maxColumnCount ?: maxColumnCount,
		columnThreshold = override.columnThreshold ?: columnThreshold,
		dimOverlayPercent = override.dimOverlayPercent ?: dimOverlayPercent,
		colorFilterEnabled = override.colorFilterEnabled ?: colorFilterEnabled,
		colorFilterArgb = override.colorFilterArgb ?: colorFilterArgb,
		colorFilterMode = override.colorFilterMode ?: colorFilterMode,
		grayscaleEnabled = override.grayscaleEnabled ?: grayscaleEnabled,
		invertedColors = override.invertedColors ?: invertedColors,
		orientation = override.orientation ?: orientation,
		direction = override.direction ?: direction,
		paperTextureEnabled = override.paperTextureEnabled ?: paperTextureEnabled,
		pageEdgesEnabled = override.pageEdgesEnabled ?: pageEdgesEnabled,
		pageNumberStyle = override.pageNumberStyle ?: pageNumberStyle,
		pageNumberTotal = override.pageNumberTotal ?: pageNumberTotal,
		pageNumberPosition = override.pageNumberPosition ?: pageNumberPosition,
		paperStainsEnabled = override.paperStainsEnabled ?: paperStainsEnabled,
		illustrationsEnabled = override.illustrationsEnabled ?: illustrationsEnabled,
		animationLevel = override.animationLevel ?: animationLevel,
		coverBackdropEnabled = override.coverBackdropEnabled ?: coverBackdropEnabled,
		navBarType = override.navBarType ?: navBarType,
		dragAnimationMode = override.dragAnimationMode ?: dragAnimationMode,
		pageBitmapQuality = override.pageBitmapQuality ?: pageBitmapQuality,
		pageCacheScope = override.pageCacheScope ?: pageCacheScope,
		pageCacheLayouts = override.pageCacheLayouts ?: pageCacheLayouts,
		flowMode = override.flowMode ?: flowMode,
		paged = override.paged ?: paged,
		tapZone = override.tapZone ?: tapZone,
		tapZoneInvertMode = override.tapZoneInvertMode ?: tapZoneInvertMode,
		smallerTapZone = override.smallerTapZone ?: smallerTapZone,
		showTapZones = override.showTapZones ?: showTapZones,
		pdfFitMode = override.pdfFitMode ?: pdfFitMode,
		pdfCropBorders = override.pdfCropBorders ?: pdfCropBorders,
		pdfPageGapPercent = override.pdfPageGapPercent ?: pdfPageGapPercent,
		publisherStyles = override.publisherStyles ?: publisherStyles,
		fullscreen = override.fullscreen ?: fullscreen,
		keepScreenOn = override.keepScreenOn ?: keepScreenOn,
		readaloudSyncEnabled = override.readaloudSyncEnabled ?: readaloudSyncEnabled,
		whispersyncHighlightLeadMs = override.whispersyncHighlightLeadMs ?: whispersyncHighlightLeadMs,
		volumeKeyPageTurns = override.volumeKeyPageTurns ?: volumeKeyPageTurns,
		webContentsDebuggingEnabled = override.webContentsDebuggingEnabled ?: webContentsDebuggingEnabled
	)

private fun ReaderSettings.normalizedReaderOverrideSettings(): ReaderSettings {
	val normalized = defaultReaderSettings()
		.withReaderSettingsOverride(this)
		.normalizedReaderSettings()
	return ReaderSettings(
		fontFamily = if (fontFamily != null) normalized.fontFamily else null,
		fontSource = if (fontSource != null) normalized.fontSource else null,
		customFontFamily = if (customFontFamily != null) normalized.customFontFamily else null,
		customFontUrl = if (customFontUrl != null) normalized.customFontUrl else null,
		fontSizePercent = if (fontSizePercent != null) normalized.fontSizePercent else null,
		lineHeight = if (lineHeight != null) normalized.lineHeight else null,
		paragraphSpacingPercent = if (paragraphSpacingPercent != null) normalized.paragraphSpacingPercent else null,
		marginPercent = if (marginPercent != null) normalized.marginPercent else null,
		fontWeight = if (fontWeight != null) normalized.fontWeight else null,
		letterSpacing = if (letterSpacing != null) normalized.letterSpacing else null,
		wordSpacing = if (wordSpacing != null) normalized.wordSpacing else null,
		sideMargin = if (sideMargin != null) normalized.sideMargin else null,
		topMargin = if (topMargin != null) normalized.topMargin else null,
		bottomMargin = if (bottomMargin != null) normalized.bottomMargin else null,
		indent = if (indent != null) normalized.indent else null,
		headingFontSize = if (headingFontSize != null) normalized.headingFontSize else null,
		maxColumnCount = if (maxColumnCount != null) normalized.maxColumnCount else null,
		columnThreshold = if (columnThreshold != null) normalized.columnThreshold else null,
		dimOverlayPercent = if (dimOverlayPercent != null) normalized.dimOverlayPercent else null,
		colorFilterEnabled = if (colorFilterEnabled != null) normalized.colorFilterEnabled else null,
		colorFilterArgb = if (colorFilterArgb != null) normalized.colorFilterArgb else null,
		colorFilterMode = if (colorFilterMode != null) normalized.colorFilterMode else null,
		grayscaleEnabled = if (grayscaleEnabled != null) normalized.grayscaleEnabled else null,
		invertedColors = if (invertedColors != null) normalized.invertedColors else null,
		orientation = if (orientation != null) normalized.orientation else null,
		direction = if (direction != null) normalized.direction else null,
		paperTextureEnabled = if (paperTextureEnabled != null) normalized.paperTextureEnabled else null,
		pageEdgesEnabled = if (pageEdgesEnabled != null) normalized.pageEdgesEnabled else null,
		pageNumberStyle = if (pageNumberStyle != null) normalized.pageNumberStyle else null,
		pageNumberTotal = if (pageNumberTotal != null) normalized.pageNumberTotal else null,
		pageNumberPosition = if (pageNumberPosition != null) normalized.pageNumberPosition else null,
		paperStainsEnabled = if (paperStainsEnabled != null) normalized.paperStainsEnabled else null,
		illustrationsEnabled = if (illustrationsEnabled != null) normalized.illustrationsEnabled else null,
		animationLevel = if (animationLevel != null) normalized.animationLevel else null,
		coverBackdropEnabled = if (coverBackdropEnabled != null) normalized.coverBackdropEnabled else null,
		navBarType = if (navBarType != null) normalized.navBarType else null,
		dragAnimationMode = if (dragAnimationMode != null) normalized.dragAnimationMode else null,
		pageBitmapQuality = if (pageBitmapQuality != null) normalized.pageBitmapQuality else null,
		pageCacheScope = if (pageCacheScope != null) normalized.pageCacheScope else null,
		pageCacheLayouts = if (pageCacheLayouts != null) normalized.pageCacheLayouts else null,
		flowMode = if (flowMode != null) normalized.flowMode else null,
		paged = if (paged != null) normalized.paged else null,
		tapZone = if (tapZone != null) normalized.tapZone else null,
		tapZoneInvertMode = if (tapZoneInvertMode != null) normalized.tapZoneInvertMode else null,
		smallerTapZone = if (smallerTapZone != null) normalized.smallerTapZone else null,
		showTapZones = if (showTapZones != null) normalized.showTapZones else null,
		pdfFitMode = if (pdfFitMode != null) normalized.pdfFitMode else null,
		pdfCropBorders = if (pdfCropBorders != null) normalized.pdfCropBorders else null,
		pdfPageGapPercent = if (pdfPageGapPercent != null) normalized.pdfPageGapPercent else null,
		publisherStyles = if (publisherStyles != null) normalized.publisherStyles else null,
		fullscreen = if (fullscreen != null) normalized.fullscreen else null,
		keepScreenOn = if (keepScreenOn != null) normalized.keepScreenOn else null,
		readaloudSyncEnabled = if (readaloudSyncEnabled != null) normalized.readaloudSyncEnabled else null,
		whispersyncHighlightLeadMs = if (whispersyncHighlightLeadMs != null) {
			normalized.whispersyncHighlightLeadMs
		} else {
			null
		},
		volumeKeyPageTurns = if (volumeKeyPageTurns != null) normalized.volumeKeyPageTurns else null,
		webContentsDebuggingEnabled = if (webContentsDebuggingEnabled != null) {
			normalized.webContentsDebuggingEnabled
		} else {
			null
		}
	)
}

private fun decodeReaderBookSettings(json: String): Map<String, ReaderSettings> =
	if (json.isBlank()) {
		emptyMap()
	} else {
		runCatching {
			val root = ReaderPreferenceSettingsJson.parseToJsonElement(json).jsonObject
			val books = root["books"]?.jsonObject ?: root
			books.mapNotNull { (bookId, value) ->
				val key = readerBookSettingsKey(bookId) ?: return@mapNotNull null
				val settings = runCatching { value.jsonObject.toReaderSettings() }.getOrNull()
					?: return@mapNotNull null
				key to settings
			}.toMap()
		}.getOrDefault(emptyMap())
	}

private fun encodeReaderBookSettings(settingsByBook: Map<String, ReaderSettings>): String =
	if (settingsByBook.isEmpty()) {
		""
	} else {
		buildJsonObject {
			put("version", 1)
			put(
				"books",
				buildJsonObject {
					settingsByBook.toSortedMap().forEach { (bookId, settings) ->
						put(bookId, settings.toJsonObject())
					}
				}
			)
		}.toString()
	}

private fun JsonObject.toReaderSettings(): ReaderSettings =
	ReaderSettings(
		fontFamily = stringValue("fontFamily"),
		fontSource = stringValue("fontSource"),
		customFontFamily = stringValue("customFontFamily"),
		customFontUrl = stringValue("customFontUrl"),
		fontSizePercent = intValue("fontSizePercent"),
		lineHeight = doubleValue("lineHeight"),
		paragraphSpacingPercent = intValue("paragraphSpacingPercent"),
		marginPercent = intValue("marginPercent"),
		fontWeight = doubleValue("fontWeight"),
		letterSpacing = doubleValue("letterSpacing"),
		wordSpacing = doubleValue("wordSpacing"),
		sideMargin = doubleValue("sideMargin"),
		topMargin = doubleValue("topMargin"),
		bottomMargin = doubleValue("bottomMargin"),
		indent = doubleValue("indent"),
		headingFontSize = doubleValue("headingFontSize"),
		maxColumnCount = intValue("maxColumnCount"),
		columnThreshold = doubleValue("columnThreshold"),
		dimOverlayPercent = intValue("dimOverlayPercent"),
		colorFilterEnabled = booleanValue("colorFilterEnabled"),
		colorFilterArgb = intValue("colorFilterArgb"),
		colorFilterMode = stringValue("colorFilterMode"),
		grayscaleEnabled = booleanValue("grayscaleEnabled"),
		invertedColors = booleanValue("invertedColors"),
		orientation = stringValue("orientation"),
		direction = stringValue("direction"),
		paperTextureEnabled = booleanValue("paperTextureEnabled"),
		pageEdgesEnabled = booleanValue("pageEdgesEnabled"),
		pageNumberStyle = stringValue("pageNumberStyle"),
		pageNumberTotal = booleanValue("pageNumberTotal"),
		pageNumberPosition = stringValue("pageNumberPosition"),
		paperStainsEnabled = booleanValue("paperStainsEnabled"),
		illustrationsEnabled = booleanValue("illustrationsEnabled"),
		animationLevel = stringValue("animationLevel"),
		coverBackdropEnabled = booleanValue("coverBackdropEnabled"),
		navBarType = stringValue("navBarType"),
		dragAnimationMode = stringValue("dragAnimationMode"),
		pageBitmapQuality = stringValue("pageBitmapQuality"),
		pageCacheScope = stringValue("pageCacheScope"),
		pageCacheLayouts = stringValue("pageCacheLayouts"),
		flowMode = stringValue("flowMode"),
		paged = booleanValue("paged"),
		tapZone = stringValue("tapZone"),
		tapZoneInvertMode = stringValue("tapZoneInvertMode"),
		smallerTapZone = booleanValue("smallerTapZone"),
		showTapZones = booleanValue("showTapZones"),
		pdfFitMode = stringValue("pdfFitMode"),
		pdfCropBorders = booleanValue("pdfCropBorders"),
		pdfPageGapPercent = intValue("pdfPageGapPercent"),
		publisherStyles = booleanValue("publisherStyles"),
		fullscreen = booleanValue("fullscreen"),
		keepScreenOn = booleanValue("keepScreenOn"),
		readaloudSyncEnabled = booleanValue("readaloudSyncEnabled"),
		whispersyncHighlightLeadMs = intValue("whispersyncHighlightLeadMs"),
		volumeKeyPageTurns = booleanValue("volumeKeyPageTurns"),
		webContentsDebuggingEnabled = booleanValue("webContentsDebuggingEnabled")
	)

private fun ReaderSettings.toJsonObject(): JsonObject =
	buildJsonObject {
		fontFamily?.let { put("fontFamily", it) }
		fontSource?.let { put("fontSource", it) }
		customFontFamily?.let { put("customFontFamily", it) }
		customFontUrl?.let { put("customFontUrl", it) }
		fontSizePercent?.let { put("fontSizePercent", it) }
		lineHeight?.let { put("lineHeight", it) }
		paragraphSpacingPercent?.let { put("paragraphSpacingPercent", it) }
		marginPercent?.let { put("marginPercent", it) }
		fontWeight?.let { put("fontWeight", it) }
		letterSpacing?.let { put("letterSpacing", it) }
		wordSpacing?.let { put("wordSpacing", it) }
		sideMargin?.let { put("sideMargin", it) }
		topMargin?.let { put("topMargin", it) }
		bottomMargin?.let { put("bottomMargin", it) }
		indent?.let { put("indent", it) }
		headingFontSize?.let { put("headingFontSize", it) }
		maxColumnCount?.let { put("maxColumnCount", it) }
		columnThreshold?.let { put("columnThreshold", it) }
		dimOverlayPercent?.let { put("dimOverlayPercent", it) }
		colorFilterEnabled?.let { put("colorFilterEnabled", it) }
		colorFilterArgb?.let { put("colorFilterArgb", it) }
		colorFilterMode?.let { put("colorFilterMode", it) }
		grayscaleEnabled?.let { put("grayscaleEnabled", it) }
		invertedColors?.let { put("invertedColors", it) }
		orientation?.let { put("orientation", it) }
		direction?.let { put("direction", it) }
		paperTextureEnabled?.let { put("paperTextureEnabled", it) }
		pageEdgesEnabled?.let { put("pageEdgesEnabled", it) }
		pageNumberStyle?.let { put("pageNumberStyle", it) }
		pageNumberTotal?.let { put("pageNumberTotal", it) }
		pageNumberPosition?.let { put("pageNumberPosition", it) }
		paperStainsEnabled?.let { put("paperStainsEnabled", it) }
		illustrationsEnabled?.let { put("illustrationsEnabled", it) }
		animationLevel?.let { put("animationLevel", it) }
		coverBackdropEnabled?.let { put("coverBackdropEnabled", it) }
	navBarType?.let { put("navBarType", it) }
	dragAnimationMode?.let { put("dragAnimationMode", it) }
	pageBitmapQuality?.let { put("pageBitmapQuality", it) }
	pageCacheScope?.let { put("pageCacheScope", it) }
	pageCacheLayouts?.let { put("pageCacheLayouts", it) }
	flowMode?.let { put("flowMode", it) }
		paged?.let { put("paged", it) }
		tapZone?.let { put("tapZone", it) }
		tapZoneInvertMode?.let { put("tapZoneInvertMode", it) }
		smallerTapZone?.let { put("smallerTapZone", it) }
		showTapZones?.let { put("showTapZones", it) }
		pdfFitMode?.let { put("pdfFitMode", it) }
		pdfCropBorders?.let { put("pdfCropBorders", it) }
		pdfPageGapPercent?.let { put("pdfPageGapPercent", it) }
		publisherStyles?.let { put("publisherStyles", it) }
		fullscreen?.let { put("fullscreen", it) }
		keepScreenOn?.let { put("keepScreenOn", it) }
		readaloudSyncEnabled?.let { put("readaloudSyncEnabled", it) }
		whispersyncHighlightLeadMs?.let { put("whispersyncHighlightLeadMs", it) }
		volumeKeyPageTurns?.let { put("volumeKeyPageTurns", it) }
		webContentsDebuggingEnabled?.let { put("webContentsDebuggingEnabled", it) }
	}

private fun JsonObject.stringValue(key: String): String? =
	get(key)?.jsonPrimitive?.contentOrNull

private fun JsonObject.intValue(key: String): Int? =
	get(key)?.jsonPrimitive?.intOrNull

private fun JsonObject.doubleValue(key: String): Double? =
	get(key)?.jsonPrimitive?.doubleOrNull

private fun JsonObject.booleanValue(key: String): Boolean? =
	get(key)?.jsonPrimitive?.booleanOrNull

/** The cache scope a book opens with: its own override when it has one, else the reader default. */
fun PreferenceManager.readerPageCacheScopeForBook(bookId: String): ReaderPageCacheScope =
	normalizeReaderPageCacheScope(readerSettingsForBook(bookId).pageCacheScope)

/** Chosen on the open sheet: updates the book's own override when it has one, else the default. */
fun PreferenceManager.setReaderPageCacheScopeForBook(bookId: String, scope: ReaderPageCacheScope) {
	val override = readerBookSettings(bookId)
	if (override?.pageCacheScope != null) {
		setReaderBookSettings(bookId, override.copy(pageCacheScope = scope.persistedValue))
	} else {
		readerPageCacheScope = scope.persistedValue
	}
}
