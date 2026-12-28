package paige.navic.ui.screens.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.WeakHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import paige.navic.reader.readerPageRasterStorageRoot
import paige.navic.util.core.Logger

/*
 * #58: paper/text split page rasters. Every paper layer multiplies over the text, so a captured
 * page is C = P * (1 - a + a * t) per channel: P is the paper alone (text hidden), a is the text
 * coverage and t = foreground / background. A page is stored as A8 coverage plus a reference to a
 * shared paper capture; pages the model cannot reproduce (images, coloured text) stay full PNGs.
 * Decoding rebuilds an ordinary ARGB bitmap, so decks, curl rendering and validation are unchanged.
 */

private const val ReaderPaperSplitTag = "ReaderPaperSplit"
private val ReaderPaperSplitMagic = byteArrayOf('N'.code.toByte(), 'V'.code.toByte(), 'P'.code.toByte(), 'S'.code.toByte())
private const val ReaderPaperSplitFormatVersion = 1

/** Above this the split is rejected and the page keeps its full PNG. */
internal const val ReaderPaperSplitMaximumPixelError = 24
internal const val ReaderPaperSplitMaximumErrorFractionDenominator = 2000

internal data class ReaderPagePaperReference(
	val paperKey: String,
	val foreground: Int,
	val background: Int
)

private fun channel(color: Int, shift: Int): Int = (color ushr shift) and 0xFF

// Light text on a dark theme gives t > 1: the paper layers multiply it all the same, so the model
// holds and t must not be capped at 1 (that left every dark-theme page as a full PNG).
internal fun readerPaperSplitTint(foreground: Int, background: Int): DoubleArray =
	DoubleArray(3) { index ->
		val shift = intArrayOf(16, 8, 0)[index]
		val bg = channel(background, shift)
		if (bg == 0) 1.0 else channel(foreground, shift).toDouble() / bg
	}

/** Per channel, per coverage: the factor (x256) the paper is multiplied by. */
internal class ReaderPaperSplitRecomposer(foreground: Int, background: Int) {
	private val tint = readerPaperSplitTint(foreground, background)
	private val factors = Array(3) { index ->
		IntArray(256) { alpha ->
			val a = alpha / 255.0
			((1.0 - a + a * tint[index]) * 256.0).roundToInt()
		}
	}
	val weights = DoubleArray(3) { 1.0 - tint[it] }
	val weightSquares = weights.sumOf { it * it }

	fun pixel(paper: Int, alpha: Int): Int {
		val r = (channel(paper, 16) * factors[0][alpha] + 128) shr 8
		val g = (channel(paper, 8) * factors[1][alpha] + 128) shr 8
		val b = (channel(paper, 0) * factors[2][alpha] + 128) shr 8
		return (0xFF shl 24) or (r.coerceAtMost(255) shl 16) or (g.coerceAtMost(255) shl 8) or b.coerceAtMost(255)
	}

	/** Least-squares coverage across the three channels: (1 - C/P) = a * (1 - t). */
	fun coverage(composite: Int, paper: Int): Int {
		if (weightSquares <= 1e-6) return 0
		val numerator = term(composite, paper, 16, weights[0]) +
			term(composite, paper, 8, weights[1]) +
			term(composite, paper, 0, weights[2])
		return (numerator / weightSquares * 255.0).roundToInt().coerceIn(0, 255)
	}

	private fun term(composite: Int, paper: Int, shift: Int, weight: Double): Double {
		val paperChannel = channel(paper, shift)
		if (paperChannel == 0) return 0.0
		return (1.0 - channel(composite, shift).toDouble() / paperChannel) * weight
	}
}

private fun readerPaperSplitPixelError(a: Int, b: Int): Int =
	maxOf(
		abs(channel(a, 16) - channel(b, 16)),
		abs(channel(a, 8) - channel(b, 8)),
		abs(channel(a, 0) - channel(b, 0))
	)

/**
 * Writes the split encoding of one page, row by row. Returns false (output must be discarded) when
 * the coverage model cannot reproduce the page within [ReaderPaperSplitMaximumPixelError].
 */
internal fun readerPaperSplitEncode(
	width: Int,
	height: Int,
	reference: ReaderPagePaperReference,
	compositeRow: (y: Int, row: IntArray) -> Unit,
	paperRow: (y: Int, row: IntArray) -> Unit,
	output: OutputStream
): Boolean {
	val recomposer = ReaderPaperSplitRecomposer(reference.foreground, reference.background)
	val data = DataOutputStream(output)
	data.write(ReaderPaperSplitMagic)
	data.writeByte(ReaderPaperSplitFormatVersion)
	data.writeInt(width)
	data.writeInt(height)
	data.writeInt(reference.foreground)
	data.writeInt(reference.background)
	data.writeUTF(reference.paperKey)
	data.flush()
	val deflater = Deflater(Deflater.BEST_SPEED)
	val compressed = DeflaterOutputStream(output, deflater, 64 * 1024)
	val composite = IntArray(width)
	val paper = IntArray(width)
	val alpha = ByteArray(width)
	val allowedErrors = width.toLong() * height / ReaderPaperSplitMaximumErrorFractionDenominator
	var errors = 0L
	try {
		for (y in 0 until height) {
			compositeRow(y, composite)
			paperRow(y, paper)
			for (x in 0 until width) {
				val coverage = recomposer.coverage(composite[x], paper[x])
				alpha[x] = coverage.toByte()
				val error = readerPaperSplitPixelError(recomposer.pixel(paper[x], coverage), composite[x])
				if (error > ReaderPaperSplitMaximumPixelError) {
					errors += 1
					if (error > ReaderPaperSplitMaximumPixelError * 2 || errors > allowedErrors) return false
				}
			}
			compressed.write(alpha)
		}
		compressed.finish()
		compressed.flush()
		return true
	} finally {
		deflater.end()
	}
}

internal class ReaderPaperSplitHeader(
	val width: Int,
	val height: Int,
	val reference: ReaderPagePaperReference
)

/** Reads the header, or returns null when [input] is not a split raster (it is then a PNG). */
internal fun readerPaperSplitReadHeader(input: InputStream): ReaderPaperSplitHeader? {
	val data = DataInputStream(input)
	val magic = ByteArray(ReaderPaperSplitMagic.size)
	if (data.read(magic) != magic.size || !magic.contentEquals(ReaderPaperSplitMagic)) return null
	if (data.readUnsignedByte() != ReaderPaperSplitFormatVersion) return null
	val width = data.readInt()
	val height = data.readInt()
	val foreground = data.readInt()
	val background = data.readInt()
	val paperKey = data.readUTF()
	if (width <= 0 || height <= 0 || !readerPaperSplitKeyIsValid(paperKey)) return null
	return ReaderPaperSplitHeader(width, height, ReaderPagePaperReference(paperKey, foreground, background))
}

/** Rebuilds the page row by row from the coverage stream that follows the header. */
internal fun readerPaperSplitDecodeRows(
	header: ReaderPaperSplitHeader,
	input: InputStream,
	paperRow: (y: Int, row: IntArray) -> Unit,
	outputRow: (y: Int, row: IntArray) -> Unit
): Boolean {
	val recomposer = ReaderPaperSplitRecomposer(header.reference.foreground, header.reference.background)
	val coverage = DataInputStream(InflaterInputStream(input, java.util.zip.Inflater(), 64 * 1024))
	val alpha = ByteArray(header.width)
	val paper = IntArray(header.width)
	val row = IntArray(header.width)
	for (y in 0 until header.height) {
		coverage.readFully(alpha)
		paperRow(y, paper)
		for (x in 0 until header.width) {
			row[x] = recomposer.pixel(paper[x], alpha[x].toInt() and 0xFF)
		}
		outputRow(y, row)
	}
	return true
}

private val ReaderPaperSplitKeyPattern = Regex("""[0-9a-f]{1,32}-[0-9]{1,5}\.[0-9]{1,5}\.[0-9]{1,5}x[0-9]{1,5}""")

internal fun readerPaperSplitKeyIsValid(key: String): Boolean = ReaderPaperSplitKeyPattern.matches(key)

internal fun readerPaperSplitKey(
	fingerprint: String,
	captureLeft: Int,
	captureTop: Int,
	width: Int,
	height: Int
): String? = "$fingerprint-$captureLeft.$captureTop.${width}x$height".takeIf(::readerPaperSplitKeyIsValid)

internal class ReaderPaperSplitDescription(
	val fingerprint: String,
	val foreground: Int,
	val background: Int
)

/** Parses `{fingerprint, foreground, background}` (CSS `rgb(r, g, b)`) from a JSON-string result. */
internal fun readerPaperSplitDescription(encoded: String?): ReaderPaperSplitDescription? {
	val text = encoded?.replace("\\\"", "\"") ?: return null
	val fingerprint = Regex(""""fingerprint":"([0-9a-f]{1,32})"""").find(text)?.groupValues?.get(1)
		?: return null
	fun color(key: String): Int? {
		val css = Regex(""""$key":"rgba?\(([^)]*)\)"""").find(text)?.groupValues?.get(1) ?: return null
		val values = css.split(',').map { it.trim().toDoubleOrNull() ?: return null }
		if (values.size !in 3..4 || (values.size == 4 && values[3] != 1.0)) return null
		val parts = values.take(3).map { it.roundToInt() }
		if (parts.any { it !in 0..255 }) return null
		return (0xFF shl 24) or (parts[0] shl 16) or (parts[1] shl 8) or parts[2]
	}
	val foreground = color("foreground") ?: return null
	val background = color("background") ?: return null
	return ReaderPaperSplitDescription(fingerprint, foreground, background)
}

/** Passive captures carry their paper reference to the cache codec without changing raster types. */
internal object ReaderPagePaperRegistry {
	private val references = WeakHashMap<Bitmap, ReaderPagePaperReference>()

	@Synchronized
	fun attach(bitmap: Bitmap, reference: ReaderPagePaperReference) {
		references[bitmap] = reference
	}

	@Synchronized
	fun referenceFor(bitmap: Bitmap): ReaderPagePaperReference? = references[bitmap]

	// Diagnostics only: bitmaps rebuilt from a split file (a copy of one is not tracked).
	private val splitDecoded = WeakHashMap<Bitmap, Unit>()

	@Synchronized
	fun markSplitDecoded(bitmap: Bitmap) {
		splitDecoded[bitmap] = Unit
	}

	@Synchronized
	fun isSplitDecoded(bitmap: Bitmap): Boolean = splitDecoded.containsKey(bitmap)
}

// Papers no cached page references are deleted beyond this many; the newest stay regardless, since
// a paper is adopted before the page that references it is committed.
private const val ReaderPagePaperMaximumStoredPapers = 48
private const val ReaderPagePaperDecodedPapers = 3
private const val ReaderPagePaperSavers = 2

// A full page PNG costs about as much as the paper PNG it waits for, and several times the storage.
private const val ReaderPagePaperSaveWaitMillis = 10_000L

/**
 * Papers [prune] may delete: those no cached split page references, oldest first, never the
 * [keepNewest] most recent. Paper books get a paper per page (its grain and crop follow the page),
 * so a plain count cap deleted papers that cached pages still needed and those pages stopped decoding.
 */
internal fun readerPagePaperPruneVictims(
	papers: List<File>,
	referenced: Set<String>,
	keepNewest: Int = ReaderPagePaperMaximumStoredPapers
): List<File> {
	if (papers.size <= keepNewest) return emptyList()
	return papers.sortedByDescending(File::lastModified)
		.drop(keepNewest)
		.filter { it.name.removeSuffix(".png") !in referenced }
}

/** The paper keys referenced by the split page rasters stored directly under [rasterRoot]. */
internal fun readerPagePaperReferencedKeys(rasterRoot: File): Set<String> =
	rasterRoot.listFiles().orEmpty().filter(File::isFile).mapNotNullTo(HashSet()) { file ->
		runCatching {
			file.inputStream().buffered(1024).use(::readerPaperSplitReadHeader)?.reference?.paperKey
		}.getOrNull()
	}

private val ReaderPaperPngSignature = byteArrayOf(
	0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(),
	0x0D, 0x0A, 0x1A, 0x0A
)

internal fun readerPaperFileIsValidPng(file: File): Boolean {
	if (!file.isFile || file.length() < ReaderPaperPngSignature.size) return false
	return runCatching {
		file.inputStream().use { input ->
			val header = ByteArray(ReaderPaperPngSignature.size)
			input.read(header) == header.size && header.contentEquals(ReaderPaperPngSignature)
		}
	}.getOrDefault(false)
}

/**
 * Disk-backed paper cache state machine, generic over the decoded image type so host tests can
 * exercise compression failures, rename failures, corrupt pre-existing files and save races.
 */
internal class ReaderPagePaperPersistence<T : Any>(
	val root: File,
	private val executor: java.util.concurrent.Executor,
	private val writePng: (T, OutputStream) -> Boolean,
	private val decodeFile: (File) -> T?,
	private val renameFile: (File, File) -> Boolean = { source, target -> source.renameTo(target) },
	private val onPruneDeleted: (String) -> Unit = {}
) {
	private val decoded = LinkedHashMap<String, T>(8, 0.75f, true)
	private val persisted = HashSet<String>()
	private val pendingSaves = HashMap<String, CountDownLatch>()

	internal fun file(key: String) = File(root, "$key.png")

	@Synchronized
	fun contains(key: String): Boolean {
		if (decoded.containsKey(key)) return true
		return checkValidPersistedLocked(key)
	}

	/** True only when [key] has a valid PNG file committed in place on disk. */
	@Synchronized
	fun isPersisted(key: String): Boolean {
		if (key in persisted) {
			val target = file(key)
			if (target.isFile && target.length() >= ReaderPaperPngSignature.size) return true
			persisted.remove(key)
		}
		return checkValidPersistedLocked(key)
	}

	private fun checkValidPersistedLocked(key: String): Boolean {
		val target = file(key)
		if (!target.exists()) return false
		if (readerPaperFileIsValidPng(target)) {
			persisted.add(key)
			return true
		}
		target.delete()
		persisted.remove(key)
		return false
	}

	/** Keeps [paper] decoded for immediate use and persists it in the background. */
	fun adopt(key: String, paper: T) {
		val saveFinished = CountDownLatch(1)
		synchronized(this) {
			remember(key, paper)
			pendingSaves[key] = saveFinished
		}
		executor.execute {
			val saved = runCatching { persistToDisk(key, paper) }
				.onFailure { Logger.w(ReaderPaperSplitTag, "Paper save failed ${it.javaClass.simpleName}") }
				.getOrDefault(false)
			if (!saved) {
				synchronized(this) {
					if (decoded[key] === paper) decoded.remove(key)
					persisted.remove(key)
				}
			}
			synchronized(this) { if (pendingSaves[key] === saveFinished) pendingSaves.remove(key) }
			saveFinished.countDown()
		}
	}

	/**
	 * Waits for a save of [key] that is still running, so a page captured together with its own
	 * paper can be stored split. Never call it on the main thread.
	 */
	fun awaitPersisted(key: String, timeoutMillis: Long): Boolean {
		val pending = synchronized(this) { pendingSaves[key] }
		pending?.await(timeoutMillis, TimeUnit.MILLISECONDS)
		return isPersisted(key)
	}

	internal fun persistToDisk(key: String, paper: T): Boolean {
		root.mkdirs()
		val target = file(key)
		if (target.exists()) {
			if (readerPaperFileIsValidPng(target)) {
				synchronized(this) { persisted.add(key) }
				prune()
				return true
			}
			target.delete()
		}
		val temporary = File(root, "$key.${System.nanoTime()}.tmp")
		return try {
			val compressed = FileOutputStream(temporary).use { writePng(paper, it) }
			if (!compressed || !readerPaperFileIsValidPng(temporary)) {
				temporary.delete()
				Logger.w(ReaderPaperSplitTag, "Paper compress failed key=$key")
				return false
			}
			if (target.exists() && !readerPaperFileIsValidPng(target)) target.delete()
			if (!renameFile(temporary, target) || !readerPaperFileIsValidPng(target)) {
				temporary.delete()
				if (target.exists() && !readerPaperFileIsValidPng(target)) target.delete()
				Logger.w(ReaderPaperSplitTag, "Paper rename failed key=$key")
				return false
			}
			synchronized(this) { persisted.add(key) }
			prune()
			true
		} catch (error: Throwable) {
			temporary.delete()
			throw error
		}
	}

	@Synchronized
	fun load(key: String): T? {
		decoded[key]?.let { return it }
		val target = file(key)
		if (!target.isFile) return null
		if (!readerPaperFileIsValidPng(target)) {
			target.delete()
			persisted.remove(key)
			return null
		}
		val bitmap = decodeFile(target)
		if (bitmap == null) {
			target.delete()
			persisted.remove(key)
			return null
		}
		persisted.add(key)
		remember(key, bitmap)
		return bitmap
	}

	/** Returns the decoded paper only when its PNG is already written and renamed on disk. */
	@Synchronized
	fun loadPersisted(key: String): T? {
		if (!isPersisted(key)) return null
		return load(key)
	}

	private fun remember(key: String, bitmap: T) {
		decoded[key] = bitmap
		// Evicted papers are left to the garbage collector: another thread may still read their rows.
		while (decoded.size > ReaderPagePaperDecodedPapers) decoded.remove(decoded.keys.first())
	}

	// Saver threads only, one prune at a time. Scanning the cached pages costs a header read each,
	// so the next scan waits until another ReaderPagePaperMaximumStoredPapers papers have arrived.
	private val pruneLock = Any()
	private var pruneAbove = ReaderPagePaperMaximumStoredPapers

	private fun prune() = synchronized(pruneLock) {
		val papers = root.listFiles().orEmpty().filter { it.name.endsWith(".png") }
		if (papers.size <= pruneAbove) return@synchronized
		val rasterRoot = root.parentFile ?: return@synchronized
		val victims = readerPagePaperPruneVictims(papers, readerPagePaperReferencedKeys(rasterRoot))
		var deleted = 0
		for (victim in victims) {
			if (victim.delete()) {
				deleted += 1
				val victimKey = victim.name.removeSuffix(".png")
				synchronized(this@ReaderPagePaperPersistence) { persisted.remove(victimKey) }
				onPruneDeleted(victimKey)
			}
		}
		pruneAbove = papers.size - deleted + ReaderPagePaperMaximumStoredPapers
		Logger.i(ReaderPaperSplitTag, "Paper prune papers=${papers.size} deleted=$deleted next=$pruneAbove")
	}
}

/** Shared paper captures, stored once under the page raster cache (`paper/`). */
internal class ReaderPagePaperStore(private val root: File) {
	// Bounded background savers: every page adopts its own paper, and one saver (a paper PNG every
	// ~4 s on the emulator) fell behind whole-book caching (a page every ~2.6 s), queueing bitmaps.
	private val saver = java.util.concurrent.Executors.newFixedThreadPool(ReaderPagePaperSavers) { runnable ->
		Thread(runnable, "ReaderPaperSave").apply { isDaemon = true }
	}
	private val persistence = ReaderPagePaperPersistence(
		root = root,
		executor = saver,
		writePng = { paper: Bitmap, output -> paper.compress(Bitmap.CompressFormat.PNG, 100, output) },
		decodeFile = { file -> BitmapFactory.decodeFile(file.path) }
	)

	fun contains(key: String): Boolean = persistence.contains(key)

	fun isPersisted(key: String): Boolean = persistence.isPersisted(key)

	/** Keeps [paper] decoded for immediate use and persists it in the background. */
	fun adopt(key: String, paper: Bitmap) = persistence.adopt(key, paper)

	fun load(key: String): Bitmap? = persistence.load(key)

	/** Returns the paper only when its PNG has been written and renamed into place on disk. */
	fun loadPersisted(key: String): Bitmap? = persistence.loadPersisted(key)

	fun awaitPersisted(key: String): Boolean =
		persistence.awaitPersisted(key, ReaderPagePaperSaveWaitMillis)

	companion object {
		private var shared: ReaderPagePaperStore? = null

		@Synchronized
		fun current(): ReaderPagePaperStore? = shared

		@Synchronized
		fun of(context: Context): ReaderPagePaperStore {
			val root = readerPageRasterStorageRoot(context.applicationContext).resolve("paper")
			shared?.takeIf { it.root == root }?.let { return it }
			return ReaderPagePaperStore(root).also { shared = it }
		}
	}
}

/**
 * Page snapshots are a crop (and usually a downscale) of the passive capture. The paper gets the
 * identical crop and scale once per paper variant, and the snapshot is tagged with that paper.
 */
internal fun readerPaperSplitCarry(
	reference: ReaderPagePaperReference,
	target: Bitmap,
	left: Int,
	top: Int,
	width: Int,
	height: Int
) {
	val papers = ReaderPagePaperStore.current() ?: return
	val key = readerPaperSplitKey(
		reference.paperKey.substringBefore('-'),
		left,
		top,
		target.width,
		target.height
	) ?: return
	if (!papers.contains(key)) {
		val full = papers.load(reference.paperKey) ?: return
		if (left < 0 || top < 0 || left + width > full.width || top + height > full.height) return
		val derived = runCatching {
			val cropped = Bitmap.createBitmap(full, left, top, width, height)
			if (cropped.width == target.width && cropped.height == target.height) {
				cropped
			} else {
				Bitmap.createScaledBitmap(cropped, target.width, target.height, true).also { scaled ->
					if (scaled !== cropped && cropped !== full) cropped.recycle()
				}
			}
		}.getOrNull() ?: return
		papers.adopt(key, derived)
	}
	ReaderPagePaperRegistry.attach(target, reference.copy(paperKey = key))
}

/** Page raster codec: split encoding when the capture carries a paper reference, PNG otherwise. */
internal class ReaderSplitPageRasterCodec(
	private val papers: ReaderPagePaperStore
) : ReaderPageRasterCodec<Bitmap> {
	override fun encode(value: Bitmap, target: File): Boolean {
		val reference = ReaderPagePaperRegistry.referenceFor(value)
		val paper = reference
			?.takeIf { papers.awaitPersisted(it.paperKey) }
			?.let { papers.loadPersisted(it.paperKey) }
		if (reference != null && paper != null && paper.width == value.width && paper.height == value.height) {
			val split = runCatching {
				BufferedOutputStream(FileOutputStream(target)).use { output ->
					readerPaperSplitEncode(
						width = value.width,
						height = value.height,
						reference = reference,
						compositeRow = { y, row -> value.getPixels(row, 0, value.width, 0, y, value.width, 1) },
						paperRow = { y, row -> paper.getPixels(row, 0, paper.width, 0, y, paper.width, 1) },
						output = output
					)
				}
			}.getOrDefault(false)
			Logger.i(
				ReaderPaperSplitTag,
				"Page raster encoded split=$split bytes=${if (split) target.length() else 0} " +
					"size=${value.width}x${value.height}"
			)
			if (split) return true
		} else {
			Logger.i(
				ReaderPaperSplitTag,
				"Page raster encoded split=false reference=${reference != null} paper=${paper != null}"
			)
		}
		return ReaderAndroidPageRasterCodec.encode(value, target)
	}

	override fun decode(source: File): Bitmap? {
		BufferedInputStream(source.inputStream(), 64 * 1024).use { input ->
			input.mark(1024)
			val header = runCatching { readerPaperSplitReadHeader(input) }.getOrNull()
			if (header == null) {
				input.reset()
				return BitmapFactory.decodeStream(input)
			}
			val paper = papers.load(header.reference.paperKey) ?: return null
			if (paper.width != header.width || paper.height != header.height) return null
			val bitmap = Bitmap.createBitmap(header.width, header.height, Bitmap.Config.ARGB_8888)
			val decoded = runCatching {
				readerPaperSplitDecodeRows(
					header = header,
					input = input,
					paperRow = { y, row -> paper.getPixels(row, 0, paper.width, 0, y, paper.width, 1) },
					outputRow = { y, row -> bitmap.setPixels(row, 0, header.width, 0, y, header.width, 1) }
				)
			}.getOrDefault(false)
			if (!decoded) {
				bitmap.recycle()
				return null
			}
			ReaderPagePaperRegistry.markSplitDecoded(bitmap)
			ReaderPagePaperRegistry.attach(bitmap, header.reference)
			return bitmap
		}
	}

	override fun release(value: Bitmap) = ReaderAndroidPageRasterCodec.release(value)
}
