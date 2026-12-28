package paige.navic.ui.screens.reader

import java.io.File
import java.nio.file.Files
import paige.navic.reader.ReaderBookPreparationPhase
import paige.navic.reader.ReaderBookPreparationProgress
import paige.navic.reader.ReaderPageBitmapQuality
import paige.navic.reader.ReaderPreparationOrientation

/** Superseded paginations kept per book, so reverting a setting or rotating back stays instant. */
internal const val ReaderPageRasterRetainedPreviousPaginations = 2

/** A finished book keeps its rasters this long after the last interaction, for a quick reread (#57). */
internal const val ReaderPageRasterFinishedBookGraceMillis = 2L * 24 * 60 * 60 * 1000

/** Finished books are tracked by publication hash, one per line, next to the manifest. */
internal const val ReaderPageRasterFinishedBooksFileName = "finished-books.txt"

internal val ReaderPageRasterFinishedBookPattern = Regex("[A-Za-z0-9_-]{1,128}")

/**
 * Books prepared with "Prepare pages" (#66, #68): one "publicationHash|orientation|paginationHash"
 * line per prepared orientation. Pagination fingerprints contain ':' ("navic-pagination-v1:<n>").
 */
internal const val ReaderPageRasterPreparedBooksFileName = "prepared-books.txt"

internal val ReaderPageRasterPreparedBookPattern =
	Regex("[A-Za-z0-9_-]{1,128}\\|(landscape|portrait)\\|[A-Za-z0-9_:-]{1,128}")

/** Back matter (notes, acknowledgements) should not keep a book from counting as finished. */
internal const val ReaderBookFinishedFraction = 0.97

internal fun readerBookFinished(visualPageOrdinal: Int, pageCount: Int): Boolean =
	pageCount > 0 &&
		visualPageOrdinal >= 0 &&
		visualPageOrdinal + 1 >= kotlin.math.ceil(pageCount * ReaderBookFinishedFraction).toInt()

internal data class ReaderBookRasterCoverage(
	val durableOrdinals: Set<Int> = emptySet(),
	val recorded: Boolean = false
) {
	fun toProgress(
		pageCount: Int,
		chapterRanges: List<ReaderPageRasterPreparedChapterRange>,
		orientation: ReaderPreparationOrientation?
	): ReaderBookPreparationProgress {
		val chapters = chapterRanges.filter { it.pageCount > 0 }
		return ReaderBookPreparationProgress(
			phase = if (recorded) ReaderBookPreparationPhase.Complete else ReaderBookPreparationPhase.Incomplete,
			preparedPages = durableOrdinals.size,
			plannedPages = pageCount,
			preparedChapters = chapters.count { chapter ->
				(chapter.startPageIndex until chapter.endPageIndexExclusive).all { it in durableOrdinals }
			},
			plannedChapters = chapters.size,
			orientation = orientation
		)
	}
}

internal fun File.isRegularRaster(expectedSize: Long): Boolean =
	isFile && !Files.isSymbolicLink(toPath()) && length() == expectedSize && expectedSize > 0L

internal fun readerDurableBookPageOrdinals(
	root: File,
	entries: Collection<ReaderPageRasterManifestEntry>,
	publicationHash: String,
	paginationHashes: Set<String>,
	quality: ReaderPageBitmapQuality,
	pageCount: Int
): Set<Int> = entries.asSequence().filter { entry ->
	val key = entry.key
	key.publicationHash == publicationHash && key.paginationHash in paginationHashes &&
		key.quality == quality && key.schemaVersion == ReaderPageRasterSchemaVersion &&
		key.pageCount == pageCount && key.visualPageOrdinal in 0 until pageCount &&
		root.resolve(entry.rasterFileName).isRegularRaster(entry.byteSize)
}.map { entry -> entry.key.visualPageOrdinal }.toSet()

// Frames can overlap during navigation and window replacement. Serialize the entire disk
// index, including startup cleanup, without sharing their bitmap ownership or callbacks.
internal class ReaderPageRasterDisk(root: File, val byteLimit: Long) {
	val manifest = ReaderPageRasterManifest(root)
	val entries = linkedMapOf<String, ReaderPageRasterManifestEntry>()
	val revisions = mutableMapOf<String, Long>()
	var nextRevision = 1L
	var initialized = false
	var frameCount = 0

	/** Replaced publications, each with the number of its purge; guarded by this disk's lock. */
	private val replaced = mutableMapOf<String, Long>()
	var purges = 0L
		private set

	fun markReplaced(publicationHash: String) {
		replaced[publicationHash] = ++purges
	}

	/** Whether a cache opened after [openedAtPurge] purges can still hold pages of the old file. */
	fun replacedSince(publicationHash: String, openedAtPurge: Long): Boolean =
		(replaced[publicationHash] ?: 0L) > openedAtPurge
}

internal val readerFrameRasterDisks = mutableMapOf<File, ReaderPageRasterDisk>()
