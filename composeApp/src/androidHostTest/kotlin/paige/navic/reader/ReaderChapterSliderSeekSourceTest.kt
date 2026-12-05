package paige.navic.reader

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse

// A book jump takes seconds to land: the chapter slider must jump once on release, not on every drag step.
class ReaderChapterSliderSeekSourceTest {
	private val navigator = readerCommonUiFile("ReaderChapterNavigator.kt").readText()
	private val slider = navigator.substringAfter("private fun KomikkuChapterProgressSlider(")

	@Test
	fun dragFollowsTheFingerAndJumpsOnceOnRelease() {
		assertContains(slider, "var dragValue by remember { mutableStateOf<Int?>(null) }")
		assertContains(slider, "value = dragValue ?: value,")
		assertContains(slider, "onValueChangeFinished = {\n\t\t\tval target = dragValue")
		assertContains(slider, "} else {\n\t\t\t\tonValueChange(target)\n\t\t\t}")
		assertFalse(
			slider.contains("onValueChange = onValueChange,"),
			"Forwarding every drag step queues a jump per step; they land late and out of order."
		)
	}

	@Test
	fun thumbHoldsTheChosenPageUntilTheJumpLands() {
		assertContains(slider, "LaunchedEffect(value) {\n\t\tdragValue = null\n\t\tonPreviewChange(null)\n\t}")
	}

	@Test
	fun pageLabelPreviewsTheDraggedPage() {
		assertContains(navigator, "text = previewPage?.toString() ?: currentPageText,")
		assertContains(navigator, "onPreviewChange = { previewPage = it }")
	}
}
