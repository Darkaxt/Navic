package paige.navic.ui.screens.reader

/**
 * One layout is stored under two pagination names: the planned one of pages captured from the live
 * reader, and the one the background renderer observed. The observed name can stay the same across
 * font changes, so a planned name never leads to another planned one. Main thread only.
 */
internal class ReaderPageRasterLayoutNames {
	private val observedByPlanned = linkedMapOf<String, MutableSet<String>>()

	fun link(planned: String, observed: String) {
		// The layout in use goes last: an observed name belongs to the planned one seen latest.
		val names = observedByPlanned.remove(planned) ?: mutableSetOf()
		if (observed != planned) names += observed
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
 * planned page is tried.
 */
internal fun readerStoredLayoutNames(
	entries: Collection<ReaderPageRasterManifestEntry>,
	newest: ReaderPageRasterKey
): Set<String> {
	val layout = entries.filter { entry ->
		entry.key.publicationHash == newest.publicationHash && entry.key.pageCount == newest.pageCount &&
			entry.key.viewportWidth == newest.viewportWidth && entry.key.viewportHeight == newest.viewportHeight
	}
	val observed = layout.filter { entry -> entry.issuedDigest != null }
	return layout.asSequence()
		.filter { entry -> entry.issuedDigest == null }
		.map { entry -> entry.key }
		.distinctBy { key -> key.profile }
		.map { planned ->
			observed.filter { entry ->
				entry.issuedDigest == entry.key.copy(
					paginationHash = planned.paginationHash,
					layoutHash = planned.layoutHash,
					decorationHash = planned.decorationHash
				).digest
			}.mapTo(mutableSetOf(planned.paginationHash)) { entry -> entry.key.paginationHash }
		}
		.filter { names -> newest.paginationHash in names }
		.fold(setOf(newest.paginationHash)) { known, names -> known + names }
}
