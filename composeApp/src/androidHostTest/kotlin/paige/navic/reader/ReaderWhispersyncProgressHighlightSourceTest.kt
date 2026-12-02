package paige.navic.reader

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReaderWhispersyncProgressHighlightSourceTest {
	@Test
	fun readerRuntimeSupportsProgressiveWhispersyncHighlightUpdates() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()

		assertContains(runtime, "case 'updateOverlayFragmentProgress':")
		assertContains(runtime, "updateOverlayFragmentProgress(fragment)")
		assertContains(runtime, "textProgressEnd")
		assertContains(runtime, "paintEnd")
		assertContains(runtime, "clampedMediaOverlayProgressEnd")

		val paintBlock = runtime
			.substringAfter("paintActiveMediaOverlayFragment(fragment) {")
			.substringBefore("\n  startMediaOverlayProgressAnimation")
		val textRangePath = paintBlock.indexOf("this.highlightMediaOverlayTextRange(fragment)")
		val fragmentIdPath = paintBlock.indexOf("fragment.fragmentId")
		assertTrue(
			textRangePath >= 0 && fragmentIdPath >= 0 && textRangePath < fragmentIdPath,
			"Whispersync text offsets must be attempted before fragment-id fallback so ebookStart/ebookEnd can drive progressive highlighting."
		)
	}

	@Test
	fun progressiveWhispersyncHighlightDoesNotMutateEpubDom() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()

		val highlighter = runtime
			.substringAfter("highlightMediaOverlayTextRange(fragment) {")
			.substringBefore("\n  clearOverlay()")
		assertContains(highlighter, "content.overlayer")
		assertContains(highlighter, "const highlightDraw = this.readerMediaOverlayHighlightDraw()")
		assertContains(highlighter, "overlayer.add(overlayKey, resolution.range, highlightDraw")
		assertFalse(
			highlighter.contains("surroundContents") ||
				highlighter.contains("extractContents") ||
				highlighter.contains("insertNode"),
			"Whispersync highlighting must paint via the SVG overlayer; DOM range mutation splits EPUB block markup."
		)
	}

	@Test
	fun contentEntriesPreservesFoliateOverlayerAndHrefForWhispersyncPainting() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()

		val contentEntries = runtime
			.substringAfter("contentEntries(detail = {}) {")
			.substringBefore("\n  contentDocuments()")

		assertContains(contentEntries, "const add = (source, doc, index)")
		assertContains(contentEntries, "...(source || {})")
		assertContains(contentEntries, "add(matchingContent || detail, detail.doc")
		assertContains(contentEntries, "add(content, content.doc, content.index)")
		assertFalse(
			contentEntries.contains("entries.push({ doc, index })"),
			"contentEntries must not strip Foliate getContents() metadata; Whispersync SVG painting needs content.overlayer."
		)
	}

	@Test
	fun progressiveWhispersyncHighlightPaintsFirstCharacterOnSegmentStart() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()

		val highlighter = runtime
			.substringAfter("highlightMediaOverlayTextRange(fragment) {")
			.substringBefore("\n  clearOverlay()")

		assertContains(highlighter, "const rawPaintEnd = this.clampedMediaOverlayProgressEnd(textStart, textEnd, fragment)")
		assertContains(highlighter, "const paintEnd = Math.min(textEnd, Math.max(textStart + 1, rawPaintEnd))")
	}

	@Test
	fun progressiveWhispersyncHighlightUsesAudioProgressFractionForResolvedRangePacing() {
		val protocol = sourceFile("composeApp/src/commonMain/kotlin/paige/navic/reader/ReaderBridgeProtocol.kt").readText()
		val model = sourceFile("composeApp/src/commonMain/kotlin/paige/navic/reader/WhispersyncModels.kt").readText()
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()

		assertContains(protocol, "textProgressFraction")
		assertContains(model, "textProgressFraction")

		val painter = runtime
			.substringAfter("mediaOverlayPaintEndForResolvedRange(")
			.substringBefore("\n  postMediaOverlayRangeDiagnostic")
		val progress = runtime
			.substringAfter("mediaOverlayProgressFraction(")
			.substringBefore("\n  paintActiveMediaOverlayFragment")

		assertContains(painter, "fragment")
		assertContains(painter, "this.mediaOverlayProgressFraction")
		assertContains(progress, "textProgressFraction")
		assertContains(painter, "resolvedNormalizedTextEnd - resolvedNormalizedTextStart")
		assertFalse(
			painter.contains("(paintEnd - textStart) / characterCount"),
			"Resolved EPUB highlight fill must be paced by audio progress, not by stale sidecar offset length."
		)
	}

	@Test
	fun progressiveWhispersyncHighlightResolvesEbookTextNearOffsetAnchorBeforePainting() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()
		val overlayMethods = sourceFile(
			"composeApp/src/androidMain/assets/reader/navic-reader-media-overlay.js"
		).readText()
		val helpers = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader-helpers.js").readText()

		assertContains(helpers, "export const readerMediaOverlayResolvedTextRange")
		assertContains(helpers, "export const readerMediaOverlayNormalizedTextMap")
		assertContains(helpers, "export const readerMediaOverlayRawOffsetForNormalizedOffset")
		assertContains(helpers, "ebookText")
		assertContains(helpers, "ReaderMediaOverlayTextSearchPaddingMinimum")
		assertContains(helpers, "readerMediaOverlayClosestTextMatch")
		assertContains(helpers, "normalizedTextStart")
		assertContains(helpers, "normalizedTextEnd")
		assertContains(helpers, "locator")
		assertContains(helpers, "ebook-text")

		val highlighter = runtime
			.substringAfter("highlightMediaOverlayTextRange(fragment) {")
			.substringBefore("\n  clearOverlay()")
		val resolver = overlayMethods
			.substringAfter("function resolveMediaOverlayTextRange(content, fragment, paintEnd = fragment?.textEnd) {")
			.substringBefore("\nfunction readerMediaOverlayHighlightColor")

		assertContains(highlighter, "this.resolveMediaOverlayTextRange(content, fragment, paintEnd)")
		assertTrue(
			highlighter.indexOf("this.resolveMediaOverlayTextRange") <
				highlighter.indexOf("overlayer.add(overlayKey, resolution.range")
		)
		assertContains(resolver, "readerMediaOverlayNormalizedTextMap(entries)")
		assertContains(resolver, "readerMediaOverlayResolvedTextRange")
		assertContains(resolver, "fragment.ebookText")
		assertFalse(
			resolver.contains("readerMediaOverlayResolvedTextRange(normalizedMap, textStart, textEnd, fragment.spokenText)"),
			"Whispersync EPUB highlighting must not use ASR text as the location authority; Bindery ebookText owns the EPUB-side span."
		)
		assertContains(resolver, "resolvedRange.normalizedTextStart")
		assertContains(resolver, "resolvedRange.normalizedTextEnd")
		assertContains(resolver, "resolvedPaintEnd")
		assertContains(resolver, "resolvedRawPaintEnd")
		assertContains(resolver, "mediaOverlayPaintEndForResolvedRange")
		assertContains(resolver, "readerMediaOverlayRawOffsetForNormalizedOffset")
	}

	@Test
	fun progressiveWhispersyncHighlightUsesFullSpineUniqueEbookLocatorAndNextCueClamp() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()
		val overlayMethods = sourceFile(
			"composeApp/src/androidMain/assets/reader/navic-reader-media-overlay.js"
		).readText()
		val helpers = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader-helpers.js").readText()

		assertContains(helpers, "readerMediaOverlayEbookTextCandidates")
		assertContains(helpers, ".find(current => current.priority === 0)")
		assertContains(helpers, "map.text.indexOf(candidate.text)")
		assertContains(helpers, "map.text.indexOf(candidate.text, normalizedTextStart + 1)")
		assertFalse(
			helpers.contains("preferredCenter - searchStart"),
			"Legacy EPUB mapping must search the whole spine and reject ambiguous locators instead of trusting a foreign offset window."
		)
		assertContains(helpers, "readerMediaOverlayClampRangeBeforeNextCue")

		val highlighter = runtime
			.substringAfter("highlightMediaOverlayTextRange(fragment) {")
			.substringBefore("\n  clearOverlay()")
		val resolver = overlayMethods
			.substringAfter("function resolveMediaOverlayTextRange(content, fragment, paintEnd = fragment?.textEnd) {")
			.substringBefore("\nfunction readerMediaOverlayHighlightColor")

		assertContains(highlighter, "this.resolveMediaOverlayTextRange(content, fragment, paintEnd)")
		assertContains(resolver, "fragment.nextEbookText")
		assertContains(resolver, "fragment.nextTextStart")
		assertContains(resolver, "fragment.nextTextEnd")
		assertContains(resolver, "readerMediaOverlayClampRangeBeforeNextCue")
	}

	@Test
	fun progressiveWhispersyncHighlightAnchorsOffsetFallbackBeforeNextResolvedCue() {
		val helpers = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader-helpers.js").readText()

		val clamp = helpers
			.substringAfter("export const readerMediaOverlayClampRangeBeforeNextCue =")
			.substringBefore("\n}\n\nexport const readerMediaOverlayTextOffsetForRange")

		assertContains(clamp, "range?.locator === 'offset'")
		assertContains(clamp, "nextStart <= currentStart")
		assertContains(clamp, "next-anchor-gap")
		assertContains(clamp, "readerMediaOverlayRawOffsetForNormalizedOffset(map, anchoredStart, 'start')")
		assertContains(clamp, "readerMediaOverlayRawOffsetForNormalizedOffset(map, nextStart, 'start')")
	}

	@Test
	fun progressiveWhispersyncHighlightInterpolatesBetweenNativePositionTicks() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()

		assertContains(runtime, "requestAnimationFrame")
		assertContains(runtime, "cancelAnimationFrame")
		assertContains(runtime, "startMediaOverlayProgressAnimation")
		assertContains(runtime, "stopMediaOverlayProgressAnimation")
		assertContains(runtime, "mediaOverlayProgressAnimationFrame")
		assertContains(runtime, "mediaOverlayProgressDisplayKey")
		assertContains(runtime, "smallBackwardJitter")
	}

	@Test
	fun progressiveWhispersyncHighlightKeepsPlayedOverlaySeparateFromActiveOverlay() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()

		assertContains(runtime, "ReaderMediaOverlayActiveRangeKey")
		assertContains(runtime, "ReaderMediaOverlayPlayedRangeKeyPrefix")
		assertContains(runtime, "rememberPlayedMediaOverlayFragment")
		assertContains(runtime, "prunePlayedMediaOverlayFragments")

		val highlighter = runtime
			.substringAfter("highlightMediaOverlayTextRange(fragment) {")
			.substringBefore("\n  clearOverlay()")

		assertContains(highlighter, "overlayKey")
		assertContains(highlighter, "ReaderMediaOverlayActiveRangeKey")
		assertFalse(
			highlighter.contains("overlayer.add(ReaderMediaOverlayRangeKey"),
			"Whispersync active highlighting must not reuse the played-highlight key; completed cues need separate persistent overlays."
		)
	}

	@Test
	fun progressiveWhispersyncHighlightConsumesListeningModeOverlaySettings() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()
		val overlayMethods = sourceFile(
			"composeApp/src/androidMain/assets/reader/navic-reader-media-overlay.js"
		).readText()

		assertContains(overlayMethods, "readerMediaOverlayHighlightColor(settings = this.readerSettings)")
		assertContains(overlayMethods, "readerMediaOverlayHighlightDraw(settings = this.readerSettings)")
		assertContains(overlayMethods, "readerMediaOverlayPersistentPlayed(settings = this.readerSettings)")
		assertContains(overlayMethods, "return readerMediaOverlayHighlightColorForSettings(settings)")
		assertContains(overlayMethods, "return readerMediaOverlayHighlightDrawForSettings(settings)")
		val paintRuntime = sourceFile(
			"composeApp/src/androidMain/assets/reader/navic-reader-overlay-paint.js"
		).readText()
		val drawChoice = paintRuntime
			.substringAfter("export const readerMediaOverlayHighlightDrawForSettings = settings => {")
			.substringBefore("\nexport const ")
		// "Match paper" takes the stock's shape; otherwise the chosen marker/selection style.
		assertContains(drawChoice, "readerDrawMediaOverlayPaperHighlight(rects, { ...options, shape: paper.shape, blend: paper.blend })")
		assertContains(drawChoice, "readerDrawMediaOverlayMarker")
		assertContains(drawChoice, "readerDrawMediaOverlaySelection")
		assertContains(paintRuntime, "settings?.whispersyncHighlightMatchPaper === true")

		val activePainter = runtime
			.substringAfter("paintActiveMediaOverlayFragment(fragment) {")
			.substringBefore("\n  startMediaOverlayProgressAnimation")
		val highlighter = runtime
			.substringAfter("highlightMediaOverlayTextRange(fragment) {")
			.substringBefore("\n  clearOverlay()")

		assertContains(activePainter, "const preservePlayed = this.readerMediaOverlayPersistentPlayed()")
		assertContains(activePainter, "this.clearOverlay({ preservePlayed, preserveAnimation: true })")
		assertContains(activePainter, "if (preservePlayed) this.paintPlayedMediaOverlayFragments()")
		assertContains(highlighter, "const highlightColor = this.readerMediaOverlayHighlightColor()")
		assertContains(highlighter, "const highlightDraw = this.readerMediaOverlayHighlightDraw()")
		assertContains(highlighter, "overlayer.add(overlayKey, resolution.range, highlightDraw")
		assertFalse(
			highlighter.contains("color: 'var(--reader-accent)'"),
			"Whispersync highlight color must come from Listening mode settings, not the reader accent token."
		)
	}

	@Test
	fun markerHighlightSlantsOnlyTheSideEdges() {
		val paintRuntime = sourceFile(
			"composeApp/src/androidMain/assets/reader/navic-reader-overlay-paint.js"
		).readText()

		val markerDraw = paintRuntime
			.substringAfter("export const readerDrawMediaOverlayMarker = (rects, options = {}) => {")
			.substringBefore("\nexport const readerDrawNoteAnnotation")

		assertContains(markerDraw, "const slant = Math.min(Math.max(markerHeight * 0.36, 2), 12)")
		assertContains(markerDraw, "`${'$'}{markerLeft + slant},${'$'}{markerTop}`")
		assertContains(markerDraw, "`${'$'}{markerLeft + markerWidth},${'$'}{markerTop}`")
		assertContains(markerDraw, "`${'$'}{markerLeft + markerWidth - slant},${'$'}{markerTop + markerHeight}`")
		assertContains(markerDraw, "`${'$'}{markerLeft},${'$'}{markerTop + markerHeight}`")
		assertFalse(
			markerDraw.contains("`${'$'}{markerLeft},${'$'}{markerTop + slant}`") ||
				markerDraw.contains("`${'$'}{markerLeft + markerWidth},${'$'}{markerTop + markerHeight - slant}`"),
			"Marker style must keep top and bottom edges horizontal; only the side caps should carry the 20 degree slant."
		)
	}

	@Test
	fun whispersyncOverlayVisibilityAcceptsCueIntersectingVisiblePage() {
		val visibilityRuntime = sourceFile(
			"composeApp/src/androidMain/assets/reader/navic-reader-media-overlay.js"
		).readText()
		val visibility = visibilityRuntime
			.substringAfter("mediaOverlayFragmentAlreadyVisible(fragment) {")
			.substringBefore("\n}\n\nfunction mediaOverlayFragmentProgressAlreadyVisible")

		assertContains(
			visibility,
			"textEnd > Number(visibleRange.visibleStart) &&"
		)
		assertContains(
			visibility,
			"textStart < Number(visibleRange.visibleEnd)"
		)
		assertFalse(
			visibility.contains(
				"textStart >= Number(visibleRange.visibleStart) && textEnd <= Number(visibleRange.visibleEnd)"
			),
			"A cue selected because it intersects the visible page must not require full-page containment."
		)
	}

	@Test
	fun whispersyncProgressKeepsPageSpanningCueVisibleUntilTheSentenceFinishes() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()
		val visibilityRuntime = sourceFile(
			"composeApp/src/androidMain/assets/reader/navic-reader-media-overlay.js"
		).readText()
		val progressVisibility = visibilityRuntime
			.substringAfter("mediaOverlayFragmentProgressAlreadyVisible(fragment) {")
			.substringBefore("\n}")
		val updateOverlay = runtime
			.substringAfter("updateOverlayFragmentProgress(fragment) {")
			.substringBefore("\n  clampedMediaOverlayProgressEnd")
		val animation = runtime
			.substringAfter("startMediaOverlayProgressAnimation(fragment) {")
			.substringBefore("\n  postOverlayFragmentInactive")

		assertContains(
			progressVisibility,
			"return this.mediaOverlayFragmentAlreadyVisible(fragment)"
		)
		assertFalse(
			progressVisibility.contains("progressEnd"),
			"An overlapping active sentence must not be cut off at the page boundary."
		)
		assertContains(
			updateOverlay,
			"this.mediaOverlayFragmentProgressAlreadyVisible(fragment)"
		)
		assertContains(animation, "textProgressEnd:")
		assertContains(
			animation,
			"this.mediaOverlayFragmentProgressAlreadyVisible(animatedFragment)"
		)
		assertContains(animation, "animation-outside-visible-page")
	}

	@Test
	fun whispersyncOverlayActivationDoesNotNavigateReaderAcrossPages() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()

		val applyOverlay = runtime
			.substringAfter("async applyOverlayFragment(fragment) {")
			.substringBefore("\n  updateOverlayFragmentProgress")

		assertFalse(
			applyOverlay.contains("this.goTo(targetHref, 'media-overlay-follow')"),
			"Playback-driven Whispersync overlay updates must not relocate the reader; page-end handling is owned by native."
		)
		assertContains(applyOverlay, "media-overlay-follow:outside-visible-page")
		assertContains(applyOverlay, "rejectOverlayFragment")
	}

	@Test
	fun whispersyncOverlayActivationRequiresSuccessfulVisiblePaint() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()
		val applyOverlay = runtime
			.substringAfter("async applyOverlayFragment(fragment) {")
			.substringBefore("\n  updateOverlayFragmentProgress")

		val paint = applyOverlay.indexOf(
			"const painted = this.paintActiveMediaOverlayFragment(fragment)"
		)
		val rejection = applyOverlay.indexOf("if (!painted)")
		val activation = applyOverlay.indexOf("this.postCueOverlayFragmentActive(fragment)")
		assertTrue(paint >= 0 && rejection > paint && activation > rejection)
		assertContains(applyOverlay, "paint-rejected")
	}

	@Test
	fun approximateOverlayPublishesFoliateAnchorAfterEveryAcceptedPaint() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()
		val applyOverlay = runtime
			.substringAfter("async applyOverlayFragment(fragment) {")
			.substringBefore("\n  updateOverlayFragmentProgress")
		val updateOverlay = runtime
			.substringAfter("updateOverlayFragmentProgress(fragment) {")
			.substringBefore("\n  clampedMediaOverlayProgressEnd")
		val activePublisher = runtime
			.substringAfter("postCueOverlayFragmentActive(fragment) {")
			.substringBefore("\n  rejectOverlayFragment")

		assertContains(applyOverlay, "this.postCueOverlayFragmentActive(fragment)")
		assertContains(updateOverlay, "this.postCueOverlayFragmentActive(fragment)")
		assertContains(activePublisher, "readerMediaOverlayAnchorReceipt")
		assertContains(activePublisher, "this.mediaOverlayActiveRanges")
		assertContains(activePublisher, "anchorReceipt")
		assertContains(activePublisher, "overlayFragmentActive")
	}

	@Test
	fun documentLoadInvalidationCarriesTheActiveOverlayRequestIdentity() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()
		val onLoad = runtime
			.substringAfter("onLoad(detail = {}) {")
			.substringBefore("\n  logContentLayout")

		assertContains(onLoad, "const invalidatedFragment = this.mediaOverlayActiveFragment")
		assertContains(
			onLoad,
			"this.clearOverlay({ preservePlayed: this.readerMediaOverlayPersistentPlayed() })"
		)
		assertContains(
			onLoad,
			"this.postOverlayFragmentInactive(invalidatedFragment, 'document-loaded')"
		)
		assertTrue(
			onLoad.indexOf("this.clearOverlay") <
				onLoad.indexOf("if (!this.exactWordSyncOverlayRelocationIsUnsettled())") &&
				onLoad.indexOf("if (!this.exactWordSyncOverlayRelocationIsUnsettled())") <
				onLoad.indexOf("this.postOverlayFragmentInactive"),
			"Destination loading must clear the source decoration while deferring exact fallback until settlement."
		)
		assertFalse(
			onLoad.contains("post({ type: 'overlayFragmentInactive', reason: 'document-loaded' })"),
			"Document invalidation must not post an unscoped inactive event."
		)
	}

	@Test
	fun whispersyncProgressUpdatesRequireMatchingVisibleActiveRequest() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()
		val updateOverlay = runtime
			.substringAfter("updateOverlayFragmentProgress(fragment) {")
			.substringBefore("\n  clampedMediaOverlayProgressEnd")

		val identityGate = updateOverlay.indexOf("activeRequestId")
		val visibilityGate = updateOverlay.indexOf(
			"this.mediaOverlayFragmentProgressAlreadyVisible(fragment)"
		)
		val paint = updateOverlay.indexOf("this.paintActiveMediaOverlayFragment(fragment)")
		assertTrue(identityGate >= 0 && visibilityGate > identityGate && paint > visibilityGate)
		assertContains(updateOverlay, "stale-progress-request")
		assertContains(updateOverlay, "progress-outside-visible-page")
		assertContains(updateOverlay, "progress-paint-rejected")
	}

	@Test
	fun matchingWhispersyncRejectionClearsThePaintedActiveOverlay() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()
		val rejectOverlay = runtime
			.substringAfter("rejectOverlayFragment(fragment, reason) {")
			.substringBefore("\n  async applyOverlayFragment")
		val updateOverlay = runtime
			.substringAfter("updateOverlayFragmentProgress(fragment) {")
			.substringBefore("\n  clampedMediaOverlayProgressEnd")

		assertContains(
			rejectOverlay,
			"this.clearOverlay({ preservePlayed: this.readerMediaOverlayPersistentPlayed() })"
		)
		assertTrue(
			rejectOverlay.indexOf("this.clearOverlay") <
				rejectOverlay.indexOf("this.postOverlayFragmentInactive")
		)
		assertContains(
			updateOverlay,
			"refuseReaderWordSyncProgress(this, fragment, rawMode, 'progress-outside-visible-page', previousFragment)"
		)
		assertContains(
			updateOverlay,
			"refuseReaderWordSyncProgress(this, fragment, rawMode, 'progress-paint-rejected', previousFragment)"
		)
		// Cue progress is still rejected (cleared); one refused exact word keeps the previous word
		// presentation instead of tearing it down and pausing playback (#24).
		val refuse = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader-wordsync-provenance.js")
			.readText()
			.substringAfter("export const refuseReaderWordSyncProgress = ")
			.substringBefore("\n}")
		assertContains(refuse, "if (!rawMode) return void runtime.rejectOverlayFragment(fragment, reason)")
		assertContains(refuse, "wordsync-progress-degraded:")
		assertContains(refuse, "runtime.paintActiveMediaOverlayFragment(previousFragment)")
		assertFalse(refuse.contains("postOverlayFragmentInactive"))
	}

	@Test
	fun wordEndClearPreservesActiveRequestIdentityForTheNextExactWord() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()
		val commandDispatch = runtime
			.substringAfter("case 'updateOverlayFragmentProgress':")
			.substringBefore("case 'applySettings':")
		val clearOverlay = runtime
			.substringAfter("clearOverlay() {")
			.substringBefore("\n  postSearchResults")

		assertContains(commandDispatch, "case 'clearOverlayPresentation':")
		assertContains(commandDispatch, "this.clearExactWordSyncOverlayPresentation(")
		assertContains(commandDispatch, "command.overlayRequestId")
		assertContains(commandDispatch, "command.clearedThroughBoundarySequence")
		assertContains(clearOverlay, "preserveActiveFragment")
		assertContains(clearOverlay, "if (!preserveActiveFragment) {")
		assertContains(clearOverlay, "this.mediaOverlayActiveFragment = null")
	}

	@Test
	fun progressiveWhispersyncHighlightLogsPrivacySafeRangeDiagnostics() {
		val runtime = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader.js").readText()

		val diagnostic = runtime
			.substringAfter("postMediaOverlayRangeDiagnostic(fragment, sidecarRange, resolvedRange, paintNormalized, paintRaw) {")
			.substringBefore("\n  highlightMediaOverlayTextRange")
		val highlighter = runtime
			.substringAfter("highlightMediaOverlayTextRange(fragment) {")
			.substringBefore("\n  clearOverlay()")

		assertContains(diagnostic, "media-overlay-range:resolved")
		assertContains(diagnostic, "state: 'resolved'")
		assertContains(diagnostic, "matched: Boolean(resolvedRange.matched)")
		assertContains(diagnostic, "clamped: Boolean(resolvedRange.clampedByNextCue)")
		assertFalse(diagnostic.contains("fragment?.textHref"))
		assertFalse(diagnostic.contains("sidecarRange.start"))
		assertFalse(diagnostic.contains("sidecarRange.end"))
		assertFalse(diagnostic.contains("resolvedRange.textStart"))
		assertFalse(diagnostic.contains("resolvedRange.textEnd"))
		assertFalse(diagnostic.contains("spokenText"))
		assertFalse(diagnostic.contains("ebookText"))
		assertContains(highlighter, "this.postMediaOverlayRangeDiagnostic")
		assertContains(highlighter, "reason: 'paint-exception'")
		assertContains(highlighter, "reason: 'no-visible-range'")
		assertFalse(highlighter.contains("error?.message"))
		assertFalse(highlighter.contains("textHref: fragment.textHref"))
	}

	@Test
	fun eachWordSyncSegmentLogsANumericPaintProbe() {
		val provenance = sourceFile("composeApp/src/androidMain/assets/reader/navic-reader-wordsync-provenance.js")
			.readText()
		val segment = provenance.substringAfter("const logReaderWordSyncSegment = (runtime, fragment) => {")
			.substringBefore("export const rejectReaderWordSyncOverlay")
		val probe = provenance.substringAfter("const logReaderWordSyncPaintProbe = (runtime, sequence) => {")
			.substringBefore("export const rejectReaderWordSyncOverlay")

		// The probe runs after the segment line and can never break painting.
		assertTrue(
			segment.indexOf("log(`wordsync-segment:") < segment.indexOf("logReaderWordSyncPaintProbe(runtime, sequence)")
		)
		assertContains(segment, "} catch (_) {}")
		assertContains(probe, "readerMediaOverlayPaintedViewportRects()")
		assertContains(probe, "log(`wordsync-paint-probe:\${fields.join(',')}`)")
		// Numeric only: every field goes through the integer guard or is a 0/1/-1 flag.
		assertFalse(probe.contains("textContent"))
		assertFalse(probe.contains("outerHTML"))
	}

	private fun sourceFile(path: String): File =
		listOf(
			File("../$path"),
			File(path)
		).firstOrNull(File::isFile)
			?: error("Unable to locate $path")

	// A sentence's last aligned word paints through the unaligned tail after it; the swept head must
	// be the whole fragment or that tail waits for the next word (tablet, v1.6.19).
	@Test
	fun theSweptWordHeadIsTheWholeFragmentNotTheProgressCut() {
		val provenance = readerAssetRoot().resolve("navic-reader-wordsync-provenance.js").readText()
		assertTrue(provenance.contains("const head = flow ? this.resolveRange(fragment, { visibleRange }) : null"))
		val nativeHead = provenance.substringAfter("const withReaderWordSyncHeadRects = ").substringBefore("const pages =")
		assertTrue(nativeHead.contains("resolveRange(fragment, {") && !nativeHead.contains("applyProgress: true"))
	}
}
