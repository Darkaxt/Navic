package paige.navic.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import paige.navic.ui.screens.reader.readerBackdropBoxRadius
import paige.navic.ui.screens.reader.readerBoxBlurPixels

class ReaderPageBackdropBlurTest {
	@Test
	fun frostedBlurRadiusMatchesTheLabSigmaAtTheCopyScale() {
		// 36 px at 1/8 scale is sigma 4.5: three box passes of radius 4.
		assertEquals(4, readerBackdropBoxRadius(36f / 8f))
	}

	@Test
	fun uniformPageStaysUniform() {
		val pixels = IntArray(12 * 8) { 0xFF336699.toInt() }
		readerBoxBlurPixels(pixels, 12, 8, radius = 4, passes = 3)
		assertTrue(pixels.all { it == 0xFF336699.toInt() })
	}

	@Test
	fun aBrightPointSpreadsSymmetricallyAndStaysOpaque() {
		val width = 21
		val height = 21
		val pixels = IntArray(width * height) { 0xFF000000.toInt() }
		pixels[10 * width + 10] = 0xFFFFFFFF.toInt()
		readerBoxBlurPixels(pixels, width, height, radius = 2, passes = 1)
		val red = { x: Int, y: Int -> (pixels[y * width + x] shr 16) and 0xFF }
		assertTrue(red(10, 10) > 0)
		assertEquals(red(8, 10), red(12, 10))
		assertEquals(red(10, 8), red(10, 12))
		assertEquals(0, red(13, 10))
		assertTrue(pixels.all { (it ushr 24) == 0xFF })
	}
}
