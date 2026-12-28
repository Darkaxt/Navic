package paige.navic.reader

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse

// The frosted menu kept a blurred copy of the old page after a contents jump, a chapter button or
// the slider moved the page under it; reopening it after a jump showed grey bars.
class ReaderFrostedBackdropRefreshSourceTest {
	private val host = readerNativeFrameHostFile().readText()
	private val capture = source("androidMain", "ReaderPageBackdropCapture.android.kt")
	private val menu = source("commonMain", "ReaderFrostedMenu.kt")
	private val bars = source("commonMain", "ReaderAppBars.kt")

	@Test
	fun aSettledNewPageAsksTheOpenMenuToRecapture() {
		val location = host.substringAfter("if (pageTurnVisualPageIndex != normalized || sessionChanged || jumpLanded) {")
			.substringBefore("\n\t\t}\n")
		assertContains(location, "refreshPageBackdropWhenSettled()")
		assertContains(
			host,
			"removeCallbacks(pageBackdropRefresh)\n\t\tpostDelayed(pageBackdropRefresh, LivingPlateSettleDelayMillis)"
		)
		val refresh = host.substringAfter("private val pageBackdropRefresh = Runnable {").substringBefore("\n\t}\n")
		assertContains(refresh, "ReaderPageBackdropSource.pageChanged()\n")
		// A slow page is copied again when it really shows its new layout.
		assertContains(refresh, "readerAfterWebViewDraws(webView) { ReaderPageBackdropSource.pageChanged() }")
		assertContains(capture, "webView.postVisualStateCallback(")
		// Detaching drops a pending refresh along with the capture.
		assertContains(
			host,
			"ReaderPageBackdropSource.capture = null\n\t\tremoveCallbacks(pageBackdropRefresh)"
		)
		assertContains(menu, "var pageChanges by mutableStateOf(0)")
		assertFalse(menu.contains("the page\n * cannot change under an open menu"))
	}

	// Turning the screen keeps the page, so nothing else told the menu: it kept the narrow copy.
	@Test
	fun aTurnedScreenOrANewLayoutAsksTheOpenMenuToRecapture() {
		val sized = host.substringAfter("override fun onSizeChanged(").substringBefore("\n\t}\n")
		assertContains(
			sized.substringAfter("(w == oldw && h == oldh)) return"),
			"post { ReaderPageBackdropSource.pageChanged() }\n\t\trefreshPageBackdropWhenSettled()"
		)
		val ready = host.substringAfterLast("fun setPageTurnContentReadyKey(").substringBefore("\n\t}\n")
		assertContains(ready.substringAfter("if (contentReadyKey == null) return"), "refreshPageBackdropWhenSettled()")
		// The vertical and strip modes keep one ready key: a changed setting asks by itself.
		val settings = host.substringAfterLast("fun setPageTurnSnapshotKey(").substringBefore("\n\t}\n")
		assertContains(settings.substringAfter("pageTurnSnapshotKey = snapshotKey"), "refreshPageBackdropWhenSettled()")
	}

	// The filter tab hides the bars, so a turned screen left the settings sheet with the old page.
	@Test
	fun anOpenSheetRecapturesByItself() {
		val sheet = menu.substringAfter("internal fun ReaderFrostedMenuSheet(").substringBefore("\n}\n")
		assertContains(sheet, "LaunchedEffect(ReaderPageBackdropSource.pageChanges) {")
		assertContains(sheet, "if (captured != null) ReaderPageBackdropSource.current = captured")
	}

	@Test
	fun theOpenMenuReplacesItsGlassOnlyWithANewCopy() {
		val refresh = bars.substringAfter("LaunchedEffect(ReaderPageBackdropSource.pageChanges) {")
			.substringBefore("\n\t}\n")
		assertContains(refresh, "if (!frosted || !visible || !backdropSettled || ReaderPageBackdropSource.current == null) return@LaunchedEffect")
		assertContains(refresh, "if (captured != null) ReaderPageBackdropSource.current = captured")
	}

	@Test
	fun theBackdropComesFromWhatIsOnScreenNotTheHiddenCurlBuffer() {
		assertContains(host, "readerCapturePageBackdrop(this, controller.surfaceView, onResult)")
		val choose = capture.substringAfter("internal fun readerCapturePageBackdrop(").substringBefore("\n}\n")
		assertContains(choose, "if (surface.isShown && surface.alpha > 0f) {")
		assertContains(choose, "onResult(readerDrawViewBackdrop(pageView))")
		val draw = capture.substringAfter("internal fun readerDrawViewBackdrop(view: View): ReaderPageBackdropImage? {")
			.substringBefore("\n}\n")
		assertContains(draw, "canvas.scale(1f / ReaderPageBackdropDownscale, 1f / ReaderPageBackdropDownscale)")
		assertContains(draw, "view.draw(canvas)")
	}

	private fun source(sourceSet: String, name: String): String =
		listOf(
			File("src/$sourceSet/kotlin/paige/navic/ui/screens/reader/$name"),
			File("composeApp/src/$sourceSet/kotlin/paige/navic/ui/screens/reader/$name")
		).firstOrNull { it.isFile }?.readText() ?: error("Could not locate $name")
}
