package paige.navic.reader

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Living plates (Darkaxt/Navic#77): leaving a page halts its plate; coming back continues it, never grey.
class ReaderLivingPlateRestoreSourceTest {
	private val overlay = readerScreenFile("ReaderLivingPlateOverlay.android.kt").readText()
	private val host = readerNativeFrameHostFile().readText()
	private val controller = readerScreenFile("ReaderPlayLikeCurlFoliateController.android.kt").readText()

	@Test
	fun clearingRemembersEachPlateAndShowingContinuesIt() {
		val clear = overlay.substringAfter("fun clear() {").substringBefore("\n\t}\n")
		assertContains(clear, "plate.memory()?.let { memories.put(memoryKey(plate.target), it)?.frame?.recycle() }")
		val show = overlay.substringAfter("fun show(targets: List<ReaderLivingPlateTarget>) {").substringBefore("\n\t}\n")
		assertContains(show, "memories.remove(memoryKey(target))")
		assertContains(show, "LivingPlateView(context, target, tuning, memory, coloured)")
		// The colouring continues where it stood; the loop seeks back to its frame.
		assertContains(overlay, "if (fromMillis > 0L) currentPlayTime = fromMillis.coerceAtMost(millis)")
		assertContains(overlay, "seekTo(resumeAt.toLong(), MediaPlayer.SEEK_CLOSEST)")
		assertContains(overlay, "restoredLoop -> LivingPlateRestoreFadeMillis")
		assertFalse(overlay.contains("Every arrival colours"))
	}

	@Test
	fun turningBackPutsRememberedPlatesUpUnderTheCurl() {
		val location = host.substringAfter("if (pageTurnVisualPageIndex != normalized || sessionChanged || jumpLanded) {")
			.substringBefore("\n\t\t}\n")
		assertContains(location, "scheduleLivingPlateProbe()")
		assertContains(location, "showRememberedLivingPlates(normalized)")
		// Turning plates off forgets every remembered state; a layout change only the page positions.
		val forget = host.substringAfter("private fun forgetLivingPlates() {").substringBefore("\n\t}\n")
		assertContains(forget, "livingPlateOverlay.forget()")
		val epoch = host.substringAfter("private fun onRasterProfileEpochChanged(epoch: Long?) {")
			.substringBefore("rasterProfileEpoch = epoch")
		assertContains(epoch, "playLikeCurlController.forgetLivingPlateRecordings()")
	}

	@Test
	fun jumpDropsThePlatesOfThePageItLeavesUntilItsLocationArrives() {
		// The page paints a jump's text before the app learns where it landed: the old plate must not sit on it.
		val webViewHost = listOf(
			File("src/androidMain/kotlin/paige/navic/reader/ReaderEngineWebViewHost.android.kt"),
			File("composeApp/src/androidMain/kotlin/paige/navic/reader/ReaderEngineWebViewHost.android.kt")
		).first { it.isFile }.readText()
		val explicitDispatch = webViewHost.substringAfter("if (dispatch.command.isReaderJump()) {")
			.substringBefore("} else ReaderWebRuntime.commandScript(dispatch)")
		assertContains(explicitDispatch, "findReaderJumpObserver()?.onReaderJumpDispatched()")
		assertContains(host, "ReaderSettingsWebViewMutationHost,\n\tReaderJumpObserver {")
		val jump = host.substringAfter("override fun onReaderJumpDispatched() {").substringBefore("\n\t}\n")
		assertContains(jump, "livingPlatesAwaitJumpLocation = true")
		assertContains(jump, "stopLivingPlates()")
		val probe = host.substringAfter("private fun probeLivingPlates() {\n").substringBefore("\n")
		assertContains(probe, "livingPlatesAwaitJumpLocation ||")
		val location = host.substringAfter("val jumpLanded = livingPlatesAwaitJumpLocation")
			.substringBefore("showRememberedLivingPlates(normalized)")
		assertContains(location, "livingPlatesAwaitJumpLocation = false")
		assertContains(location, "scheduleLivingPlateProbe()")
	}

	@Test
	fun rememberedPlatesStandAboveTheRasterShieldAndBelowTheCurl() {
		val layers = host.substringAfter("descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS")
			.substringBefore("fun hasValidatedRasterPresentation()")
		val shield = layers.indexOf("playLikeCurlController.inlineRasterShieldView,")
		val plates = layers.indexOf("livingPlateOverlay,")
		val curl = layers.indexOf("playLikeCurlController.surfaceView,")
		kotlin.test.assertTrue(shield in 0 until plates && plates < curl, "shield=$shield plates=$plates curl=$curl")
	}

	@Test
	fun curlRecordingsAreKeyedByLogicalPage() {
		val record = controller.substringAfter("private fun recordLivingPlatesForTurn() {").substringBefore("\n\t}\n")
		assertContains(record, "stills[readerPlayLikeCurlLogicalPageId(pages.profile, ordinal)] = it")
		assertContains(record, "surfaceView.putPagePlates(stills)")
		assertContains(controller, "readerPlayLikeCurlLogicalPageId(profile, ordinal),")
	}

	@Test
	fun livePageCheckMasksLivingPlates() {
		// A returning page's curl recording is coloured where its raster draws the plate grey.
		val runtime = readerAssetRoot().resolve("navic-reader.js").readText()
		val bridge = readerAssetRoot().resolve("navic-reader-illustration-bridge.js").readText()
		assertContains(runtime, "...readerIllustrationCaptureMaskRects(runtime),")
		assertContains(bridge, "JSON.parse(readerLivingPlateRectsJson(runtime))")
	}

	@Test
	fun plateFadesOnlyOnceTheLoopFrameIsOnTheTexture() {
		// The fade must not run ahead of the video: a resumed loop's seeked frame lands after start().
		val start = overlay.substringAfter("private fun startVideoIfReady() {").substringBefore("\n\t}\n")
		assertContains(start, "awaitingLoopFrame = !loopFrameShown")
		assertFalse(start.contains("crossfadeIfReady()"))
		val updated = overlay.substringAfter("override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {")
			.substringBefore("\n\t}\n")
		assertContains(updated, "loopFrameShown = true")
		assertContains(updated, "crossfadeIfReady()")
		assertContains(overlay, "if (released || !loopFrameShown || !videoPrepared || !revealDone) return")
		assertFalse(overlay.contains("MEDIA_INFO_VIDEO_RENDERING_START"))
	}

	@Test
	fun pausedLoopsInkThePlateInOnceThenHoldItsStaticColour() {
		// The owner paused living-plate loops: one grey-to-ink reveal, then the static plate.
		val chrome = listOf(
			File("src/commonMain/kotlin/paige/navic/reader/ReaderChromeState.kt"),
			File("composeApp/src/commonMain/kotlin/paige/navic/reader/ReaderChromeState.kt")
		).first { it.isFile }.readText()
		assertContains(chrome, "const val ReaderLivingPlateLoopsPaused = true")
		// The host never hands the overlay a loop, cached or not, warp or advanced.
		val targets = host.substringAfter("private fun livingPlateTargets(").substringBefore("\n\tfun ")
		assertContains(targets, "val advancedLoop = if (livingAdvancedEnabled && !ReaderLivingPlateLoopsPaused) {")
		assertContains(targets, "val loop = if (ReaderLivingPlateLoopsPaused) {\n\t\t\t\tnull")
		assertContains(targets, "if (!ReaderLivingPlateLoopsPaused && reveal == null && advancedLoop == null) return@mapNotNull null")
		// Without a loop the plate has no texture and no player.
		val init = overlay.substringAfter("\tinit {\n\t\tsetWillNotDraw(false)").substringBefore("\n\t}\n")
		assertContains(init, "if (target.loopPath != null) {\n\t\t\ttextureView.surfaceTextureListener = this")
		val available = overlay.substringAfter("override fun onSurfaceTextureAvailable(").substringBefore("\n\t}\n")
		assertContains(available, "if (released || loopPath == null) return")
		// Coloured once, coloured on every later visit, across memory drops and app restarts.
		assertContains(init, "} else if (coloured) {\n\t\t\trevealView.progress = 1f\n\t\t\trevealDone = true")
		val show = overlay.substringAfter("fun show(targets: List<ReaderLivingPlateTarget>) {").substringBefore("\n\t}\n")
		assertContains(show, "val coloured = memory == null && LivingPlateColouredPlates.contains(context, target)")
		val end = overlay.substringAfter("override fun onAnimationEnd(animation: android.animation.Animator) {").substringBefore("\n\t\t\t\t}\n")
		assertContains(end, "LivingPlateColouredPlates.add(context, target)")
		assertContains(overlay, ".edit().putStringSet(KeyPlates, HashSet(all)).apply()")
		val forget = overlay.substringAfter("fun forget() {").substringBefore("\n\t}\n")
		assertFalse(forget.contains("LivingPlateColouredPlates"))
	}

	@Test
	fun aRevealThatCannotRunFallsBackToTheFullColourPagePlate() {
		// Deliberately failed reveals: no image to colour from, no target on screen, a probe that
		// gives up or plates switched off. Each drops the page grey; none enables or fetches a loop.
		assertEquals(listOf("s2"), paige.navic.ui.screens.reader.readerLivingPlatesWithoutReveal(listOf("s1", "s2", "s2"), listOf("s1")))
		assertEquals(emptyList(), paige.navic.ui.screens.reader.readerLivingPlatesWithoutReveal(listOf("s1"), listOf("s1")))

		val show = overlay.substringAfter("fun show(targets: List<ReaderLivingPlateTarget>) {").substringBefore("\n\t}\n")
		assertContains(show, "if (!plate.canReveal) {\n\t\t\t\t// Fail open: nothing to colour in from; the page shows the plate in colour instead.\n\t\t\t\tplate.release()\n\t\t\t\tfailed += target.sceneId\n\t\t\t\tcontinue")
		assertContains(show, "if (failed.isNotEmpty()) onPlatesStatic(failed)")
		assertContains(show, "if (childCount > 0) visibility = VISIBLE")
		assertContains(overlay, "val canReveal: Boolean get() = revealView.colourImage != null")
		// A plate that holds its colour also drops its page grey: coloured in, restored or coloured before.
		assertContains(show, "LivingPlateView(context, target, tuning, memory, coloured) { scene -> onPlatesStatic(listOf(scene)) }")
		assertTrue(overlay.split("onColoured(target.sceneId)").size - 1 == 3)

		assertContains(host, "overlay.onPlatesStatic = { scenes -> releaseLivingPlateGrey(scenes) }")
		val probe = host.substringAfter("private fun probeLivingPlates() {").substringBefore("\n\tprivate fun parseDocumentFigureTargets(")
		assertContains(probe, "\"living-plates probe gave up curl=\$curlVisible shield=true\")\n\t\t\t\t// Fail open: no reveal will start, so no plate may stay grey.\n\t\t\t\treleaseLivingPlateGrey(null)")
		assertContains(probe, "if (probed.plates.isNotEmpty() || probed.pending.isNotEmpty()) releaseLivingPlateGrey(null)")
		assertContains(probe, "releaseLivingPlateGrey(probed.pending)")
		assertContains(probe, "readerLivingPlatesWithoutReveal(probed.plates, targets.map { it.sceneId })")
		assertFalse(probe.contains("livingFilePath"))

		val bridge = readerAssetRoot().resolve("navic-reader-illustration-bridge.js").readText()
		val runtime = readerAssetRoot().resolve("navic-reader.js").readText()
		assertContains(bridge, "export const readerReleaseLivingPlateGrey = (runtime, sceneIds) => {")
		assertContains(bridge, "image.removeAttribute(ReaderLivingPlateGreyAttribute)")
		assertContains(bridge, "pendingScenes.push(sceneId)")
		assertContains(runtime, "releaseLivingPlateGrey: sceneIds => readerReleaseLivingPlateGrey(runtime, sceneIds),")
	}

	private fun readerScreenFile(name: String): File =
		listOf(
			File("src/androidMain/kotlin/paige/navic/ui/screens/reader/$name"),
			File("composeApp/src/androidMain/kotlin/paige/navic/ui/screens/reader/$name")
		).firstOrNull { it.isFile } ?: error("Could not locate $name")
}
