package paige.navic.ui.screens.reader

import java.io.File
import java.nio.file.Files
import paige.navic.util.core.Logger

private const val ReaderPageRasterPurgeTag = "ReaderPageRasterPurge"

/**
 * Deletes every stored page raster, alias (stored on the manifest entry) and prepared/finished
 * book record for [publicationUrl] under [rasterRoot], leaving every other book untouched.
 * Serializes with any open [ReaderPageRasterCache] via [readerFrameRasterDisks]; without one, the
 * registry stays locked so that no cache opens on, or inherits, the unbounded disk used here.
 * A cache that is open now can't store this publication's pages any more: they show the old file.
 * Throws when a record can't be written; the pages then stay, with their records.
 */
internal fun purgeReaderPageRastersForPublication(
	rasterRoot: File,
	publicationUrl: String
): Int = purgeReaderPageRastersByHash(
	rasterRoot = rasterRoot,
	publicationHash = publicationUrl.readerPageRasterHash()
)

internal fun purgeReaderPageRastersByHash(
	rasterRoot: File,
	publicationHash: String
): Int {
	if (publicationHash.isBlank() || !rasterRoot.isDirectory || Files.isSymbolicLink(rasterRoot.toPath())) {
		return 0
	}
	val diskPath = rasterRoot.absoluteFile
	val disk = synchronized(readerFrameRasterDisks) {
		readerFrameRasterDisks[diskPath]?.also { it.frameCount++ }
			?: return purgeReaderPageRasterDisk(
				rasterRoot,
				publicationHash,
				ReaderPageRasterDisk(rasterRoot, Long.MAX_VALUE)
			)
	}
	return try {
		purgeReaderPageRasterDisk(rasterRoot, publicationHash, disk)
	} finally {
		synchronized(readerFrameRasterDisks) {
			disk.frameCount = (disk.frameCount - 1).coerceAtLeast(0)
			if (disk.frameCount == 0 && readerFrameRasterDisks[diskPath] === disk) {
				readerFrameRasterDisks.remove(diskPath)
			}
		}
	}
}

private fun purgeReaderPageRasterDisk(
	rasterRoot: File,
	publicationHash: String,
	disk: ReaderPageRasterDisk
): Int = synchronized(disk) {
	val allEntries = if (disk.initialized) {
		disk.entries.values.toList()
	} else {
		disk.manifest.read()
	}
	val discarded = allEntries.filter { entry -> entry.key.publicationHash == publicationHash }
	val retained = allEntries.filterNot { entry -> entry.key.publicationHash == publicationHash }
	val preparedBooks = rasterRoot.resolve(ReaderPageRasterPreparedBooksFileName)
	val finishedBooks = rasterRoot.resolve(ReaderPageRasterFinishedBooksFileName)
	val records = listOf(preparedBooks, finishedBooks).filter(File::isFile).associateWith(File::readBytes)
	try {
		prunePublicationLines(preparedBooks) { line -> line.startsWith("$publicationHash|") }
		prunePublicationLines(finishedBooks) { line -> line == publicationHash }
		if (discarded.isNotEmpty()) {
			check(disk.manifest.write(retained)) { "Pages of the replaced publication could not be removed" }
		}
	} catch (error: Throwable) {
		records.forEach { (file, bytes) -> readerPageRasterAtomicWrite(file) { output -> output.write(bytes) } }
		throw error
	}
	disk.markReplaced(publicationHash)
	if (discarded.isNotEmpty()) {
		val retainedFileNames = retained.mapTo(HashSet()) { entry -> entry.rasterFileName }
		discarded.forEach { entry ->
			if (entry.rasterFileName !in retainedFileNames) {
				rasterRoot.resolve(entry.rasterFileName).delete()
			}
		}
		if (disk.initialized) {
			disk.entries.clear()
			disk.entries.putAll(retained.associateBy { entry -> entry.key.digest })
			disk.revisions.keys.retainAll(disk.entries.keys)
		}
		Logger.i(
			ReaderPageRasterPurgeTag,
			"Purged replaced publication rasters publication=${publicationHash.take(12)} removed=${discarded.size}"
		)
	}
	discarded.size
}

private fun prunePublicationLines(file: File, shouldRemove: (String) -> Boolean) {
	if (!file.isFile) return
	val lines = file.readLines().map(String::trim).filter(String::isNotEmpty)
	val kept = lines.filterNot(shouldRemove)
	if (kept.size == lines.size) return
	val written = if (kept.isEmpty()) {
		file.delete()
	} else {
		readerPageRasterAtomicWrite(file) { output ->
			output.write(kept.joinToString(separator = "\n", postfix = "\n").encodeToByteArray())
		}
	}
	check(written) { "${file.name} could not be updated" }
}
