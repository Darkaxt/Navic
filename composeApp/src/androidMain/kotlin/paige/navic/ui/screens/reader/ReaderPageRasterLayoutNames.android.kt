package paige.navic.ui.screens.reader

/**
 * One layout is stored under two pagination names: the planned one of pages captured from the live
 * reader, and the one the background renderer observed. The observed name can stay the same across
 * font changes, so a planned name never leads to another planned one. Main thread only.
 */
internal class ReaderPageRasterLayoutNames {
	private val observedByPlanned = linkedMapOf<String, MutableSet<String>>()

	fun link(planned: String, observed: String) {
		if (observed == planned) return
		// The layout in use goes last: an observed name belongs to the planned one seen latest.
		val names = observedByPlanned.remove(planned) ?: mutableSetOf()
		names += observed
		observedByPlanned[planned] = names
	}

	fun namesOf(name: String): Set<String> {
		val planned = name.takeIf { it in observedByPlanned }
			?: observedByPlanned.entries.lastOrNull { (_, observed) -> name in observed }?.key
			?: return setOf(name)
		return observedByPlanned.getValue(planned) + planned
	}
}

/**
 * The same link read back from disk, for the book page's count: a background page keeps the digest
 * of the planned key it serves. Planned keys also vary with the place in the book, so every stored
 * planned page is tried. Planned pages keep their viewport in CSS pixels, background pages in
 * device pixels.
 */
internal fun readerStoredLayoutNames(
	entries: Collection<ReaderPageRasterManifestEntry>,
	newest: ReaderPageRasterKey
): Set<String> {
	val (planned, observed) = entries
		.filter { it.key.publicationHash == newest.publicationHash && it.key.pageCount == newest.pageCount }
		.partition { entry -> entry.issuedDigest == null }
	return planned.asSequence()
		.map { entry -> entry.key }
		.distinctBy { key -> Triple(key.profile, key.viewportWidth, key.viewportHeight) }
		.mapNotNull { key ->
			observed.firstOrNull { entry ->
				entry.issuedDigest == entry.key.copy(
					paginationHash = key.paginationHash,
					layoutHash = key.layoutHash,
					decorationHash = key.decorationHash,
					viewportWidth = key.viewportWidth,
					viewportHeight = key.viewportHeight
				).digest
			}?.let { entry -> setOf(key.paginationHash, entry.key.paginationHash) }
		}
		.filter { names -> newest.paginationHash in names }
		.fold(setOf(newest.paginationHash)) { known, names -> known + names }
}
