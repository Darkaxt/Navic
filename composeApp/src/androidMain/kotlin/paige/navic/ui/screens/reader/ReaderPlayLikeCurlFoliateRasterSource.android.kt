package paige.navic.ui.screens.reader

import android.graphics.Bitmap
import android.webkit.WebView
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import karacken.curl.PageDisplayRect
import paige.navic.reader.ReaderPageTurnLeafGeometry
import paige.navic.reader.ReaderPageTurnPixelRect
import paige.navic.util.core.Logger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

private const val ReaderPlayLikeCurlFoliateRasterSourceTag = "ReaderPlayLikeCurlFoliateRaster"

internal enum class ReaderPlayLikeCurlReaderDirection {
	Ltr,
	Rtl
}

internal enum class ReaderPlayLikeCurlFoliateLeaf {
	Full,
	Left,
	Right
}

internal fun readerPlayLikeCurlFillerFoliateLeaf(
	orientation: ReaderPlayLikeCurlOrientation,
	physicalLeaf: ReaderPlayLikeCurlPhysicalLeaf
): ReaderPlayLikeCurlFoliateLeaf = if (orientation == ReaderPlayLikeCurlOrientation.Portrait) {
	ReaderPlayLikeCurlFoliateLeaf.Full
} else {
	when (physicalLeaf) {
		ReaderPlayLikeCurlPhysicalLeaf.Left -> ReaderPlayLikeCurlFoliateLeaf.Left
		ReaderPlayLikeCurlPhysicalLeaf.Right -> ReaderPlayLikeCurlFoliateLeaf.Right
	}
}

internal data class ReaderPlayLikeCurlFoliatePageRequest(
	val logicalOrdinal: Int,
	val sourcePageIndex: Int,
	val leaf: ReaderPlayLikeCurlFoliateLeaf
)

internal data class ReaderPlayLikeCurlPhysicalRect(
	val left: Int,
	val top: Int,
	val right: Int,
	val bottom: Int
) {
	init {
		require(right >= left) { "Physical rectangle width must not be negative" }
		require(bottom > top) { "Physical rectangle height must be positive" }
	}

	val width: Int
		get() = right - left

	val height: Int
		get() = bottom - top

	fun asDisplayRect(): PageDisplayRect? = if (width > 0) {
		PageDisplayRect(left, top, right, bottom)
	} else {
		null
	}
}

internal data class ReaderPlayLikeCurlRasterLayout(
	val surfaceRectInWindow: ReaderPlayLikeCurlPhysicalRect,
	val fullLeafRect: ReaderPlayLikeCurlPhysicalRect?,
	val leftLeafRect: ReaderPlayLikeCurlPhysicalRect?,
	val gutterRect: ReaderPlayLikeCurlPhysicalRect?,
	val rightLeafRect: ReaderPlayLikeCurlPhysicalRect?,
	// The surface bitmap draws the book's case itself: no board strip beside the leaves.
	val carriesCase: Boolean = false
) {
	init {
		require(surfaceRectInWindow.width > 0)
		listOfNotNull(fullLeafRect, leftLeafRect, gutterRect, rightLeafRect).forEach { rect ->
			require(
				rect.left >= 0 &&
					rect.top >= 0 &&
					rect.right <= surfaceRectInWindow.width &&
					rect.bottom <= surfaceRectInWindow.height
			) { "Physical leaf geometry must fit the Foliate surface" }
		}
	}

	private fun physicalRect(leaf: ReaderPlayLikeCurlFoliateLeaf): ReaderPlayLikeCurlPhysicalRect? =
		when (leaf) {
			ReaderPlayLikeCurlFoliateLeaf.Full -> fullLeafRect
			ReaderPlayLikeCurlFoliateLeaf.Left -> leftLeafRect
			ReaderPlayLikeCurlFoliateLeaf.Right -> rightLeafRect
		}

	fun displayRect(leaf: ReaderPlayLikeCurlFoliateLeaf): PageDisplayRect? =
		physicalRect(leaf)?.asDisplayRect()

	/**
	 * The renderer's paper border around each leaf. A cased leaf's image already runs to its edges:
	 * a border there drew a bare paper line down the spine after every curl.
	 */
	val fixedBorderWidthPx: Int
		get() = if (carriesCase) 0 else 1

	fun displayRect(
		leaf: ReaderPlayLikeCurlFoliateLeaf,
		rendererLeftInWindow: Int,
		rendererTopInWindow: Int,
		rendererWidth: Int,
		rendererHeight: Int
	): PageDisplayRect? {
		if (rendererWidth <= 0 || rendererHeight <= 0) return null
		val rect = physicalRect(leaf) ?: return null
		val surfaceLeft = surfaceRectInWindow.left.toLong() - rendererLeftInWindow
		val surfaceTop = surfaceRectInWindow.top.toLong() - rendererTopInWindow
		val left = surfaceLeft + rect.left
		val top = surfaceTop + rect.top
		val right = surfaceLeft + rect.right
		val bottom = surfaceTop + rect.bottom
		if (
			left < 0L ||
			top < 0L ||
			right > rendererWidth.toLong() ||
			bottom > rendererHeight.toLong() ||
			right <= left ||
			bottom <= top
		) {
			return null
		}
		return PageDisplayRect(left.toInt(), top.toInt(), right.toInt(), bottom.toInt())
	}

	fun pageBackingRect(
		leaf: ReaderPlayLikeCurlFoliateLeaf,
		rendererLeftInWindow: Int,
		rendererTopInWindow: Int,
		rendererWidth: Int,
		rendererHeight: Int
	): PageDisplayRect? {
		if (carriesCase || rendererWidth <= 0 || rendererHeight <= 0) return null
		val page = physicalRect(leaf) ?: return null
		val surfaceWidth = surfaceRectInWindow.width
		val leftReveal = page.left
		val rightReveal = surfaceWidth - page.right
		val backing = when (leaf) {
			ReaderPlayLikeCurlFoliateLeaf.Full -> when {
				leftReveal > 0 && rightReveal == 0 ->
					ReaderPlayLikeCurlPhysicalRect(0, page.top, page.left, page.bottom)
				rightReveal > 0 && leftReveal == 0 ->
					ReaderPlayLikeCurlPhysicalRect(page.right, page.top, surfaceWidth, page.bottom)
				else -> null
			}
			ReaderPlayLikeCurlFoliateLeaf.Left -> if (leftReveal > 0) {
				ReaderPlayLikeCurlPhysicalRect(0, page.top, page.left, page.bottom)
			} else {
				null
			}
			ReaderPlayLikeCurlFoliateLeaf.Right -> if (rightReveal > 0) {
				ReaderPlayLikeCurlPhysicalRect(page.right, page.top, surfaceWidth, page.bottom)
			} else {
				null
			}
		} ?: return null
		val surfaceLeft = surfaceRectInWindow.left.toLong() - rendererLeftInWindow
		val surfaceTop = surfaceRectInWindow.top.toLong() - rendererTopInWindow
		val left = surfaceLeft + backing.left
		val top = surfaceTop + backing.top
		val right = surfaceLeft + backing.right
		val bottom = surfaceTop + backing.bottom
		if (
			left < 0L ||
			top < 0L ||
			right > rendererWidth.toLong() ||
			bottom > rendererHeight.toLong()
		) {
			return null
		}
		return PageDisplayRect(left.toInt(), top.toInt(), right.toInt(), bottom.toInt())
	}
}

internal data class ReaderPlayLikeCurlPageMaterial(
	val frontPaperColorArgb: Int,
	val reversePaperColorArgb: Int,
	val fixedBorderColorArgb: Int,
	val uncoveredBackgroundColorArgb: Int
) {
	init {
		listOf(
			frontPaperColorArgb,
			reversePaperColorArgb,
			fixedBorderColorArgb,
			uncoveredBackgroundColorArgb
		).forEach { colorArgb ->
			require((colorArgb ushr 24) == 0xFF) {
				"PlayLikeCurl page material colors must be opaque"
			}
		}
	}
}

private fun readerPlayLikeCurlDerivedMaterialColor(
	paperColorArgb: Int,
	contrastWeight: Int
): Int {
	require(contrastWeight in 1..254)
	val red = paperColorArgb ushr 16 and 0xFF
	val green = paperColorArgb ushr 8 and 0xFF
	val blue = paperColorArgb and 0xFF
	val luminance = (red * 299 + green * 587 + blue * 114) / 1_000
	val contrastTarget = if (luminance >= 128) 0 else 255
	fun blend(channel: Int): Int =
		(channel * (255 - contrastWeight) + contrastTarget * contrastWeight + 127) / 255
	return 0xFF000000.toInt() or
		(blend(red) shl 16) or
		(blend(green) shl 8) or
		blend(blue)
}

internal fun readerPlayLikeCurlPageMaterial(
	paperColorArgb: Int
) = ReaderPlayLikeCurlPageMaterial(
	frontPaperColorArgb = paperColorArgb,
	reversePaperColorArgb = readerPlayLikeCurlDerivedMaterialColor(paperColorArgb, 18),
	fixedBorderColorArgb = readerPlayLikeCurlDerivedMaterialColor(paperColorArgb, 48),
	uncoveredBackgroundColorArgb = paperColorArgb
)

internal data class ReaderPlayLikeCurlRasterImage(
	val bitmap: Bitmap,
	val paperColorArgb: Int,
	val layout: ReaderPlayLikeCurlRasterLayout,
	val leaf: ReaderPlayLikeCurlFoliateLeaf,
	val material: ReaderPlayLikeCurlPageMaterial = readerPlayLikeCurlPageMaterial(paperColorArgb)
) {
	init {
		require((paperColorArgb ushr 24) == 0xFF) {
			"PlayLikeCurl paper color must be opaque"
		}
		require(material.frontPaperColorArgb == paperColorArgb) {
			"PlayLikeCurl front paper material must match raster compositing"
		}
		requireNotNull(layout.displayRect(leaf)) {
			"PlayLikeCurl raster must have positive physical leaf placement"
		}
	}

	val displayRect: PageDisplayRect
		get() = checkNotNull(layout.displayRect(leaf))
}

internal fun readerPlayLikeCurlRasterLayout(
	geometry: ReaderPageTurnLeafGeometry,
	bitmapWidth: Int,
	bitmapHeight: Int,
	surfaceLeftInWindow: Int,
	surfaceTopInWindow: Int,
	surfaceRightInWindow: Int,
	surfaceBottomInWindow: Int
): ReaderPlayLikeCurlRasterLayout? {
	if (
		bitmapWidth <= 0 ||
		bitmapHeight <= 0 ||
		surfaceRightInWindow <= surfaceLeftInWindow ||
		surfaceBottomInWindow <= surfaceTopInWindow
	) {
		return null
	}
	val surface = ReaderPlayLikeCurlPhysicalRect(
		left = surfaceLeftInWindow,
		top = surfaceTopInWindow,
		right = surfaceRightInWindow,
		bottom = surfaceBottomInWindow
	)
	val surfaceWidth = surface.width
	val surfaceHeight = surface.height

	fun scaleBoundary(value: Int, sourceExtent: Int, targetExtent: Int): Int =
		((value.toLong() * targetExtent + sourceExtent / 2L) / sourceExtent).toInt()

	fun map(
		rect: ReaderPageTurnPixelRect?,
		allowZeroWidth: Boolean
	): ReaderPlayLikeCurlPhysicalRect? {
		if (rect == null) return null
		val validWidth = if (allowZeroWidth) rect.right >= rect.left else rect.right > rect.left
		if (
			rect.left < 0 ||
			rect.top < 0 ||
			rect.right > bitmapWidth ||
			rect.bottom > bitmapHeight ||
			!validWidth ||
			rect.bottom <= rect.top
		) {
			return null
		}
		val mapped = ReaderPlayLikeCurlPhysicalRect(
			left = scaleBoundary(rect.left, bitmapWidth, surfaceWidth),
			top = scaleBoundary(rect.top, bitmapHeight, surfaceHeight),
			right = scaleBoundary(rect.right, bitmapWidth, surfaceWidth),
			bottom = scaleBoundary(rect.bottom, bitmapHeight, surfaceHeight)
		)
		return mapped.takeIf { allowZeroWidth || it.width > 0 }
	}

	val full = map(geometry.fullLeafRect, allowZeroWidth = false)
	val left = map(geometry.leftLeafRect, allowZeroWidth = false)
	val gutter = map(geometry.gutterRect, allowZeroWidth = true)
	val right = map(geometry.rightLeafRect, allowZeroWidth = false)
	if (full == null && left == null && right == null) return null
	return ReaderPlayLikeCurlRasterLayout(
		surfaceRectInWindow = surface,
		fullLeafRect = full,
		leftLeafRect = left,
		gutterRect = gutter,
		rightLeafRect = right,
		carriesCase = geometry.carriesCase
	)
}

/** Foliate ordinals index whole snapshots: one portrait page or one landscape spread. */
internal fun readerPlayLikeCurlSourcePageIndex(
	foliateOrdinal: Int,
	pageCount: Int
): Int {
	require(pageCount > 0) { "Foliate page count must be positive" }
	return foliateOrdinal.coerceIn(0, pageCount - 1)
}

/**
 * Resolves a native leaf ordinal (raster adapter key) to its Foliate snapshot and leaf.
 * [pageCount] counts Foliate ordinals, i.e. whole spreads in landscape.
 */
internal fun readerPlayLikeCurlFoliatePageRequest(
	orientation: ReaderPlayLikeCurlOrientation,
	readerDirection: ReaderPlayLikeCurlReaderDirection,
	logicalOrdinal: Int,
	pageCount: Int
): ReaderPlayLikeCurlFoliatePageRequest {
	require(pageCount > 0) { "Foliate page count must be positive" }
	val boundedOrdinal = logicalOrdinal.coerceIn(
		0,
		readerPlayLikeCurlLeafOrdinalCount(orientation, pageCount) - 1
	)
	if (orientation == ReaderPlayLikeCurlOrientation.Portrait) {
		return ReaderPlayLikeCurlFoliatePageRequest(
			logicalOrdinal = boundedOrdinal,
			sourcePageIndex = boundedOrdinal,
			leaf = ReaderPlayLikeCurlFoliateLeaf.Full
		)
	}

	val slot = readerPlayLikeCurlSpreadSlot(
		logicalOrdinal = boundedOrdinal,
		pageCount = pageCount,
		readerDirection = readerDirection
	)
	return ReaderPlayLikeCurlFoliatePageRequest(
		logicalOrdinal = boundedOrdinal,
		sourcePageIndex = slot.sourcePageIndex,
		leaf = when (slot.physicalLeaf) {
			ReaderPlayLikeCurlPhysicalLeaf.Left -> ReaderPlayLikeCurlFoliateLeaf.Left
			ReaderPlayLikeCurlPhysicalLeaf.Right -> ReaderPlayLikeCurlFoliateLeaf.Right
		}
	)
}

internal fun readerPlayLikeCurlProtectedSourcePageIndices(
	profile: ReaderPlayLikeCurlRasterProfile,
	logicalOrdinals: List<Int>
): Set<Int> = logicalOrdinals.mapTo(linkedSetOf()) { ordinal ->
	readerPlayLikeCurlFoliatePageRequest(
		orientation = profile.orientation,
		readerDirection = profile.readerDirection,
		logicalOrdinal = ordinal,
		pageCount = profile.pageCount
	).sourcePageIndex
}

internal fun readerPlayLikeCurlQaMissIsEligible(
	request: ReaderPlayLikeCurlFoliatePageRequest,
	targetLogicalOrdinal: Int?
): Boolean = targetLogicalOrdinal == null || request.logicalOrdinal == targetLogicalOrdinal

internal fun readerPlayLikeCurlFoliateLeafRect(
	geometry: ReaderPageTurnLeafGeometry,
	leaf: ReaderPlayLikeCurlFoliateLeaf
): ReaderPageTurnPixelRect? = when (leaf) {
	ReaderPlayLikeCurlFoliateLeaf.Full -> geometry.fullLeafRect
	ReaderPlayLikeCurlFoliateLeaf.Left -> geometry.leftLeafRect
	ReaderPlayLikeCurlFoliateLeaf.Right -> geometry.rightLeafRect
}

private fun readerPlayLikeCurlCopyOpaqueLeaf(
	source: Bitmap,
	sourceRect: ReaderPageTurnPixelRect
): Bitmap {
	val cropped = Bitmap.createBitmap(
		source,
		sourceRect.left,
		sourceRect.top,
		sourceRect.width,
		sourceRect.height
	)
	val target = if (cropped === source || cropped.config != Bitmap.Config.ARGB_8888) {
		try {
			checkNotNull(cropped.copy(Bitmap.Config.ARGB_8888, false))
		} finally {
			if (cropped !== source) cropped.recycle()
		}
	} else {
		cropped
	}
	target.setHasAlpha(false)
	target.setPremultiplied(true)
	return target
}

private fun readerPlayLikeCurlFlattenLeafOverPaper(
	source: Bitmap,
	sourceRect: ReaderPageTurnPixelRect,
	paperColorArgb: Int
): Bitmap {
	val width = sourceRect.width
	val height = sourceRect.height
	val pixels = IntArray(width * height)
	source.getPixels(
		pixels,
		0,
		width,
		sourceRect.left,
		sourceRect.top,
		width,
		height
	)
	val paperRed = paperColorArgb ushr 16 and 0xff
	val paperGreen = paperColorArgb ushr 8 and 0xff
	val paperBlue = paperColorArgb and 0xff
	pixels.indices.forEach { index ->
		val color = pixels[index]
		val alpha = color ushr 24
		if (alpha < 0xff) {
			val inverseAlpha = 0xff - alpha
			val red = ((color ushr 16 and 0xff) * alpha + paperRed * inverseAlpha + 127) / 255
			val green = ((color ushr 8 and 0xff) * alpha + paperGreen * inverseAlpha + 127) / 255
			val blue = ((color and 0xff) * alpha + paperBlue * inverseAlpha + 127) / 255
			pixels[index] = -0x1000000 or (red shl 16) or (green shl 8) or blue
		}
	}
	return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { target ->
		target.setPixels(pixels, 0, width, 0, 0, width, height)
		target.setHasAlpha(false)
		target.setPremultiplied(true)
	}
}

/**
 * Task 8: the back of a turning leaf is the reverse of the same leaf, its own paper and marks
 * (the #58 split paper: every paper layer, no text), mirrored by the renderer. Kept at half the
 * leaf's resolution beside the leaf bitmap; pages without a split paper keep the flat reverse.
 */
internal object ReaderPlayLikeCurlReversePapers {
	private val reverses = java.util.WeakHashMap<Bitmap, Bitmap>()

	private class Pending(
		val leaf: java.lang.ref.WeakReference<Bitmap>,
		val sourceWidth: Int,
		val sourceHeight: Int,
		val sourceRect: ReaderPageTurnPixelRect,
		val paperColorArgb: Int
	)

	// Leaves cut from a source whose paper reference was not known yet, by source bitmap.
	private val pending = java.util.WeakHashMap<Bitmap, MutableList<Pending>>()

	@Synchronized
	fun attach(leaf: Bitmap, reverse: Bitmap) {
		reverses[leaf] = reverse
	}

	/** Builds the reverse of [leaf] cut from [source], now or once the source's paper is known. */
	fun prepare(source: Bitmap, leaf: Bitmap, sourceRect: ReaderPageTurnPixelRect, paperColorArgb: Int) {
		val reference = synchronized(this) {
			ReaderPagePaperRegistry.referenceFor(source) ?: run {
				pending.getOrPut(source) { mutableListOf() } += Pending(
					java.lang.ref.WeakReference(leaf),
					source.width,
					source.height,
					sourceRect,
					paperColorArgb
				)
				null
			}
		} ?: return
		readerPlayLikeCurlReversePaper(reference, source.width, source.height, sourceRect, paperColorArgb)
			?.let { reverse -> attach(leaf, reverse) }
	}

	/** [source] just received its paper reference: leaves already cut from it get their reverse. */
	fun onReferenceAttached(source: Bitmap) {
		val waiting = synchronized(this) { pending.remove(source) } ?: return
		val reference = ReaderPagePaperRegistry.referenceFor(source) ?: return
		for (entry in waiting) {
			val leaf = entry.leaf.get()?.takeUnless { it.isRecycled } ?: continue
			readerPlayLikeCurlReversePaper(
				reference,
				entry.sourceWidth,
				entry.sourceHeight,
				entry.sourceRect,
				entry.paperColorArgb
			)?.let { reverse -> attach(leaf, reverse) }
		}
	}

	/** A copy the caller owns (the renderer recycles what it is given), or null. */
	@Synchronized
	fun copyFor(leaf: Bitmap): Bitmap? =
		reverses[leaf]?.takeUnless { it.isRecycled }?.let { runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() }
}

/**
 * The book's case around the leaves, for the curl to draw behind them: the curl's SurfaceView
 * punches through the window, so the WebView's own case cannot show through. Kept per leaf at half
 * resolution from the whole-screen capture the leaf was cut from (both leaves of a spread share it).
 */
internal object ReaderPlayLikeCurlCaseBackdrops {
	private val backdrops = java.util.WeakHashMap<Bitmap, Bitmap>()
	private val bySource = java.util.WeakHashMap<Bitmap, Bitmap>()

	fun prepare(source: Bitmap, leaf: Bitmap) {
		val existing = synchronized(this) { bySource[source]?.takeUnless { it.isRecycled } }
		val backdrop = existing ?: runCatching {
			Bitmap.createScaledBitmap(
				source,
				(source.width / 2).coerceAtLeast(1),
				(source.height / 2).coerceAtLeast(1),
				true
			).let { scaled ->
				if (scaled !== source && scaled.config == Bitmap.Config.ARGB_8888) scaled
				else checkNotNull(scaled.copy(Bitmap.Config.ARGB_8888, false))
			}.also { it.setHasAlpha(false) }
		}.getOrNull() ?: return
		synchronized(this) {
			bySource[source] = backdrop
			backdrops[leaf] = backdrop
		}
	}

	/** The backdrop shared by [leaf]'s spread, for identity checks; null when it has none. */
	@Synchronized
	fun of(leaf: Bitmap): Bitmap? = backdrops[leaf]?.takeUnless { it.isRecycled }

	/** A copy the caller owns (the renderer recycles what it is given), or null. */
	@Synchronized
	fun copyFor(leaf: Bitmap): Bitmap? =
		of(leaf)?.let { runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() }
}

private const val ReaderPlayLikeCurlReversePaperTag = "ReaderCurlReversePaper"

private fun readerPlayLikeCurlReversePaper(
	reference: ReaderPagePaperReference,
	sourceWidth: Int,
	sourceHeight: Int,
	sourceRect: ReaderPageTurnPixelRect,
	paperColorArgb: Int
): Bitmap? {
	val paper = ReaderPagePaperStore.current()?.load(reference.paperKey) ?: run {
		Logger.i(ReaderPlayLikeCurlReversePaperTag, "paper missing key=${reference.paperKey}")
		return null
	}
	if (paper.width != sourceWidth || paper.height != sourceHeight || paper.isRecycled) {
		Logger.i(
			ReaderPlayLikeCurlReversePaperTag,
			"paper size ${paper.width}x${paper.height} != leaf source ${sourceWidth}x$sourceHeight"
		)
		return null
	}
	return runCatching {
		val full = readerPlayLikeCurlFlattenLeafOverPaper(paper, sourceRect, paperColorArgb)
		val width = (full.width / 2).coerceAtLeast(1)
		val height = (full.height / 2).coerceAtLeast(1)
		val half = Bitmap.createScaledBitmap(full, width, height, true)
		if (half !== full) full.recycle()
		half
	}.getOrNull()
}

/**
 * Converts one retained Foliate snapshot into a PlayLikeCurl-owned independent page bitmap.
 * The retained snapshot is always released before this function returns.
 */
internal fun readerPlayLikeCurlCopyRetainedFoliateLeaf(
	snapshot: ReaderPageSlideSnapshot,
	leaf: ReaderPlayLikeCurlFoliateLeaf,
	cutMask: Bitmap? = null
): ReaderPlayLikeCurlRasterImage? = try {
	val sourceRect = readerPlayLikeCurlFoliateLeafRect(snapshot.leafGeometry, leaf)
		?.takeIf { rect ->
			rect.left >= 0 &&
				rect.top >= 0 &&
				rect.right <= snapshot.bitmap.width &&
				rect.bottom <= snapshot.bitmap.height &&
				rect.width > 0 &&
				rect.height > 0
		}
		?: return null
	if (snapshot.bitmap.isRecycled) return null
	val surfaceRect = snapshot.surfaceRectInWindow
	val layout = readerPlayLikeCurlRasterLayout(
		geometry = snapshot.leafGeometry,
		bitmapWidth = snapshot.bitmap.width,
		bitmapHeight = snapshot.bitmap.height,
		surfaceLeftInWindow = surfaceRect.left,
		surfaceTopInWindow = surfaceRect.top,
		surfaceRightInWindow = surfaceRect.right,
		surfaceBottomInWindow = surfaceRect.bottom
	) ?: return null
	if (layout.displayRect(leaf) == null) return null

	val paperColorArgb = snapshot.reverseFaceColor
	val material = readerPlayLikeCurlPageMaterial(paperColorArgb)
	val opaque = if (snapshot.bitmap.hasAlpha()) {
		readerPlayLikeCurlFlattenLeafOverPaper(snapshot.bitmap, sourceRect, paperColorArgb)
	} else {
		readerPlayLikeCurlCopyOpaqueLeaf(snapshot.bitmap, sourceRect)
	}
	// Before the reverse paper and backdrop are keyed on the leaf bitmap.
	val target = cutMask?.let { readerPlayLikeCurlMarkCuts(opaque, it) } ?: opaque
	ReaderPlayLikeCurlReversePapers.prepare(snapshot.bitmap, target, sourceRect, paperColorArgb)
	if (layout.carriesCase) ReaderPlayLikeCurlCaseBackdrops.prepare(snapshot.bitmap, target)
	ReaderPlayLikeCurlRasterImage(
		bitmap = target,
		paperColorArgb = paperColorArgb,
		layout = layout,
		leaf = leaf,
		material = material
	)
} finally {
	snapshot.release()
}

private data class ReaderPlayLikeCurlRasterResolverInputs(
	val webView: WebView,
	val reference: ReaderPageSlideSnapshot
)

/**
 * Production raster loader. It resolves decoded snapshots first, then durable rasters. Foliate
 * capture is requested only after both sources miss while the publication fence remains current.
 */
internal class ReaderPlayLikeCurlFoliateRasterLoader(
	private val bundleSource: ReaderPageTurnBundleSource,
	private val profile: ReaderPlayLikeCurlRasterProfile,
	private val webViewProvider: () -> WebView?,
	private val referenceSnapshotProvider: (
		ReaderPlayLikeCurlFoliatePageRequest
	) -> ReaderPageSlideSnapshot?,
	private val diagnostics: ReaderPageRuntimeDiagnostics? = null,
	private val qaFaultRegistry: ReaderPageQaFaultRegistry? = null,
	private val qaMissTargetOrdinalProvider: () -> Int? = { null },
	private val onMissingRaster: (Int) -> Unit = {},
	private val onQaMissingRaster: (
		Int,
		ReaderPageQaFaultCorrelation
	) -> Unit = { pageIndex, _ -> onMissingRaster(pageIndex) },
	private val copyDispatcher: CoroutineDispatcher = Dispatchers.Default
) : ReaderPlayLikeCurlRasterLoader<ReaderPlayLikeCurlRasterImage> {
	private val transitionKind = when (profile.orientation) {
		ReaderPlayLikeCurlOrientation.Portrait -> ReaderPageTurnTransitionKind.PortraitSlide
		ReaderPlayLikeCurlOrientation.Landscape -> ReaderPageTurnTransitionKind.LandscapeSpreadSlide
	}
	private val fallbackRasterRequestEpochs = AtomicLong()
	private val leafOrdinalCount =
		readerPlayLikeCurlLeafOrdinalCount(profile.orientation, profile.pageCount)

	override suspend fun load(key: ReaderPlayLikeCurlRasterKey): ReaderPlayLikeCurlRasterImage? {
		if (key.profile != profile || key.pageIndex !in 0 until leafOrdinalCount) return null
		if (consumeQaMiss(key)) return null
		val request = pageRequest(key.pageIndex)
		val snapshot = resolve(request, key.publicationFence::isCurrent)
		if (snapshot == null) {
			withContext(Dispatchers.Main.immediate) {
				if (
					key.missingRasterPolicy ==
						ReaderPlayLikeCurlMissingRasterPolicy.RequestRepair &&
					key.publicationFence.isCurrent()
				) {
					onMissingRaster(request.sourcePageIndex)
					Logger.w(
						ReaderPlayLikeCurlFoliateRasterSourceTag,
						"Missing Foliate raster logical=${request.logicalOrdinal} " +
							"source=${request.sourcePageIndex} leaf=${request.leaf} " +
							"profileGeneration=${profile.rasterGeneration} " +
							"activeGeneration=${bundleSource.currentGeneration()} " +
							"cached=${bundleSource.cachedSnapshotPageIndices(transitionKind)}"
					)
				}
			}
			return null
		}
		var snapshotConsumed = false
		var cutMask: Bitmap? = null
		return try {
			cutMask = readerPlayLikeCurlFoliateLeafRect(snapshot.leafGeometry, request.leaf)?.let { rect ->
				ReaderPlayLikeCurlCutMasks.fetch(
					webView = withContext(Dispatchers.Main.immediate) { webViewProvider() },
					ordinal = request.sourcePageIndex,
					leaf = request.leaf,
					width = (rect.width / 2).coerceAtLeast(1),
					height = (rect.height / 2).coerceAtLeast(1)
				)
			}
			withContext(copyDispatcher) {
				snapshotConsumed = true
				readerPlayLikeCurlCopyRetainedFoliateLeaf(snapshot, request.leaf, cutMask)
			}
		} finally {
			cutMask?.recycle()
			if (!snapshotConsumed) snapshot.release()
		}
	}

	internal suspend fun consumeQaMiss(key: ReaderPlayLikeCurlRasterKey): Boolean {
		if (
			key.profile != profile ||
			key.pageIndex !in 0 until leafOrdinalCount ||
			key.missingRasterPolicy == ReaderPlayLikeCurlMissingRasterPolicy.CacheOnly
		) {
			return false
		}
		val registry = qaFaultRegistry ?: return false
		return withContext(Dispatchers.Main.immediate) {
			val request = pageRequest(key.pageIndex)
			if (
				!key.publicationFence.isCurrent() ||
				!readerPlayLikeCurlQaMissIsEligible(
					request,
					qaMissTargetOrdinalProvider()?.let { foliateOrdinal ->
						readerPlayLikeCurlAnchorLeafOrdinal(profile.orientation, foliateOrdinal)
					}
				) ||
				!registry.hasQueued(ReaderPageQaFault.MissNextRasterLoad)
			) {
				return@withContext false
			}
			val diagnosticOperation = diagnostics?.startOperation(
				rasterGeneration = profile.rasterGeneration,
				ordinal = request.sourcePageIndex
			)
			val rasterRequestEpoch = diagnosticOperation?.attempt
				?: fallbackRasterRequestEpochs.incrementAndGet()
			registry.consumeAndApply(
				ReaderPageQaFault.MissNextRasterLoad,
				ReaderPageQaFaultOperationContext(
					rasterRequestEpoch = rasterRequestEpoch
				)
			)?.also { applied ->
				val directCorrelation = applied.correlation()
				diagnosticOperation?.let { operation ->
					diagnostics.rasterAcquisition(
						operation = operation,
						source = ReaderPageRasterAcquisitionSource.PersistentHydration,
						trigger = ReaderPageRasterAcquisitionTrigger.WorkingSetRefill,
						result = ReaderPageRasterAcquisitionResult.Miss,
						qaFaultCorrelation = directCorrelation
					)
				}
				onQaMissingRaster(
					request.sourcePageIndex,
					directCorrelation.withRelation(
						ReaderPageQaFaultRelation.Recovery
					)
				)
			} != null
		}
	}

	suspend fun hydratePersistent(
		logicalOrdinal: Int,
		isStillCurrent: () -> Boolean
	): Boolean {
		if (logicalOrdinal !in 0 until leafOrdinalCount) return false
		val snapshot = resolve(pageRequest(logicalOrdinal), isStillCurrent) ?: return false
		snapshot.release()
		return true
	}

	private fun pageRequest(logicalOrdinal: Int) = readerPlayLikeCurlFoliatePageRequest(
		orientation = profile.orientation,
		readerDirection = profile.readerDirection,
		logicalOrdinal = logicalOrdinal,
		pageCount = profile.pageCount
	)

	private suspend fun resolve(
		request: ReaderPlayLikeCurlFoliatePageRequest,
		isStillCurrent: () -> Boolean
	): ReaderPageSlideSnapshot? {
		val inputs = resolverInputs(request, isStillCurrent) ?: return null
		return try {
			bundleSource.resolveSnapshot(
				webView = inputs.webView,
				pageIndex = request.sourcePageIndex,
				kind = transitionKind,
				reference = inputs.reference,
				publicationFence = isStillCurrent
			)
		} finally {
			inputs.reference.release()
		}
	}

	private suspend fun resolverInputs(
		request: ReaderPlayLikeCurlFoliatePageRequest,
		isStillCurrent: () -> Boolean
	): ReaderPlayLikeCurlRasterResolverInputs? =
		withContext(Dispatchers.Main.immediate) {
			if (!isStillCurrent()) return@withContext null
			val webView = webViewProvider()?.takeIf { it.isAttachedToWindow }
				?: return@withContext null
			val reference = referenceSnapshotProvider(request)
				?: return@withContext null
			suspendCancellableCoroutine { continuation ->
				continuation.resume(
					ReaderPlayLikeCurlRasterResolverInputs(webView, reference),
					onCancellation = { _, undelivered, _ ->
						undelivered.reference.release()
					}
				)
			}
		}
}

/**
 * The back-cover colour the WebView paints in the strips beside the pages
 * (`readerReadableCoverTintChannels`), so the curl's uncovered background matches them instead
 * of showing paper during a turn. The settled strip is a gradient whose body runs from the
 * `middle` stop (4% text colour, 82% alpha) to the `edge` stop (14% text colour, 90% alpha); the
 * flat curl colour is that body's midpoint over the paper, so the hand-off shows no shade step
 * (#72). Null without a tint.
 */
internal fun readerPlayLikeCurlBackCoverColorArgb(tint: String?, paperColorArgb: Int): Int? {
	val hex = tint?.trim()?.takeIf { value -> ReaderPlayLikeCurlCoverTintPattern.matches(value) }
		?: return null
	val rgb = hex.substring(1).toInt(16)
	val red = (rgb ushr 16 and 0xFF) / 255.0
	val green = (rgb ushr 8 and 0xFF) / 255.0
	val blue = (rgb and 0xFF) / 255.0
	val maximum = maxOf(red, green, blue)
	val minimum = minOf(red, green, blue)
	val delta = maximum - minimum
	val hue = when {
		delta <= 0.0 -> 0.0
		maximum == red -> ((green - blue) / delta + (if (green < blue) 6.0 else 0.0)) / 6.0
		maximum == green -> ((blue - red) / delta + 2.0) / 6.0
		else -> ((red - green) / delta + 4.0) / 6.0
	}
	val sourceLightness = (maximum + minimum) / 2.0
	val sourceSaturation =
		if (delta <= 0.0) 0.0 else delta / (1.0 - kotlin.math.abs(2.0 * sourceLightness - 1.0))
	val lightness = sourceLightness.coerceIn(0.14, 0.62)
	val saturation = sourceSaturation.coerceAtMost(0.72)
	val q = if (lightness < 0.5) {
		lightness * (1 + saturation)
	} else {
		lightness + saturation - lightness * saturation
	}
	val p = 2 * lightness - q
	fun hueChannel(value: Double): Double {
		var t = value
		if (t < 0) t += 1
		if (t > 1) t -= 1
		return when {
			t < 1.0 / 6 -> p + (q - p) * 6 * t
			t < 1.0 / 2 -> q
			t < 2.0 / 3 -> p + (q - p) * (2.0 / 3 - t) * 6
			else -> p
		}
	}
	val paperLuminance = 0.2126 * (paperColorArgb ushr 16 and 0xFF) +
		0.7152 * (paperColorArgb ushr 8 and 0xFF) + 0.0722 * (paperColorArgb and 0xFF)
	// The theme's text colour: dark ink on light paper, light ink on dark themes.
	val ink = if (paperLuminance >= 128) 0xFF261B10.toInt() else 0xFFF2F0EA.toInt()
	fun channel(cover: Double, shift: Int): Int {
		val paper = paperColorArgb ushr shift and 0xFF
		val text = ink ushr shift and 0xFF
		val body = cover * 255 * (1 - BackCoverBodyInkWeight) + text * BackCoverBodyInkWeight
		return kotlin.math.round(body * BackCoverBodyAlpha + paper * (1 - BackCoverBodyAlpha))
			.toInt().coerceIn(0, 255)
	}
	return 0xFF000000.toInt() or
		(channel(hueChannel(hue + 1.0 / 3), 16) shl 16) or
		(channel(hueChannel(hue), 8) shl 8) or
		channel(hueChannel(hue - 1.0 / 3), 0)
}

private val ReaderPlayLikeCurlCoverTintPattern = Regex("^#[0-9a-fA-F]{6}$")
private const val BackCoverBodyInkWeight = 0.09
private const val BackCoverBodyAlpha = 0.86
