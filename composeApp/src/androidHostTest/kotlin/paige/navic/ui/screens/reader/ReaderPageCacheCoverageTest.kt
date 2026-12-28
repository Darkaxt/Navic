package paige.navic.ui.screens.reader

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import paige.navic.reader.ReaderPageBitmapQuality
import paige.navic.reader.ReaderPreparationOrientation

class ReaderPageCacheCoverageTest {
	@Test
	fun countsDistinctPagesOfTheMostRecentlyUsedPagination() {
		val root = Files.createTempDirectory("coverage").toFile()
		try {
			val book = "book".readerPageRasterHash()
			val other = "other".readerPageRasterHash()
			val oldLayout = "old".readerPageRasterHash()
			val newLayout = "new".readerPageRasterHash()
			val entries = listOf(
				// Old pagination: three pages, used long ago.
				entry(book, oldLayout, ordinal = 0, pageCount = 300, lastAccess = 10L),
				entry(book, oldLayout, ordinal = 1, pageCount = 300, lastAccess = 11L),
				entry(book, oldLayout, ordinal = 2, pageCount = 300, lastAccess = 12L),
				// Current pagination: two pages, one in two qualities.
				entry(book, newLayout, ordinal = 0, pageCount = 200, lastAccess = 50L),
				entry(book, newLayout, ordinal = 0, pageCount = 200, lastAccess = 51L, quality = ReaderPageBitmapQuality.entries.last()),
				entry(book, newLayout, ordinal = 7, pageCount = 200, lastAccess = 52L),
				// Another book never counts.
				entry(other, newLayout, ordinal = 3, pageCount = 200, lastAccess = 99L)
			)
			ReaderPageRasterManifest(root).write(entries)

			assertEquals(ReaderPageCacheCoverage(cachedPages = 2, totalPages = 200), readerPageCacheCoverage(root, setOf(book)))
			assertEquals(1, ReaderPageCacheCoverage(cachedPages = 2, totalPages = 200).percent)
			assertEquals(ReaderPageCacheCoverage(cachedPages = 0, totalPages = 0), readerPageCacheCoverage(root, setOf("none")))
		} finally {
			root.deleteRecursively()
		}
	}

	@Test
	fun countsBothNamesOfTheLayoutInUse() {
		val root = Files.createTempDirectory("coverage-names").toFile()
		try {
			val book = "book".readerPageRasterHash()
			val live = entry(book, "navic-pagination-v1:1", ordinal = 0, pageCount = 4, lastAccess = 9L)
			val background = listOf(1, 2, 3).map { ordinal ->
				// A density of 1.5: background pages are measured in device pixels.
				val stored = entry(book, "2", ordinal = ordinal, pageCount = 4, lastAccess = 5L)
				stored.copy(
					key = stored.key.copy(viewportWidth = 1500, viewportHeight = 1200),
					issuedDigest = stored.key.copy(paginationHash = live.key.paginationHash).digest,
					aliasToken = "assets"
				)
			}
			val expected = ReaderPageCacheCoverage(cachedPages = 4, totalPages = 4)
			assertTrue(ReaderPageRasterManifest(root).write(background + live))
			assertEquals(expected, readerPageCacheCoverage(root, setOf(book)))
			assertTrue(ReaderPageRasterManifest(root).write(background + live.copy(lastAccessEpochMillis = 1L)))
			assertEquals(expected, readerPageCacheCoverage(root, setOf(book)))
		} finally {
			root.deleteRecursively()
		}
	}

	@Test
	fun twoPageLayoutsCountOnePreviewPerSpread() {
		val root = Files.createTempDirectory("coverage-spread").toFile()
		try {
			val book = "book".readerPageRasterHash()
			val layout = "spread".readerPageRasterHash()
			ReaderPageRasterManifest(root).write(
				listOf(0, 2, 4).map { ordinal -> entry(book, layout, ordinal = ordinal, pageCount = 10, lastAccess = 5L) }
			)
			assertEquals(ReaderPageCacheCoverage(cachedPages = 3, totalPages = 5), readerPageCacheCoverage(root, setOf(book)))
		} finally {
			root.deleteRecursively()
		}
	}

	@Test
	fun preparedEditionBadgeRequiresItsOwnMarkedRasterStillOnDisk() {
		val root = Files.createTempDirectory("edition-coverage").toFile()
		try {
			val prepared = "edition-a".readerPageRasterHash()
			val missing = "edition-b".readerPageRasterHash()
			val pagination = "layout".readerPageRasterHash()
			val landscape = ReaderPreparationOrientation.Landscape
			val quality = ReaderPageBitmapQuality.entries.first()
			val first = entry(prepared, pagination, ordinal = 0, pageCount = 1, lastAccess = 1L)
			val other = entry(missing, pagination, ordinal = 0, pageCount = 1, lastAccess = 1L)
			assertTrue(ReaderPageRasterManifest(root).write(listOf(first, other)))
			root.resolve(ReaderPageRasterPreparedBooksFileName).writeText(
				"$prepared|${landscape.persistedValue}|$pagination\n$missing|${landscape.persistedValue}|$pagination\n"
			)
			root.resolve(first.rasterFileName).writeBytes(ByteArray(first.byteSize.toInt()))

			assertEquals(setOf(quality), readerPageCacheCoverage(root, setOf(prepared)).preparedQualities[landscape])
			assertEquals(emptySet(), readerPageCacheCoverage(root, setOf(missing)).preparedQualities[landscape])
		} finally {
			root.deleteRecursively()
		}
	}

	private fun entry(
		publicationHash: String,
		paginationHash: String,
		ordinal: Int,
		pageCount: Int,
		lastAccess: Long,
		quality: ReaderPageBitmapQuality = ReaderPageBitmapQuality.entries.first()
	): ReaderPageRasterManifestEntry {
		val key = ReaderPageRasterKey(
			publicationHash = publicationHash,
			paginationHash = paginationHash,
			spineIndex = 1,
			hrefHash = "chapter".readerPageRasterHash(),
			chapterPageIndex = ordinal,
			visualPageOrdinal = ordinal,
			viewportWidth = 1000,
			viewportHeight = 800,
			layoutHash = "layout".readerPageRasterHash(),
			decorationHash = "decoration".readerPageRasterHash(),
			quality = quality,
			pageCount = pageCount
		)
		return ReaderPageRasterManifestEntry(
			key = key,
			rasterFileName = "${key.digest}.webp",
			byteSize = 100L,
			lastAccessEpochMillis = lastAccess,
			metadata = ReaderPageRasterMetadata(
				surfaceLeft = 0,
				surfaceTop = 0,
				surfaceRight = 1000,
				surfaceBottom = 800,
				fullLeafRect = null,
				leftLeafRect = null,
				gutterRect = null,
				rightLeafRect = null,
				reverseFaceColor = 0
			)
		)
	}
}
