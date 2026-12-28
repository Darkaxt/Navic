package paige.navic.ui.screens.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import paige.navic.reader.ReaderPreparationOrientation
import paige.navic.reader.ReaderPublicationFormat
import paige.navic.reader.readerEpubPublicationAssetUrl
import paige.navic.reader.readerPageRasterStorageRoot
import paige.navic.ui.navigation.Screen

@Composable
actual fun rememberReaderPageCacheCoverage(
	destinations: List<Screen.Reader>,
	refreshKey: Any?
): ReaderPageCacheCoverage? {
	val context = LocalContext.current.applicationContext
	val publicationHashes = remember(destinations) {
		destinations
			.filter { destination -> destination.publicationFormat == ReaderPublicationFormat.Epub }
			.map { destination -> destination.readerEpubPublicationAssetUrl().readerPageRasterHash() }
			.toSet()
	}
	val coverage by produceState<ReaderPageCacheCoverage?>(null, publicationHashes, refreshKey) {
		value = if (publicationHashes.isEmpty()) {
			null
		} else {
			withContext(Dispatchers.IO) {
				runCatching {
					readerPageCacheCoverage(readerPageRasterStorageRoot(context), publicationHashes)
				}.getOrNull()
			}
		}
	}
	return coverage
}

/**
 * Pagination, layout and decoration fingerprints are computed in the page engine, so the layout the
 * book will open with is unknown here: count the most recently used pagination of these publications.
 */
internal fun readerPageCacheCoverage(root: File, publicationHashes: Set<String>): ReaderPageCacheCoverage {
	val entries = ReaderPageRasterManifest(root).read()
		.filter { entry -> entry.key.publicationHash in publicationHashes }
	val newest = entries.maxByOrNull { entry -> entry.lastAccessEpochMillis }?.key
		?: return ReaderPageCacheCoverage(cachedPages = 0, totalPages = 0)
	val names = readerStoredLayoutNames(entries, newest)
	val latest = entries.filter { entry ->
		entry.key.publicationHash == newest.publicationHash && entry.key.paginationHash in names &&
			entry.key.pageCount == newest.pageCount
	}
	val ordinals = latest.map { entry -> entry.key.visualPageOrdinal }.distinct()
	// Two-page layouts keep one preview per spread, every second page: the cached ordinals share
	// their parity there, while a one-page layout caches neighbouring pages.
	val step = if (ordinals.size > 1 && ordinals.all { it % 2 == ordinals.first() % 2 }) 2 else 1
	val pageCount = latest.maxOf { entry -> entry.key.pageCount }
	val totalPages = (pageCount + step - 1) / step
	val cachedPages = ordinals.size
	val publication = publicationHashes.singleOrNull()
	val preparedFile = root.resolve(ReaderPageRasterPreparedBooksFileName)
	val preparedQualities = if (publication != null &&
		preparedFile.isFile && !Files.isSymbolicLink(preparedFile.toPath())
	) {
		val marked = runCatching { preparedFile.readLines().toSet() }.getOrDefault(emptySet())
		ReaderPreparationOrientation.entries.associateWith { orientation ->
			entries.groupBy { entry -> entry.key.quality }.filterValues { sameQuality ->
				sameQuality.any { entry ->
					val path = root.resolve(entry.rasterFileName)
					"$publication|${orientation.persistedValue}|${entry.key.paginationHash}" in marked &&
						entry.key.schemaVersion == ReaderPageRasterSchemaVersion &&
						entry.byteSize > 0 && path.isFile && path.length() == entry.byteSize &&
						!Files.isSymbolicLink(path.toPath())
				}
			}.keys
		}
	} else {
		emptyMap()
	}
	return ReaderPageCacheCoverage(
		cachedPages = if (totalPages > 0) cachedPages.coerceAtMost(totalPages) else cachedPages,
		totalPages = totalPages,
		preparedQualities = preparedQualities
	)
}
