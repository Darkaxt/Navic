package paige.navic.reader

import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals

class ReaderWhispersyncPaperHighlightTest {
	@Test
	fun nativeStockHighlightsMatchThePaperEffectsDefaults() {
		val source = readerAssetRoot().resolve("navic-reader-paper-effects.js").readText()
		val stocks = source.substringAfter("stocks: {").substringBefore("effects: {")
		val entry = Regex(
			"""(\w+): \{ porosity[\s\S]*?highlight: \{ rgb: \[(\d+), (\d+), (\d+)\], alpha: \{ light: ([0-9.]+)[^}]*\}, blend: '(\w+)', shape: '(\w+)' \}"""
		)
		val parsed = entry.findAll(stocks).associate { match ->
			val (stock, red, green, blue, alpha, blend, shape) = match.destructured
			stock to ReaderWhispersyncHighlightPaint(
				colorArgb = ((alpha.toDouble() * 255).roundToInt() shl 24) or
					(red.toInt() shl 16) or (green.toInt() shl 8) or blue.toInt(),
				multiply = blend == "multiply",
				shape = ReaderWhispersyncHighlightShape.entries.single { it.value == shape }
			)
		}

		assertEquals(ReaderPaperStocks.toSet(), parsed.keys)
		assertEquals(parsed, ReaderPaperStockHighlights)
	}

	@Test
	fun matchPaperUsesTheStockAndAnExplicitColourKeepsTodaysWash() {
		assertEquals(
			ReaderPaperStockHighlights.getValue("polymer"),
			readerEffectiveWhispersyncHighlight(matchPaper = true, paperStock = "polymer", colorArgb = 0x6638BDF8)
		)
		assertEquals(
			ReaderWhispersyncHighlightShape.Backlight,
			readerEffectiveWhispersyncHighlight(true, "polymer", 0).shape
		)
		// An unresolved paper is modern, as the web runtime's normalizePaperStock.
		assertEquals(
			ReaderPaperStockHighlights.getValue("modern"),
			readerEffectiveWhispersyncHighlight(matchPaper = true, paperStock = null, colorArgb = 0x6638BDF8)
		)
		for (matchPaper in listOf(false, null)) {
			assertEquals(
				ReaderWhispersyncHighlightPaint(0x6638BDF8),
				readerEffectiveWhispersyncHighlight(matchPaper, paperStock = "rag", colorArgb = 0x6638BDF8)
			)
		}
	}

	@Test
	fun normalizedSettingsKeepMatchPaperForTheWebRuntime() {
		val settings = defaultReaderSettings().copy(whispersyncHighlightMatchPaper = true, paperStock = "rag")
		val normalized = settings.normalizedReaderSettings()
		assertEquals(true, normalized.whispersyncHighlightMatchPaper)
		assertEquals("rag", normalized.paperStock)
	}
}
