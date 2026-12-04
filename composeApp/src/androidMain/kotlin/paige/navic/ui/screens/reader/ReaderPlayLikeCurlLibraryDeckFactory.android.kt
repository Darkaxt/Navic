package paige.navic.ui.screens.reader

import karacken.curl.LandscapePageDeck
import karacken.curl.PageChange
import karacken.curl.PageDeck
import karacken.curl.PageImage
import karacken.curl.PortraitPageDeck

/**
 * Raster adapter keys for the Foliate ordinals within [radius] of the current ordinal. Portrait keys
 * are Foliate pages; landscape keys are the two leaf ordinals of each whole Foliate spread.
 */
private fun readerPlayLikeCurlWindowLeafOrdinals(
	orientation: ReaderPlayLikeCurlOrientation,
	currentOrdinal: Int,
	pageCount: Int,
	radius: Int
): List<Int> {
	require(pageCount > 0) { "PlayLikeCurl page count must be positive" }
	val boundedCurrent = currentOrdinal.coerceIn(0, pageCount - 1)
	val ordinals = (boundedCurrent - radius..boundedCurrent + radius)
		.map { ordinal -> ordinal.coerceIn(0, pageCount - 1) }
		.distinct()
	return when (orientation) {
		ReaderPlayLikeCurlOrientation.Portrait -> ordinals
		ReaderPlayLikeCurlOrientation.Landscape -> ordinals.flatMap { spread ->
			val readingFirst = readerPlayLikeCurlAnchorLeafOrdinal(orientation, spread)
			listOf(readingFirst, readingFirst + 1)
		}
	}
}

internal fun readerPlayLikeCurlLibraryDeckPageIndices(
	orientation: ReaderPlayLikeCurlOrientation,
	currentOrdinal: Int,
	pageCount: Int
): List<Int> = readerPlayLikeCurlWindowLeafOrdinals(
	orientation = orientation,
	currentOrdinal = currentOrdinal,
	pageCount = pageCount,
	radius = 1
)

internal fun readerPlayLikeCurlPreparedPageIndices(
	orientation: ReaderPlayLikeCurlOrientation,
	currentOrdinal: Int,
	pageCount: Int
): List<Int> = readerPlayLikeCurlWindowLeafOrdinals(
	orientation = orientation,
	currentOrdinal = currentOrdinal,
	pageCount = pageCount,
	radius = 2
)

/** Foliate destination of a committed turn: one page in portrait, one whole spread in landscape. */
internal fun readerPlayLikeCurlSettlementTargetOrdinal(
	currentOrdinal: Int,
	pageCount: Int,
	pageChange: PageChange
): Int? {
	require(pageCount > 0) { "PlayLikeCurl page count must be positive" }
	val boundedCurrent = currentOrdinal.coerceIn(0, pageCount - 1)
	val target = when (pageChange) {
		PageChange.PREVIOUS -> boundedCurrent - 1
		PageChange.NEXT -> boundedCurrent + 1
		PageChange.NONE -> return null
	}
	return target.takeIf { ordinal -> ordinal in 0 until pageCount }
}

internal fun <T : Any> readerPlayLikeCurlLibraryDeck(
	orientation: ReaderPlayLikeCurlOrientation,
	generationId: Long,
	currentOrdinal: Int,
	pageCount: Int,
	page: (generationId: Long, ordinal: Int) -> PageImage<T>
): PageDeck<T> {
	require(
		orientation == ReaderPlayLikeCurlOrientation.Portrait &&
			currentOrdinal in 1 until (pageCount - 1)
	) { "Boundary or landscape decks require an explicit filler resource" }
	return readerPlayLikeCurlLibraryDeck(
		orientation = orientation,
		generationId = generationId,
		currentOrdinal = currentOrdinal,
		pageCount = pageCount,
		readerDirection = ReaderPlayLikeCurlReaderDirection.Ltr,
		filler = { _, _, _, _, _ ->
			error("Compatibility overload admitted a partial deck")
		},
		page = page
	)
}

/**
 * Builds the curl deck around the Foliate ordinal [currentOrdinal]. [page] receives native leaf
 * ordinals: Foliate pages in portrait, `2 * spread + reading position` in landscape.
 */
internal fun <T : Any> readerPlayLikeCurlLibraryDeck(
	orientation: ReaderPlayLikeCurlOrientation,
	generationId: Long,
	currentOrdinal: Int,
	pageCount: Int,
	readerDirection: ReaderPlayLikeCurlReaderDirection,
	requireCompleteMaterial: Boolean = false,
	// The closed book before the first page: a real curl leaf that is never a Foliate ordinal.
	// Null (or a null page) keeps the background-only boundary filler.
	closedBook: (
		(
			generationId: Long,
			physicalLeaf: ReaderPlayLikeCurlPhysicalLeaf,
			fallbackOrdinal: Int
		) -> PageImage<T>?
	)? = null,
	filler: (
		generationId: Long,
		deckSlotRole: ReaderPlayLikeCurlDeckSlotRole,
		sourcePageIndex: Int,
		physicalLeaf: ReaderPlayLikeCurlPhysicalLeaf,
		fallbackOrdinal: Int
	) -> PageImage<T>,
	page: (generationId: Long, ordinal: Int) -> PageImage<T>
): PageDeck<T> {
	require(pageCount > 0) { "PlayLikeCurl page count must be positive" }
	val boundedCurrent = currentOrdinal.coerceIn(0, pageCount - 1)
	fun requireMaterial(image: PageImage<T>): PageImage<T> = image.also { resource ->
		if (requireCompleteMaterial) {
			check(resource.hasCompleteMaterial()) {
				"Production PlayLikeCurl deck page omitted presentation material"
			}
			check(resource.material.generationId == generationId) {
				"Production PlayLikeCurl material generation does not match the deck"
			}
		}
	}

	if (orientation == ReaderPlayLikeCurlOrientation.Portrait) {
		fun boundedPage(ordinal: Int): PageImage<T> =
			requireMaterial(page(generationId, ordinal.coerceIn(0, pageCount - 1)))
		val canTurnPrevious = boundedCurrent > 0
		val canTurnNext = boundedCurrent < pageCount - 1
		val closedBookPrevious = if (canTurnPrevious) {
			null
		} else {
			closedBook
				?.invoke(generationId, ReaderPlayLikeCurlPhysicalLeaf.Left, boundedCurrent)
				?.let(::requireMaterial)
		}
		val previous = if (canTurnPrevious) {
			boundedPage(boundedCurrent - 1)
		} else if (closedBookPrevious != null) {
			closedBookPrevious
		} else {
			requireMaterial(
				filler(
					generationId,
					ReaderPlayLikeCurlDeckSlotRole.Previous,
					boundedCurrent,
					ReaderPlayLikeCurlPhysicalLeaf.Left,
					boundedCurrent
				)
			).also { check(it.isFiller) }
		}
		val next = if (canTurnNext) {
			boundedPage(boundedCurrent + 1)
		} else {
			requireMaterial(
				filler(
					generationId,
					ReaderPlayLikeCurlDeckSlotRole.Next,
					boundedCurrent,
					ReaderPlayLikeCurlPhysicalLeaf.Right,
					boundedCurrent
				)
			).also { check(it.isFiller) }
		}
		return PortraitPageDeck(
			previous,
			boundedPage(boundedCurrent),
			next,
			canTurnPrevious || closedBookPrevious != null,
			canTurnNext
		)
	}

	val window = readerPlayLikeCurlVisualSpreadWindow(
		boundedCurrent,
		pageCount,
		readerDirection
	)
	fun slotPage(
		role: ReaderPlayLikeCurlDeckSlotRole,
		spread: ReaderPlayLikeCurlVisualSpread?,
		leaf: ReaderPlayLikeCurlPhysicalLeaf
	): PageImage<T> {
		if (spread != null) return requireMaterial(page(generationId, spread.leafOrdinal(leaf)))
		return requireMaterial(
			filler(
				generationId,
				role,
				window.current.sourcePageIndex,
				leaf,
				window.current.leafOrdinal(leaf)
			)
		).also { resource ->
			check(resource.isFiller) {
				"Missing physical leaves require background-only filler resources"
			}
		}
	}

	// Both closed-book leaves or neither: the turned leaf lands the cover's right half on the right.
	// Right-to-left books keep the filler (their closed book would be mirrored).
	val closedBookLeaves = if (
		window.previous == null &&
		readerDirection == ReaderPlayLikeCurlReaderDirection.Ltr &&
		closedBook != null
	) {
		val left = closedBook(
			generationId,
			ReaderPlayLikeCurlPhysicalLeaf.Left,
			window.current.leafOrdinal(ReaderPlayLikeCurlPhysicalLeaf.Left)
		)
		val right = closedBook(
			generationId,
			ReaderPlayLikeCurlPhysicalLeaf.Right,
			window.current.leafOrdinal(ReaderPlayLikeCurlPhysicalLeaf.Right)
		)
		if (left != null && right != null) requireMaterial(left) to requireMaterial(right) else null
	} else {
		null
	}
	val previousLeft = closedBookLeaves?.first ?: slotPage(
		ReaderPlayLikeCurlDeckSlotRole.Previous,
		window.previous,
		ReaderPlayLikeCurlPhysicalLeaf.Left
	)
	val previousRight = closedBookLeaves?.second ?: slotPage(
		ReaderPlayLikeCurlDeckSlotRole.Previous,
		window.previous,
		ReaderPlayLikeCurlPhysicalLeaf.Right
	)
	val currentLeft = slotPage(
		ReaderPlayLikeCurlDeckSlotRole.Current,
		window.current,
		ReaderPlayLikeCurlPhysicalLeaf.Left
	)
	val currentRight = slotPage(
		ReaderPlayLikeCurlDeckSlotRole.Current,
		window.current,
		ReaderPlayLikeCurlPhysicalLeaf.Right
	)
	val nextLeft = slotPage(
		ReaderPlayLikeCurlDeckSlotRole.Next,
		window.next,
		ReaderPlayLikeCurlPhysicalLeaf.Left
	)
	val nextRight = slotPage(
		ReaderPlayLikeCurlDeckSlotRole.Next,
		window.next,
		ReaderPlayLikeCurlPhysicalLeaf.Right
	)
	// The reading-first leaf identifies its whole spread when the curl settles.
	fun settlementPage(
		spread: ReaderPlayLikeCurlVisualSpread?,
		left: PageImage<T>,
		right: PageImage<T>,
		fallback: PageImage<T>
	): PageImage<T> {
		val present = spread ?: return fallback
		return when (present.logicalOrdinals.first()) {
			present.physicalLeftOrdinal -> left
			present.physicalRightOrdinal -> right
			else -> error("Settlement ordinal has no physical leaf")
		}
	}
	val currentSettlementPage = settlementPage(
		window.current,
		currentLeft,
		currentRight,
		currentLeft
	)
	return LandscapePageDeck(
		previousLeft,
		previousRight,
		currentLeft,
		currentRight,
		nextLeft,
		nextRight,
		window.previousAvailable || closedBookLeaves != null,
		window.nextAvailable,
		closedBookLeaves?.second ?: settlementPage(
			window.previous,
			previousLeft,
			previousRight,
			currentSettlementPage
		),
		currentSettlementPage,
		settlementPage(
			window.next,
			nextLeft,
			nextRight,
			currentSettlementPage
		)
	)
}

/**
 * A cased book's page block grows a device pixel every few spreads, so neighbouring rasters can
 * place their paper a pixel or two apart. One deck draws every leaf of a slot in one rectangle, so
 * near-equal leaves take the current spread's rectangle; anything further apart is a different
 * layout and stays as it is (the deck then refuses it).
 */
internal const val ReaderPlayLikeCurlDeckRectTolerancePx = 3

internal fun readerPlayLikeCurlAlignedDisplayRect(
	own: karacken.curl.PageDisplayRect,
	reference: karacken.curl.PageDisplayRect?,
	tolerancePx: Int = ReaderPlayLikeCurlDeckRectTolerancePx
): karacken.curl.PageDisplayRect {
	if (reference == null || reference == own) return own
	val near = kotlin.math.abs(own.leftPx - reference.leftPx) <= tolerancePx &&
		kotlin.math.abs(own.topPx - reference.topPx) <= tolerancePx &&
		kotlin.math.abs(own.rightPx - reference.rightPx) <= tolerancePx &&
		kotlin.math.abs(own.bottomPx - reference.bottomPx) <= tolerancePx
	return if (near) reference else own
}

/** Rebuilds of a deck that failed from the same prepared pages before the controller stops asking. */
internal const val ReaderPlayLikeCurlMaxDeckBuildRetries = 3
