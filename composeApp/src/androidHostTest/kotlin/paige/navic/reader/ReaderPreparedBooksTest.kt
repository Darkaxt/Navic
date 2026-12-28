package paige.navic.reader

import com.russhwolf.settings.MapSettings
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test
import paige.navic.domain.manager.PreferenceManager
import paige.navic.domain.manager.forgetReaderPreparedEdition
import paige.navic.domain.manager.isReaderBookPrepared
import paige.navic.domain.manager.markReaderBookPrepared
import paige.navic.domain.manager.readerPreparationOrientations
import paige.navic.domain.manager.readerPreparedEditionKey
import paige.navic.domain.manager.readerPreparedOrientations
import paige.navic.domain.manager.recordReaderBookPrepared

/** #68: "Prepare pages" records each orientation per pagination-affecting settings. */
class ReaderPreparedBooksTest {
	private val landscape = ReaderPreparationOrientation.Landscape
	private val portrait = ReaderPreparationOrientation.Portrait

	@Test
	fun bothLayoutsNeedEveryOrientationUnlessTheReaderIsLocked() {
		val both = ReaderSettings(pageCacheLayouts = ReaderPageCacheLayouts.Both.persistedValue)
		assertEquals(setOf(landscape, portrait), readerPreparationOrientations(both, landscape))
		assertEquals(setOf(portrait), readerPreparationOrientations(ReaderSettings(), portrait))
		assertEquals(
			setOf(landscape),
			readerPreparationOrientations(both.copy(orientation = ReaderOrientationLockedLandscape), portrait)
		)
		assertEquals(
			setOf(portrait),
			readerPreparationOrientations(both.copy(orientation = ReaderOrientationPortrait), landscape)
		)
	}

	@Test
	fun theCheckMarkNeedsEveryOrientationAndGoesStaleWithPaginationSettings() {
		val preferences = PreferenceManager(MapSettings())
		val settings = ReaderSettings(
			fontSizePercent = 100,
			pageCacheLayouts = ReaderPageCacheLayouts.Both.persistedValue
		)
		preferences.readerPreparedBookIds = "book-1" // v1.5.0 bare entry carries no layout
		assertFalse(preferences.isReaderBookPrepared("book-1", settings, landscape))

		preferences.markReaderBookPrepared("book-1", settings, landscape)
		assertFalse(preferences.isReaderBookPrepared("book-1", settings, landscape))
		assertTrue(preferences.isReaderBookPrepared("book-1", settings.copy(pageCacheLayouts = "current"), landscape))

		preferences.markReaderBookPrepared("book-1", settings, portrait)
		assertTrue(preferences.isReaderBookPrepared("book-1", settings, portrait))
		assertFalse(preferences.isReaderBookPrepared("book-2", settings, portrait))

		// A non-pagination setting keeps the record; a font size change makes it stale.
		assertTrue(preferences.isReaderBookPrepared("book-1", settings.copy(fullscreen = false), landscape))
		val bigger = settings.copy(fontSizePercent = 120)
		assertFalse(preferences.isReaderBookPrepared("book-1", bigger, landscape))
		// Pages prepared at another bitmap quality are re-rendered (v1.6.4 tablet: stale check mark).
		assertFalse(preferences.isReaderBookPrepared("book-1", settings.copy(pageBitmapQuality = "50"), landscape))

		// Preparing under new settings drops the stale entries.
		preferences.markReaderBookPrepared("book-1", bigger, landscape)
		assertEquals(setOf(landscape), preferences.readerPreparedOrientations("book-1", bigger))
		assertEquals(emptySet(), preferences.readerPreparedOrientations("book-1", settings))
	}

	@Test
	fun theEditionPickerCanRecognizeALegacyBookRecordForTheSameSettings() {
		val preferences = PreferenceManager(MapSettings())
		val settings = ReaderSettings(pageCacheLayouts = "current", fontSizePercent = 100)
		preferences.markReaderBookPrepared("book-1", settings, landscape)
		assertFalse(preferences.isReaderBookPrepared("edition:a", settings, landscape))
		assertTrue(preferences.isReaderBookPrepared("edition:a", settings, landscape, legacyBookId = "book-1"))
		assertFalse(preferences.isReaderBookPrepared("edition:a", settings, landscape, legacyBookId = "book-2"))
		assertFalse(preferences.isReaderBookPrepared(
			"edition:a", settings.copy(fontSizePercent = 120), landscape, legacyBookId = "book-1"
		))
	}

	/** #70: the reader prepares the layout this returns in place, then finishes when it is null. */
	@Test
	fun recordingOneLayoutOfBothReportsTheOtherUntilBothArePrepared() {
		val preferences = PreferenceManager(MapSettings())
		preferences.setReaderDefaultSettings(ReaderSettings(pageCacheLayouts = ReaderPageCacheLayouts.Both.persistedValue))
		assertEquals(portrait, preferences.recordReaderBookPrepared("book-1", landscape))
		assertNull(preferences.recordReaderBookPrepared("book-1", portrait))
		assertTrue(preferences.isReaderBookPrepared("book-1", preferences.readerDefaultSettings(), landscape))

		preferences.setReaderDefaultSettings(ReaderSettings(pageCacheLayouts = "current"))
		assertNull(preferences.recordReaderBookPrepared("book-2", landscape))
	}

	@Test
	fun marksOfDifferentBooksWrittenAtTheSameTimeAreAllKeptAndAForgottenOneStaysForgotten() {
		val preferences = PreferenceManager(MapSettings())
		val settings = ReaderSettings()
		repeat(150) { preferences.markReaderBookPrepared("old-$it", settings, landscape) }
		val workers = listOf("a", "b").map { name ->
			thread { repeat(150) { preferences.markReaderBookPrepared("$name-$it", settings, landscape) } }
		} + thread { repeat(150) { preferences.forgetReaderPreparedEdition("old-$it", "old-$it") } }
		workers.forEach(Thread::join)
		repeat(150) {
			assertEquals(setOf(landscape), preferences.readerPreparedOrientations("a-$it", settings))
			assertEquals(setOf(landscape), preferences.readerPreparedOrientations("b-$it", settings))
			assertEquals(emptySet(), preferences.readerPreparedOrientations("old-$it", settings))
		}
	}

	@Test
	fun aReplacedEditionHasToBePreparedAgainInBothOrientationsAndOtherEditionsStay() {
		val preferences = PreferenceManager(MapSettings())
		val settings = ReaderSettings(pageCacheLayouts = ReaderPageCacheLayouts.Both.persistedValue)
		fun edition(resource: String) = readerPreparedEditionKey(
			"book-1", ReaderPublicationKind.Ebook, ReaderPublicationFormat.Epub, resource
		)
		val replaced = edition("/opds/books/book-1/resources/epub-1")
		val other = edition("/opds/books/book-1/resources/epub-2")
		for (key in listOf(replaced, other, "book-1", "book-2")) {
			preferences.markReaderBookPrepared(key, settings, landscape)
			preferences.markReaderBookPrepared(key, settings, portrait)
		}

		preferences.forgetReaderPreparedEdition(replaced, "book-1")

		assertFalse(preferences.isReaderBookPrepared(replaced, settings, landscape, legacyBookId = "book-1"))
		assertTrue(preferences.isReaderBookPrepared(other, settings, landscape))
		assertTrue(preferences.isReaderBookPrepared("book-2", settings, landscape))

		// Preparing only the current orientation again must not bring the other one back.
		preferences.markReaderBookPrepared(replaced, settings, landscape)
		assertEquals(setOf(landscape), preferences.readerPreparedOrientations(replaced, settings))
		assertFalse(preferences.isReaderBookPrepared(replaced, settings, landscape, legacyBookId = "book-1"))
	}
}
