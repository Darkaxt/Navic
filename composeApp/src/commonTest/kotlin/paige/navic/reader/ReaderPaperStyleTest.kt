package paige.navic.reader

import paige.navic.domain.repositories.BinderyPropertyBag
import paige.navic.domain.repositories.BinderyPropertyValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReaderPaperStyleTest {
	private fun bag(vararg entries: Pair<String, BinderyPropertyValue>) = BinderyPropertyBag(mapOf(*entries))
	private fun str(value: String) = BinderyPropertyValue.StringValue(value)
	private fun arr(vararg values: String) = BinderyPropertyValue.ArrayValue(values.map { str(it) })

	@Test
	fun pulpBloodWearParses() {
		assertEquals(
			ReaderPaperChoice("pulp", listOf("blood", "wear")),
			binderyPaperChoice(bag("paperStock" to str("pulp"), "paperEffects" to arr("blood", "wear")))
		)
	}

	@Test
	fun absentMeansNull() {
		assertNull(binderyPaperChoice(bag("kind" to str("ebook"))))
		assertNull(binderyPaperChoice(null))
	}

	@Test
	fun unknownStockBecomesModern() {
		assertEquals(
			ReaderPaperChoice("modern", listOf("blood")),
			binderyPaperChoice(bag("paperStock" to str("papyrus"), "paperEffects" to arr("blood", "glitter", "blood")))
		)
	}

	@Test
	fun navicStockOverridesOnlyStock() {
		assertEquals(
			ReaderPaperChoice("rag", listOf("blood")),
			resolveReaderPaperChoice("rag", null, ReaderPaperChoice("pulp", listOf("blood")))
		)
	}

	@Test
	fun navicEffectsEmptyListMeansNoEffects() {
		val bindery = ReaderPaperChoice("pulp", listOf("blood"))
		assertEquals(ReaderPaperChoice("pulp", emptyList()), resolveReaderPaperChoice(null, emptyList(), bindery))
		assertEquals(bindery, resolveReaderPaperChoice(null, null, bindery))
		assertEquals(ReaderPaperChoice("modern", emptyList()), resolveReaderPaperChoice(null, null, null))
	}
}
