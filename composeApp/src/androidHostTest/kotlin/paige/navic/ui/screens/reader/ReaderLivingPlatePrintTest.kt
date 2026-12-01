package paige.navic.ui.screens.reader

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

// Task 7c: living plates print into the page's paper like the page's own pictures.
class ReaderLivingPlatePrintTest {
	private fun argb(r: Int, g: Int, b: Int, a: Int = 255) = (a shl 24) or (r shl 16) or (g shl 8) or b

	@Test
	fun aCreamGroundIsLevelledPerChannel() {
		val pixels = IntArray(900) { argb(40, 30, 20) } + IntArray(100) { argb(240, 228, 200) }
		val ground = livingPlateGround(pixels).map { Math.round(it * 255f) }
		assertContentEquals(listOf(240, 228, 200), ground)
	}

	@Test
	fun darkPlatesAndTransparentPixelsKeepTheirColours() {
		assertContentEquals(floatArrayOf(1f, 1f, 1f), livingPlateGround(IntArray(500) { argb(90, 80, 70) }))
		val ground = livingPlateGround(IntArray(500) { argb(255, 255, 255, 0) } + IntArray(500) { argb(230, 230, 230) })
		assertContentEquals(listOf(230, 230, 230), ground.map { Math.round(it * 255f) })
	}

	@Test
	fun theGroundPrintsAsTheBareStockAndBlackAtTheInkDensity() {
		val ground = floatArrayOf(240 / 255f, 228 / 255f, 200 / 255f)
		val pulp = intArrayOf(233, 219, 193)
		val matrix = livingPlatePrintMatrix(ground, pulp, 0.84f)
		for (c in 0 until 3) {
			val printed = matrix[c * 5 + c] * ground[c] * 255f + matrix[c * 5 + 4]
			assertTrue(abs(printed - pulp[c]) < 0.01f, "channel $c ground prints as the stock")
			assertTrue(abs(matrix[c * 5 + 4] - (1f - 0.84f) * pulp[c]) < 0.01f, "channel $c black prints at the ink density")
		}
		assertTrue(matrix[18] == 1f, "alpha is kept")
	}

	@Test
	fun onTheRealPaperThePrintIsWhiteBasedSoThePaperMultipliesIn() {
		val ground = floatArrayOf(240 / 255f, 228 / 255f, 200 / 255f)
		val matrix = livingPlatePrintMatrix(ground, intArrayOf(255, 255, 255), 0.84f)
		for (c in 0 until 3) {
			val groundPrinted = matrix[c * 5 + c] * ground[c] * 255f + matrix[c * 5 + 4]
			assertTrue(abs(groundPrinted - 255f) < 0.01f, "channel $c ground prints white, so it shows the bare paper")
			assertTrue(abs(matrix[c * 5 + 4] - (1f - 0.84f) * 255f) < 0.01f, "channel $c black is only the ink veil")
		}
	}
}
