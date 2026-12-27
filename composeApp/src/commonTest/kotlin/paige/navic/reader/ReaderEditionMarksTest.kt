package paige.navic.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReaderEditionMarksTest {
	private val locator = ReaderLocator(href = "ch1.xhtml", cfi = "epubcfi(/6/8!/4/1:0)")

	private fun ReaderBookmarkState.toggle(edition: String?) = toggleBookmark("book", "Book", locator, null, edition)

	private fun ReaderAnnotationState.highlight(edition: String?, color: String = "#111111") = addSelectionHighlight(
		bookId = "book", bookTitle = "Book", selectionText = "text", selectionCfi = locator.cfi,
		selectionHref = locator.href, sectionTitle = null, color = color, edition = edition
	)

	private fun ReaderAnnotationState.note(edition: String?, note: String) = addSelectionNote(
		ReaderSelectionNoteDraft("book", "Book", "text", locator.cfi!!), note, edition = edition
	)

	@Test
	fun removingABookmarkKeepsTheOtherEditionsBookmarkAtTheSamePlace() {
		val both = ReaderBookmarkState().toggle("/a").toggle("/b")
		assertEquals(2, both.bookmarks.size)

		val onlyB = both.toggle("/a")
		assertFalse(onlyB.isBookmarked("book", locator, "/a"))
		assertTrue(onlyB.isBookmarked("book", locator, "/b"))
	}

	@Test
	fun highlightsAndNotesOfTwoEditionsAtTheSamePlaceAreBothKept() {
		val state = ReaderAnnotationState().note("/a", "mine").highlight("/b")
		assertEquals("mine", state.annotationsForEdition("book", "/a").single().note)
		assertEquals(null, state.annotationsForEdition("book", "/b").single().note)
	}

	@Test
	fun highlightingAgainKeepsTheNote() {
		val state = ReaderAnnotationState().note("/a", "mine").highlight("/a", "#222222")
		val mark = state.annotations.single()
		assertEquals("mine", mark.note)
		assertEquals("#222222", mark.color)
	}

	@Test
	fun anOldNoteOfUnknownEditionIsNeverReplaced() {
		val old = ReaderAnnotationState().note(null, "maybe from the other edition")
		assertEquals(
			listOf("maybe from the other edition", "mine"),
			old.note("/a", "mine").annotationsForEdition("book", "/a").map { it.note }
		)
		assertEquals(2, old.highlight("/a").annotations.size)
	}

	@Test
	fun clickingAMarkShowsTheNoteOfTheOpenEdition() {
		val marks = ReaderAnnotationState().note(null, "old").note("/a.epub", "note in a").note("/b.epub", "note in b")
		fun clickedNote(edition: String) = ReaderAnnotationReducer.onClicked(
			ReaderController(
				state = ReaderControllerState(
					publication = ReaderPublicationIdentity(
						bookId = "book", title = "Book", resourceHref = edition,
						kind = ReaderPublicationKind.Ebook, format = ReaderPublicationFormat.Epub
					),
					annotations = marks
				)
			),
			ReaderEngineEvent.AnnotationClicked(value = locator.cfi, index = 0, rangeCfi = null)
		).controller.state.annotationPopup?.note
		assertEquals("note in b", clickedNote("/b.epub"))
		assertEquals("old", clickedNote("/c.epub"))
	}

	@Test
	fun marksSavedBeforeEditionsWereRecordedStayVisibleAndRemovable() {
		val old = ReaderBookmarkState().toggle(null)
		assertTrue(old.isBookmarked("book", locator, "/a"))
		assertTrue(old.toggle("/a").bookmarks.isEmpty())
		assertEquals(1, ReaderAnnotationState().highlight(null).annotationsForEdition("book", "/a").size)
	}
}
