package paige.navic.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReaderPaperSettingsTest {
	@Test
	fun bookOverridesRoundTrip() {
		val overrides = mapOf(
			"4208" to ReaderPaperOverride(stock = "rag", effects = listOf("blood", "wear")),
			"4075" to ReaderPaperOverride(stock = null, effects = emptyList()),
			"3712" to ReaderPaperOverride(stock = "polymer", effects = null)
		)
		assertEquals(overrides, decodeReaderPaperOverrides(encodeReaderPaperOverrides(overrides)))
	}

	@Test
	fun automaticIsNull() {
		val decoded = decodeReaderPaperOverrides(encodeReaderPaperOverrides(mapOf("1" to ReaderPaperOverride())))
		assertTrue(decoded.isEmpty(), "an all-Automatic book is not stored")
		assertEquals(emptyMap(), decodeReaderPaperOverrides(""))
		assertEquals(emptyMap(), decodeReaderPaperOverrides("not json"))
		assertEquals(
			ReaderPaperChoice("pulp", listOf("blood")),
			resolveReaderPaperChoice(ReaderPaperOverride().stock, ReaderPaperOverride().effects, ReaderPaperChoice("pulp", listOf("blood")))
		)
	}

	@Test
	fun existingCustomHighlightColourIsPreserved() {
		assertFalse(effectiveReaderHighlightMatchesPaper("", 0x6638BDF8))
		assertFalse(effectiveReaderHighlightMatchesPaper("false", DefaultReaderWhispersyncHighlightColorArgb))
	}

	@Test
	fun defaultColourMigratesToMatchPaper() {
		assertTrue(effectiveReaderHighlightMatchesPaper("", DefaultReaderWhispersyncHighlightColorArgb))
		assertTrue(effectiveReaderHighlightMatchesPaper("true", 0x6638BDF8))
	}
}
