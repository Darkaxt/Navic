package paige.navic.reader

import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReaderRuntimeNavigationFlowTest {
	@Test
	fun androidReaderCarriesCausalSequenceAndDestinationCommitThroughBridgeEvents() {
		val runtime = readerAssetRoot().resolve("navic-reader.js").readText()
		val location = readerAssetRoot().resolve("navic-reader-location.js").readText()
		val interactions = readerAssetRoot().resolve("navic-reader-content-interactions.js").readText()

		assertContains(runtime, "pendingUserNavigationCausalSequence")
		assertContains(runtime, "pendingExplicitCueSelectionCausalSequence")
		assertFalse(runtime.contains("pendingUserNavigationCausalSequences"))
		assertFalse(runtime.contains("pendingExplicitCueSelectionCausalSequences"))
		assertContains(runtime, "command.causalSequence")
		assertContains(location, "causalSequence: this.pendingUserNavigationCausalSequence")
		assertContains(location, "destinationCommitSequence")
		assertContains(location, "destinationFoliateSessionId")
		assertContains(interactions, "causalSequence")
		assertContains(interactions, "destinationCommitSequence")
	}

	@Test
	fun androidReaderContentLayoutLogsComputedParagraphAndTextureState() {
		val bridgeText = readerBridgeText()
		val contentLayoutLogger = bridgeText
			.substringAfter("logContentLayout(label) {")
			.substringBefore("\n  contentEntries")

		assertContains(contentLayoutLogger, "paragraphBlockCount")
		assertContains(contentLayoutLogger, "firstParagraphMarginEnd")
		assertContains(contentLayoutLogger, "surfaceTextureLayer")
		assertContains(contentLayoutLogger, "surfaceTextureAsset")
	}

	@Test
	fun commonReaderParagraphSpacingControlsUseReadableDefaultFallback() {
		val settingsDialogText = readerCommonUiFile("ReaderSettingsDialog.kt").readText()
		val generalPageText = readerCommonUiFile("ReaderSettingsGeneralPage.kt").readText()
		val ebooksSettingsText = settingsFile("EbooksScreen.kt").readText()
		val searchSettingsText = settingsSearchSourceText()

		assertContains(settingsDialogText, "KomikkuSettingsTab.General -> KomikkuGeneralSettingsPage(")
		assertContains(generalPageText, "internal fun KomikkuGeneralSettingsPage(")
		assertContains(generalPageText, "settings.paragraphSpacingPercent ?: DefaultReaderParagraphSpacingPercent")
		assertContains(ebooksSettingsText, "settings.paragraphSpacingPercent ?: DefaultReaderParagraphSpacingPercent")
		assertContains(searchSettingsText, "readerSettings.paragraphSpacingPercent ?: DefaultReaderParagraphSpacingPercent")
		assertFalse(generalPageText.contains("settings.paragraphSpacingPercent ?: 0"))
		assertFalse(ebooksSettingsText.contains("settings.paragraphSpacingPercent ?: 0"))
		assertFalse(searchSettingsText.contains("readerSettings.paragraphSpacingPercent ?: 0"))
	}

	@Test
	fun androidReaderPublicationRuntimeLogsCacheHitMissState() {
		val runtimeHostText = readerAndroidFile("ReaderPublicationRuntimeHost.android.kt").readText()
		val readaloudHostText = readerAndroidFile("ReaderReadaloudRuntimeHost.android.kt").readText()

		assertContains(runtimeHostText, "val resolved = binderyReaderPublicationResolver(context, repository).resolve(request)")
		assertContains(runtimeHostText, "cache=${'$'}{if (resolved.fromCache) \"hit\" else \"miss\"}")
		assertContains(runtimeHostText, "cacheKey=${'$'}{resolved.cacheKey}")
		assertContains(runtimeHostText, "fileBytes=${'$'}{resolved.publicationFile.length()}")
		assertContains(readaloudHostText, "cache=${'$'}{if (loadedRuntime.fromCache) \"hit\" else \"miss\"}")
		assertContains(readaloudHostText, "cacheKey=${'$'}{loadedRuntime.cacheKey}")
	}

	@Test
	fun embeddedReadaloudEditionPassesBothSavedPositionsToReaderOpen() {
		val host = readerAndroidFile("ReaderReadaloudRuntimeHost.android.kt").readText()
		val route = readerCommonUiFile("ReaderScreen.kt").readText()
			.substringAfter("ReaderReadaloudRuntimeHost(").substringBefore("onEngineCommand =")
		assertContains(host, "repository.savedReaderProgressFor(reader)")
		assertContains(host, "val savedProgress = savedProgressLookup.await()")
		assertContains(host, "currentOnPublicationReady(loadedRuntime.publicationUrl, savedProgress)")
		assertContains(route, "savedProgress = savedProgress")
		assertContains(route, "localProgress = localProgressForOpen()")
	}

	@Test
	fun androidReaderDevLoopbackPublicationsUseResolverCacheInsteadOfDirectWebViewFetch() {
		val runtimeHostText = readerAndroidFile("ReaderPublicationRuntimeHost.android.kt").readText()
		val resourceText = readerAndroidPackageFile("ReaderPublicationResource.android.kt").readText()

		assertContains(runtimeHostText, "val resolved = binderyReaderPublicationResolver(context, repository).resolve(request)")
		assertContains(runtimeHostText, "val request = reader.toPublicationResourceRequest()")
		assertContains(resourceText, "sourceUrl = publicationUrl")
		assertFalse(
			runtimeHostText.contains("isReaderDevLoopbackPublicationUrl"),
			"Readerdev loopback HTTP sources must be materialized by the native resolver cache; WebView fetches can fail under the appassets HTTPS origin."
		)
	}

	@Test
	fun androidReaderResolvesTocHrefNavigationBeforeCommittingLocation() {
		val bridgeText = readerBridgeText()
		val goTo = bridgeText
			.substringAfter("async goTo(locator, reason = 'go-to') {")
			.substringBefore("\n  async applyHighlight")

		assertContains(goTo, "resolveReaderNavigationTarget(locator)")
		assertContains(goTo, "this.view.renderer?.goTo")
		assertContains(goTo, "go-to:resolved")
		assertContains(goTo, "go-to:fallback")
		assertContains(bridgeText, "async resolveReaderNavigationTarget(locator) {")
		assertContains(bridgeText, "this.view.resolveNavigation?.(target)")
		assertContains(bridgeText, "this.view.book?.resolveHref?.(target)")
		assertContains(goTo, "this.scheduleControlledRelocationFallback(reason)")
		assertTrue(
			goTo.indexOf("this.view.renderer?.goTo") <
				goTo.indexOf("this.scheduleControlledRelocationFallback(reason)"),
			"TOC href navigation must move Foliate to the resolved section before Navic commits a location update."
		)
		assertFalse(
			goTo.contains("await this.view.goTo(locator)\n      this.scheduleCommittedRelocation"),
			"TOC href navigation must not blindly commit stale relocation state after a raw view.goTo(locator)."
		)
	}

	@Test
	fun androidReaderUsesSectionIndexFallbackForProgressOnlyFixedLayoutResume() {
		val bridgeText = readerBridgeText()
		val goToProgress = bridgeText
			.substringAfter("async function goToProgress(progress) {")
			.substringBefore("\nfunction nextPage()")

		assertContains(bridgeText, "progressTargetForSections")
		assertContains(goToProgress, "const progressTarget = this.progressTargetForSections(fraction)")
		assertContains(goToProgress, "if (progressTarget != null)")
		assertContains(goToProgress, "await this.view.goTo(progressTarget)")
		assertContains(goToProgress, "await this.view.goToFraction(fraction)")
		assertContains(bridgeText, "this.view?.book?.sections?.length")
	}

	@Test
	fun androidReaderUsesSectionIndexTargetForFixedLayoutPageTurns() {
		val bridgeText = readerBridgeText()
		val performPageTurn = bridgeText
			.substringAfter("async function performPageTurn(direction) {")
			.substringBefore("\nfunction attachScrolledEdgeTurnGestures")

		assertContains(bridgeText, "fixedLayoutAdjacentPageTarget(direction)")
		assertContains(bridgeText, "fixedLayoutCurrentPageIndex()")
		assertContains(performPageTurn, "directFixedLayoutPageTarget = this.fixedLayoutAdjacentPageTarget(direction)")
		assertContains(performPageTurn, "if (directFixedLayoutPageTarget != null)")
		assertContains(performPageTurn, "await this.view.renderer.goTo({ index: directFixedLayoutPageTarget })")
		assertContains(performPageTurn, "page-turn:fixed-direct")
		assertFalse(
			performPageTurn.contains("page-turn:fixed-fallback"),
			"Fixed-layout/PDF taps should navigate by direct adjacent section target, not by slow fallback after next/prev."
		)
	}

	@Test
	fun androidReaderCoalescesDuplicateFixedLayoutPageTurnTapsBeforeQueueing() {
		val bridgeText = readerBridgeText()
		val turnPage = bridgeText
			.substringAfter("turnPage(direction) {")
			.substringBefore("\nasync function performPageTurn(direction) {")
		val startPageTurn = bridgeText
			.substringAfter("startPageTurn(direction) {")
			.substringBefore("\n  startNextQueuedPageTurn()")
		val performPageTurn = bridgeText
			.substringAfter("async function performPageTurn(direction) {")
			.substringBefore("\nfunction attachScrolledEdgeTurnGestures")

		assertContains(bridgeText, "this.pageTurnPromise = null")
		assertContains(bridgeText, "pageTurnQueue = []")
		assertContains(turnPage, "if (this.pageTurnPromise)")
		assertContains(turnPage, "this.view?.isFixedLayout === true && this.pageTurnDirection === direction")
		assertContains(turnPage, "page-turn:coalesced")
		assertContains(turnPage, "return this.pageTurnPromise")
		assertContains(turnPage, "page-turn:queued")
		assertContains(turnPage, "this.pageTurnQueue.push({ direction, resolve, reject })")
		assertTrue(
			turnPage.indexOf("page-turn:coalesced") <
				turnPage.indexOf("page-turn:queued"),
			"Duplicate same-direction PDF/fixed-layout taps must be coalesced before the generic queue path can advance multiple pages."
		)
		assertContains(startPageTurn, "const turnPromise = Promise.resolve().then(() => this.performPageTurn(direction))")
		assertContains(startPageTurn, "this.pageTurnPromise = completionPromise")
		assertContains(startPageTurn, "if (this.pageTurnPromise === completionPromise)")
		assertContains(startPageTurn, "this.pageTurnPromise = null")
		assertContains(bridgeText, "startNextQueuedPageTurn()")
		assertContains(performPageTurn, "directFixedLayoutPageTarget = this.fixedLayoutAdjacentPageTarget(direction)")
		assertContains(performPageTurn, "await this.view.renderer.goTo({ index: directFixedLayoutPageTarget })")
		assertTrue(
			startPageTurn.indexOf("this.pageTurnPromise = completionPromise") <
				startPageTurn.indexOf("return completionPromise"),
			"Rapid fixed-layout taps must mark the active turn before returning to the bridge."
		)
	}

	@Test
	fun androidReaderDoesNotLetReflowableFoliatePageTurnPromisesOwnTheNativeInputLock() {
		val bridgeText = readerBridgeText()
		val performPageTurn = bridgeText
			.substringAfter("async function performPageTurn(direction) {")
			.substringBefore("\nfunction attachScrolledEdgeTurnGestures")
		val issueReflowablePageTurn = bridgeText
			.substringAfter("function issueReflowablePageTurn(direction) {")
			.substringBefore("\nasync function performPageTurn(direction) {")

		assertContains(
			bridgeText,
			"function issueReflowablePageTurn(direction) {",
			message = "Reflowable EPUB next/previous commands must be issued through a non-blocking bridge helper."
		)
		assertContains(issueReflowablePageTurn, "const navigationPromise = direction === 'next'")
		assertContains(issueReflowablePageTurn, "navigationPromise?.catch")
		assertContains(
			performPageTurn,
			"this.issueReflowablePageTurn(direction)",
			message = "Native tap-zone input must not be locked until Foliate's reflowable animation promise resolves."
		)
		assertFalse(
			performPageTurn.contains("await this.view?.next?.()") ||
				performPageTurn.contains("await this.view?.prev?.()"),
			"Awaiting Foliate reflowable next/prev can wedge the native controller after a section-boundary load."
		)
	}

	@Test
	fun androidReaderDefersReflowablePageTurnsUntilRendererContentIsReadyAfterResize() {
		val bridgeText = readerBridgeText()
		val issueReflowablePageTurn = bridgeText
			.substringAfter("function issueReflowablePageTurn(direction) {")
			.substringBefore("\nasync function performPageTurn(direction) {")

		assertContains(bridgeText, "readerReflowablePageTurnReady()")
		assertContains(issueReflowablePageTurn, "const readiness = this.readerReflowablePageTurnReadiness()")
		assertContains(issueReflowablePageTurn, "if (!readiness.ready)")
		assertContains(issueReflowablePageTurn, "page-turn:deferred-renderer-not-ready")
		assertContains(issueReflowablePageTurn, "this.applyReaderViewportLayout(`page-turn:${'$'}{direction}:deferred`)")
		assertContains(issueReflowablePageTurn, "this.retryDeferredReflowablePageTurn(direction)")
		assertContains(
			bridgeText.substringAfter("close() {").substringBefore("\n  async loadShellCover"),
			"this.clearDeferredReflowablePageTurn()",
			message = "Deferred page-turn observers must not survive reader close/reload after a window resize."
		)
		val performPageTurn = bridgeText
			.substringAfter("async function performPageTurn(direction) {")
			.substringBefore("\nfunction attachScrolledEdgeTurnGestures")
		val deferredBranch = performPageTurn
			.substringAfter("if (!pageTurnIssued) {")
			.substringBefore("\n      }")
		assertContains(
			deferredBranch,
			"this.cancelControlledRelocation(controlledRelocationOwner)",
			message = "A deferred reflowable turn must release its controlled relocation owner."
		)
		assertContains(
			deferredBranch,
			"return false",
			message = "A deferred reflowable turn must stop before marking the turn as committed."
		)
		assertTrue(
			deferredBranch.indexOf("this.cancelControlledRelocation(controlledRelocationOwner)") <
				deferredBranch.indexOf("return false"),
			"Deferred reflowable cleanup must precede the early return."
		)
		assertTrue(
			performPageTurn.indexOf("if (!pageTurnIssued) {") <
				performPageTurn.indexOf("this.recentPageTurnDirection = direction"),
			"A deferred reflowable turn must not mark recentPageTurnDirection before Foliate actually navigates."
		)
		assertTrue(
			issueReflowablePageTurn.indexOf("if (!readiness.ready)") <
				issueReflowablePageTurn.indexOf("const navigationPromise = direction === 'next'"),
			"Reflowable tap turns must not call Foliate next/prev while a tablet resize has left the renderer without a valid content document."
		)
	}

	@Test
	fun androidReaderKeepsAnxPaginatorNullDocumentGuardForSectionSwapPageTurns() {
		val navicPaginator = readerAssetRoot()
			.resolve("vendor/foliate-js/paginator.js")
			.readText()
		val anxPaginatorText = readerUpstreamReferenceText(
			"anx-reader",
			"assets/foliate-js/src/paginator.js"
		)
		val navicVisibleRange = navicPaginator
			.substringAfter("const getVisibleRange = (doc, start, end, mapRect) => {")
			.substringBefore("\nconst getDirection")
		val anxVisibleRange = anxPaginatorText
			.substringAfter("const getVisibleRange = (doc, start, end, mapRect) => {")
			.substringBefore("\nconst getDirection")

		assertContains(anxVisibleRange, "if (!doc) return")
		assertContains(navicVisibleRange, "if (!doc) return")
		assertTrue(
			navicVisibleRange.indexOf("if (!doc) return") <
				navicVisibleRange.indexOf("doc.createTreeWalker"),
			"Reflowable page turns can briefly run while Foliate has no active content document; the Anx guard must run before createTreeWalker."
		)
	}

	@Test
	fun androidReaderLocatesPlatePagesByTheGapTheirPlateFills() {
		val paginator = readerAssetRoot()
			.resolve("vendor/foliate-js/paginator.js")
			.readText()
		val visibleRange = paginator
			.substringAfter("const getVisibleRange = (doc, start, end, mapRect) => {")
			.substringBefore("\nconst getDirection")
		val gapRange = paginator
			.substringAfter("const navicPlateGapRange = (doc, plate) => {")
			.substringBefore("\nexport const navicPlateAnchor")
		val scrollToAnchor = paginator
			.substringAfter("async #scrollToAnchor(anchor, reason = 'anchor') {")
			.substringBefore("// if anchor is a fraction")

		// Plates are CFI-inert: a range inside one collapses to the section start.
		assertContains(visibleRange, "const textNodes = nodes.filter(node => !navicPlateOf(node))")
		assertContains(visibleRange, "return navicPlateGapRange(doc, plate)")
		assertTrue(
			visibleRange.indexOf("return navicPlateGapRange(doc, plate)") <
				visibleRange.indexOf("const from = nodes[0] ?? doc.body"),
			"A plate-only page must be located before the first-node range is built."
		)
		assertContains(gapRange, "range.setStart(before, before.nodeValue.length)")
		assertContains(gapRange, "range.setEnd(after, 0)")
		// The gap range's first visible rect is the previous paragraph's trailing space; restore
		// must scroll to the plate it holds instead.
		assertContains(scrollToAnchor, "anchorClientRect(navicPlateAnchor(anchor) ?? anchor)")
		assertContains(paginator, "anchor.collapsed || anchor.toString().trim()) return null")
	}

	@Test
	fun androidReaderDoesNotClampCommittedFixedLayoutPageTurnsAgainstStaleDisplayState() {
		val bridgeText = readerBridgeText()
		val committedPageTurnPosition = bridgeText
			.substringAfter("committedPageTurnPosition(pagePosition, detail, reason) {")
			.substringBefore("\n  readerPageNumberFontFamily")

		assertContains(committedPageTurnPosition, "if (pagePosition.pageCountSource === 'fixed-layout') return pagePosition")
		assertTrue(
			committedPageTurnPosition.indexOf("pagePosition.pageCountSource === 'fixed-layout'") <
				committedPageTurnPosition.indexOf("const currentPageIndex = Number(this.currentPagePosition?.pageIndex)"),
			"PDF/fixed-layout page positions are exact and must not be rewritten by stale reflowable page-turn clamping."
		)
	}

	@Test
	fun androidReaderDoesNotClampPaginationProfilePageTurnsAcrossSections() {
		val bridgeText = readerBridgeText()
		val committedPageTurnPosition = bridgeText
			.substringAfter("committedPageTurnPosition(pagePosition, detail, reason) {")
			.substringBefore("\n  readerPageNumberFontFamily")

		assertContains(
			committedPageTurnPosition,
			"if (pagePosition.pageCountSource === 'pagination-profile' && !sameSection) {"
		)
		assertTrue(
			committedPageTurnPosition.indexOf("pagePosition.pageCountSource === 'pagination-profile' && !sameSection") <
				committedPageTurnPosition.indexOf("const direction = String(reason).includes(':previous') ? 'previous' : 'next'"),
			"Pagination-profile relocations across EPUB spine sections are exact section/page identities. " +
				"Clamping them to current +/- 1 makes the visible section and organic page/texture identity diverge."
		)
	}

	@Test
	fun androidReaderUsesDirectFixedLayoutTargetsForTapPageTurns() {
		val bridgeText = readerBridgeText()
		val performPageTurn = bridgeText
			.substringAfter("async function performPageTurn(direction) {")
			.substringBefore("\nfunction attachScrolledEdgeTurnGestures")

		assertContains(performPageTurn, "directFixedLayoutPageTarget = this.fixedLayoutAdjacentPageTarget(direction)")
		assertContains(performPageTurn, "if (directFixedLayoutPageTarget != null)")
		assertContains(performPageTurn, "page-turn:fixed-direct")
		assertContains(performPageTurn, "await this.view.renderer.goTo({ index: directFixedLayoutPageTarget })")
		assertTrue(
			performPageTurn.indexOf("await this.view.renderer.goTo({ index: directFixedLayoutPageTarget })") <
				performPageTurn.indexOf("this.issueReflowablePageTurn(direction)"),
			"Fixed-layout/PDF tap navigation should go directly to the indexed adjacent page before the reflowable command path."
		)
		assertContains(performPageTurn, "this.issueReflowablePageTurn(direction)")
		assertFalse(
			performPageTurn.contains("beforePageIndex === afterPageIndex"),
			"Fixed-layout tap navigation should not need a try-next/then-fallback path."
		)
	}

	@Test
	fun androidReaderMapsExplicitReadingFlowModesToFoliateRuntime() {
		val bridgeText = readerBridgeText()
		val ebooksSettingsText = settingsFile("EbooksScreen.kt").readText()
		val ebooksOptionsText = settingsFile("EbookReaderSettingOptions.kt").readText()
		val searchSettingsText = settingsSearchSourceText()

		assertContains(bridgeText, "readerFlowMode(settings)")
		assertContains(bridgeText, "ReaderFlowPagedVertical")
		assertContains(bridgeText, "ReaderFlowScrolledGaps")
		assertContains(bridgeText, "setAttribute('flow', readerFoliateFlow(flowMode))")
		assertContains(bridgeText, "--reader-scroll-gap")
		assertContains(bridgeText, "readerMotionAxis(flowMode)")
		assertFalse(
			bridgeText.contains("writing-mode: vertical-rl"),
			"Paged vertical is a Komikku-style page movement mode. It must not turn Western EPUB text into vertical writing, especially after rotating to landscape."
		)
		assertContains(ebooksSettingsText, "readerFlowMode")
		assertContains(ebooksSettingsText, "ReaderFlowOption.entries")
		assertContains(ebooksOptionsText, "PagedVertical(ReaderFlowPagedVertical")
		assertContains(ebooksOptionsText, "ScrollGaps(ReaderFlowScrolledGaps")
		assertContains(searchSettingsText, "readerFlowMode")
		assertContains(searchSettingsText, "readerFlowSearchOptions = ReaderSupportedFlowModes")
	}

	@Test
	fun androidReaderUsesAdaptiveFoliatePageBoxForLargeEpubViewports() {
		val bridgeText = readerBridgeText()
		val viewportLayout = bridgeText
			.substringAfter("applyReaderViewportLayout(label = 'unknown') {")
			.substringBefore("\n  applyReaderViewportLayoutToProfilerView")
		val profileLayout = bridgeText
			.substringAfter("applyReaderViewportLayoutToProfilerView(profileView, settings = this.readerSettings) {")
			.substringBefore("\n  applyPdfImageSettings")
		val renderMetadata = bridgeText
			.substringAfter("readerPaginationRenderMetadata(coverSections = this.suppressedCoverSectionIndexes) {")
			.substringBefore("\n  readerPaginationRenderFingerprint")

		assertContains(bridgeText, "readerAdaptiveFoliatePageBox")
		assertContains(viewportLayout, "const pageBox = readerAdaptiveFoliatePageBox")
		assertContains(viewportLayout, "renderer.setAttribute('max-inline-size', pageBox.maxInlineSize)")
		assertContains(viewportLayout, "renderer.setAttribute('max-block-size', pageBox.maxBlockSize)")
		assertContains(viewportLayout, "renderer.setAttribute('max-column-count', pageBox.maxColumnCount)")
		assertContains(
			viewportLayout,
			"renderer.dataset.navicAdaptivePageBox",
			message = "ADB/WebView diagnostics need the calculated page box because excessive blank paper is viewport-dependent."
		)
		assertContains(profileLayout, "const pageBox = readerAdaptiveFoliatePageBox")
		assertContains(profileLayout, "renderer.setAttribute('max-inline-size', pageBox.maxInlineSize)")
		assertContains(profileLayout, "renderer.setAttribute('max-block-size', pageBox.maxBlockSize)")
		assertContains(profileLayout, "renderer.setAttribute('max-column-count', pageBox.maxColumnCount)")
		assertContains(
			renderMetadata,
			"adaptivePageBox",
			message = "Pagination fingerprints must include adaptive page-box math so cached page counts are per viewport/layout policy."
		)
		assertContains(renderMetadata, "readerAdaptiveFoliatePageBox")
		assertFalse(
			bridgeText.contains("const vertical = flowMode === ReaderFlowPagedVertical"),
			"Adaptive Foliate page-box math must use the real writing axis. Otherwise landscape paged-vertical mode shrinks the inline axis to the viewport height and never becomes a two-page spread."
		)
	}

	@Test
	fun androidReaderMapsExplicitReadingDirectionToFoliateRuntime() {
		val bridgeText = readerBridgeText()
		val settingsDialogText = readerCommonUiFile("ReaderSettingsDialog.kt").readText()
		val modePagesText = readerCommonUiFile("ReaderSettingsModePages.kt").readText()
		val ebooksSettingsText = settingsFile("EbooksScreen.kt").readText()
		val searchSettingsText = settingsSearchSourceText()

		assertContains(bridgeText, "readerDirectionMode(settings)")
		assertContains(bridgeText, "applyReaderDirection")
		assertContains(bridgeText, "applyReaderPublicationRenderDirection(this.view, direction)")
		assertContains(bridgeText, "view.book.dir = normalized === ReaderDirectionDefault")
		assertContains(bridgeText, "applyReaderDocumentRenderDirection(doc, normalized)")
		assertContains(bridgeText, "doc.documentElement")
		assertContains(settingsDialogText, "KomikkuSettingsTab.Reading -> KomikkuReadingSettingsPage(")
		assertContains(modePagesText, "internal fun KomikkuReadingSettingsPage(")
		assertContains(modePagesText, "Direction")
		assertContains(modePagesText, "ReaderSupportedDirections")
		assertContains(modePagesText, "settings.copy(direction = direction)")
		assertContains(ebooksSettingsText, "readerDirection")
		assertContains(ebooksSettingsText, "ReaderDirectionOption")
		assertContains(searchSettingsText, "ebooks.direction")
		assertContains(searchSettingsText, "ReaderSupportedDirections")
	}

}
