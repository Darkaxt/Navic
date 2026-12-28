package paige.navic.ui.screens.reader

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderPagePaperSplitTest {
	private val foreground = 0xFF1C1B1A.toInt()
	private val background = 0xFFF4EFE6.toInt()
	private val reference = ReaderPagePaperReference("0123abcd-0.0.64x48", foreground, background)
	private val width = 64
	private val height = 48

	private fun paperPixel(x: Int, y: Int): Int {
		val grain = 200 + ((x * 37 + y * 11) % 50)
		return (0xFF shl 24) or (grain shl 16) or ((grain - 6) shl 8) or (grain - 18)
	}

	private fun coverageAt(x: Int, y: Int): Int = if ((x + y) % 7 == 0) 255 else (x * 13 + y * 5) % 256

	private fun encode(composite: (Int, Int) -> Int): Pair<Boolean, ByteArray> {
		val output = ByteArrayOutputStream()
		val ok = readerPaperSplitEncode(
			width = width,
			height = height,
			reference = reference,
			compositeRow = { y, row -> for (x in 0 until width) row[x] = composite(x, y) },
			paperRow = { y, row -> for (x in 0 until width) row[x] = paperPixel(x, y) },
			output = output
		)
		return ok to output.toByteArray()
	}

	@Test
	fun textOverSharedPaperRoundTripsWithinTwoLevels() {
		val recomposer = ReaderPaperSplitRecomposer(foreground, background)
		val composite = { x: Int, y: Int -> recomposer.pixel(paperPixel(x, y), coverageAt(x, y)) }
		val (ok, bytes) = encode(composite)
		assertTrue(ok)

		val input = ByteArrayInputStream(bytes)
		val header = assertNotNull(readerPaperSplitReadHeader(input))
		assertEquals(width, header.width)
		assertEquals(height, header.height)
		assertEquals(reference, header.reference)
		val decoded = Array(height) { IntArray(width) }
		assertTrue(
			readerPaperSplitDecodeRows(
				header = header,
				input = input,
				paperRow = { y, row -> for (x in 0 until width) row[x] = paperPixel(x, y) },
				outputRow = { y, row -> row.copyInto(decoded[y]) }
			)
		)
		for (y in 0 until height) for (x in 0 until width) {
			val expected = composite(x, y)
			val actual = decoded[y][x]
			for (shift in intArrayOf(16, 8, 0)) {
				val delta = abs(((expected ushr shift) and 0xFF) - ((actual ushr shift) and 0xFF))
				assertTrue(delta <= 2, "pixel $x,$y channel $shift differs by $delta")
			}
		}
	}

	@Test
	fun lightTextOnDarkPaperRoundTrips() {
		val darkForeground = 0xFFD8D4CC.toInt()
		val darkBackground = 0xFF25232B.toInt()
		val darkReference = ReaderPagePaperReference("0123abcd-0.0.64x48", darkForeground, darkBackground)
		val darkPaper = { x: Int, y: Int ->
			val grain = 30 + ((x * 37 + y * 11) % 12)
			(0xFF shl 24) or (grain shl 16) or ((grain - 2) shl 8) or (grain + 6)
		}
		// Independent of the recomposer: C = P * (1 - a + a * F / B) per channel.
		val composite = { x: Int, y: Int ->
			val paper = darkPaper(x, y)
			val a = coverageAt(x, y) / 255.0
			var pixel = 0xFF shl 24
			for (shift in intArrayOf(16, 8, 0)) {
				val t = ((darkForeground ushr shift) and 0xFF).toDouble() / ((darkBackground ushr shift) and 0xFF)
				val value = (((paper ushr shift) and 0xFF) * (1.0 - a + a * t)).let { Math.round(it).toInt() }
				pixel = pixel or (value.coerceIn(0, 255) shl shift)
			}
			pixel
		}
		val output = ByteArrayOutputStream()
		assertTrue(
			readerPaperSplitEncode(
				width = width,
				height = height,
				reference = darkReference,
				compositeRow = { y, row -> for (x in 0 until width) row[x] = composite(x, y) },
				paperRow = { y, row -> for (x in 0 until width) row[x] = darkPaper(x, y) },
				output = output
			)
		)
		val input = ByteArrayInputStream(output.toByteArray())
		val header = assertNotNull(readerPaperSplitReadHeader(input))
		val decoded = Array(height) { IntArray(width) }
		readerPaperSplitDecodeRows(
			header = header,
			input = input,
			paperRow = { y, row -> for (x in 0 until width) row[x] = darkPaper(x, y) },
			outputRow = { y, row -> row.copyInto(decoded[y]) }
		)
		for (y in 0 until height) for (x in 0 until width) for (shift in intArrayOf(16, 8, 0)) {
			val delta = abs(((composite(x, y) ushr shift) and 0xFF) - ((decoded[y][x] ushr shift) and 0xFF))
			assertTrue(delta <= 3, "pixel $x,$y channel $shift differs by $delta")
		}
	}

	@Test
	fun colouredContentThatTextCannotExplainIsRejected() {
		val recomposer = ReaderPaperSplitRecomposer(foreground, background)
		val (ok, _) = encode { x, y ->
			if (x in 10..20 && y in 10..20) 0xFF2050E0.toInt() else recomposer.pixel(paperPixel(x, y), 0)
		}
		assertFalse(ok)
	}

	@Test
	fun softColourPlateFitsTheResidualCheckButLosesItsColour() {
		// A low-saturation wash (the house pencil-and-soft-colour plate style) stays within the
		// per-pixel residual, so the codec alone accepts it and decodes it without the colour.
		// That is why paperSplitDescribe declines pages with visible media before any encode.
		val recomposer = ReaderPaperSplitRecomposer(foreground, background)
		val inWash = { x: Int, y: Int -> x in 8..55 && y in 8..39 }
		val composite = { x: Int, y: Int ->
			val paper = paperPixel(x, y)
			if (inWash(x, y)) {
				val r = ((paper ushr 16) and 0xFF) - 10
				val g = ((paper ushr 8) and 0xFF) - 4
				val b = (paper and 0xFF) + 12
				(0xFF shl 24) or (r shl 16) or (g shl 8) or b
			} else {
				recomposer.pixel(paper, coverageAt(x, y))
			}
		}
		val (ok, bytes) = encode(composite)
		assertTrue(ok)

		val input = ByteArrayInputStream(bytes)
		val header = assertNotNull(readerPaperSplitReadHeader(input))
		val decoded = Array(height) { IntArray(width) }
		assertTrue(
			readerPaperSplitDecodeRows(
				header = header,
				input = input,
				paperRow = { y, row -> for (x in 0 until width) row[x] = paperPixel(x, y) },
				outputRow = { y, row -> row.copyInto(decoded[y]) }
			)
		)
		var maximumWashLoss = 0
		for (y in 0 until height) for (x in 0 until width) {
			if (!inWash(x, y)) continue
			for (shift in intArrayOf(16, 8, 0)) {
				val delta = abs(((composite(x, y) ushr shift) and 0xFF) - ((decoded[y][x] ushr shift) and 0xFF))
				maximumWashLoss = maxOf(maximumWashLoss, delta)
			}
		}
		assertTrue(maximumWashLoss >= 10, "the wash colour should be lost, lost only $maximumWashLoss")
	}

	@Test
	fun pngAndUnknownStreamsAreNotSplitRasters() {
		val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10)
		assertNull(readerPaperSplitReadHeader(ByteArrayInputStream(png)))
		assertNull(readerPaperSplitReadHeader(ByteArrayInputStream(ByteArray(0))))
	}

	@Test
	fun descriptionParsesOpaqueCssColoursOnly() {
		val encoded = "\"{\\\"fingerprint\\\":\\\"00ff12ab34cd56ef\\\"," +
			"\\\"foreground\\\":\\\"rgb(29, 27, 24)\\\",\\\"background\\\":\\\"rgb(251, 250, 248)\\\"}\""
		val description = assertNotNull(readerPaperSplitDescription(encoded))
		assertEquals("00ff12ab34cd56ef", description.fingerprint)
		assertEquals(0xFF1D1B18.toInt(), description.foreground)
		assertEquals(0xFFFBFAF8.toInt(), description.background)

		assertNull(readerPaperSplitDescription("null"))
		assertNull(readerPaperSplitDescription(null))
		assertNull(readerPaperSplitDescription(encoded.replace("rgb(29, 27, 24)", "rgba(29, 27, 24, 0.5)")))
		assertNull(readerPaperSplitDescription(encoded.replace("00ff12ab34cd56ef", "../escape")))
	}

	@Test
	fun paperKeysStayFileSafe() {
		assertEquals("abc123-0.12.1280x800", readerPaperSplitKey("abc123", 0, 12, 1280, 800))
		assertNull(readerPaperSplitKey("ABC", 0, 0, 10, 10))
		assertNull(readerPaperSplitKey("abc", -1, 0, 10, 10))
		assertTrue(readerPaperSplitKeyIsValid(reference.paperKey))
		assertFalse(readerPaperSplitKeyIsValid("abc/../x-0.0.1x1"))
	}

	@Test
	fun pruneKeepsPapersThatCachedPagesStillReference() {
		val root = kotlin.io.path.createTempDirectory("paper-prune").toFile()
		try {
			val paperDir = root.resolve("paper").apply { mkdirs() }
			// A split page referencing the oldest paper, a plain PNG page and the manifest.
			val (ok, bytes) = encode { x, y -> paperPixel(x, y) }
			assertTrue(ok)
			root.resolve("aaaa.png").writeBytes(bytes)
			root.resolve("bbbb.png").writeBytes(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()))
			root.resolve("manifest.json").writeText("{}")
			val papers = (0 until 6).map { index ->
				val key = if (index == 0) reference.paperKey else "0000000$index-0.0.64x48"
				paperDir.resolve("$key.png").apply {
					writeBytes(byteArrayOf(1))
					setLastModified(1_000_000L + index * 1_000L)
				}
			}

			val referenced = readerPagePaperReferencedKeys(root)
			assertEquals(setOf(reference.paperKey), referenced)

			val victims = readerPagePaperPruneVictims(papers, referenced, keepNewest = 2)
			// Oldest (index 0) is referenced and stays; the two newest stay; 1..3 go.
			assertEquals(listOf(3, 2, 1).map { papers[it] }, victims)
			assertTrue(readerPagePaperPruneVictims(papers, emptySet(), keepNewest = 6).isEmpty())
		} finally {
			root.deleteRecursively()
		}
	}

	private val validPngBytes = byteArrayOf(
		0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(),
		0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0
	)

	@Test
	fun failedCompressionDeletesTempAndNeverMarksPaperPersisted() {
		val root = kotlin.io.path.createTempDirectory("paper-compress-fail").toFile()
		try {
			val store = ReaderPagePaperPersistence<String>(
				root = root,
				executor = { it.run() },
				writePng = { _, output ->
					output.write(byteArrayOf(1, 2, 3))
					false
				},
				decodeFile = { "decoded" }
			)
			store.adopt(reference.paperKey, "paper-1")

			assertFalse(store.isPersisted(reference.paperKey))
			assertFalse(store.contains(reference.paperKey))
			assertNull(store.loadPersisted(reference.paperKey))
			assertTrue(root.listFiles().orEmpty().isEmpty(), "no empty or temporary paper file may remain")
		} finally {
			root.deleteRecursively()
		}
	}

	@Test
	fun failedRenameDeletesTempAndNeverMarksPaperPersisted() {
		val root = kotlin.io.path.createTempDirectory("paper-rename-fail").toFile()
		try {
			val store = ReaderPagePaperPersistence<String>(
				root = root,
				executor = { it.run() },
				writePng = { _, output ->
					output.write(validPngBytes)
					true
				},
				decodeFile = { "decoded" },
				renameFile = { _, _ -> false }
			)
			store.adopt(reference.paperKey, "paper-1")

			assertFalse(store.isPersisted(reference.paperKey))
			assertFalse(store.contains(reference.paperKey))
			assertNull(store.loadPersisted(reference.paperKey))
			assertTrue(root.listFiles().orEmpty().isEmpty(), "failed rename must clean up temporary file")
		} finally {
			root.deleteRecursively()
		}
	}

	@Test
	fun emptyPaperFileFromBeforeIsDroppedSoNewCaptureReplacesIt() {
		val root = kotlin.io.path.createTempDirectory("paper-empty-prior").toFile()
		try {
			val existing = root.resolve("${reference.paperKey}.png")
			existing.writeBytes(ByteArray(0))
			assertTrue(existing.isFile)

			val store = ReaderPagePaperPersistence<String>(
				root = root,
				executor = { it.run() },
				writePng = { _, output ->
					output.write(validPngBytes)
					true
				},
				decodeFile = { "decoded-from-disk" }
			)

			assertFalse(store.contains(reference.paperKey), "empty paper file must not count as existing")
			assertFalse(existing.exists(), "invalid paper file must be deleted")
			assertFalse(store.isPersisted(reference.paperKey))
			assertNull(store.load(reference.paperKey))

			store.adopt(reference.paperKey, "fresh-paper")
			assertTrue(store.isPersisted(reference.paperKey))
			assertTrue(store.contains(reference.paperKey))
			assertEquals("fresh-paper", store.loadPersisted(reference.paperKey))
			assertTrue(readerPaperFileIsValidPng(existing))
		} finally {
			root.deleteRecursively()
		}
	}

	@Test
	fun pageFinishedBeforeItsPaperIsNotSplitEncodedUntilPaperIsRenamedInPlace() {
		val root = kotlin.io.path.createTempDirectory("paper-race").toFile()
		try {
			val pending = ArrayDeque<Runnable>()
			val store = ReaderPagePaperPersistence<String>(
				root = root,
				executor = { pending.addLast(it) },
				writePng = { _, output ->
					output.write(validPngBytes)
					true
				},
				decodeFile = { "decoded-from-disk" }
			)

			store.adopt(reference.paperKey, "in-memory-paper")
			// Usable in memory, but not yet written and renamed on disk: split encoder must fall back to full PNG.
			assertEquals("in-memory-paper", store.load(reference.paperKey))
			assertFalse(store.isPersisted(reference.paperKey))
			assertNull(store.loadPersisted(reference.paperKey))

			// Once the background save writes and renames the PNG, split encoding may reference it.
			while (pending.isNotEmpty()) pending.removeFirst().run()
			assertTrue(store.isPersisted(reference.paperKey))
			assertEquals("in-memory-paper", store.loadPersisted(reference.paperKey))
			assertTrue(readerPaperFileIsValidPng(root.resolve("${reference.paperKey}.png")))

			val splitCodec = java.io.File(
				"src/androidMain/kotlin/paige/navic/ui/screens/reader/ReaderPagePaperSplit.android.kt"
			).readText().substringAfter("internal class ReaderSplitPageRasterCodec(")
			assertTrue(splitCodec.contains("papers.loadPersisted(it.paperKey)"))
		} finally {
			root.deleteRecursively()
		}
	}

	@Test
	fun pageEncodingWaitsForThePaperSaveOfItsOwnCaptureAndGivesUpAtTheLimit() {
		val root = kotlin.io.path.createTempDirectory("paper-wait").toFile()
		val saver = java.util.concurrent.Executors.newSingleThreadExecutor()
		try {
			val writeMayFinish = java.util.concurrent.CountDownLatch(1)
			val store = ReaderPagePaperPersistence<String>(
				root = root,
				executor = saver,
				writePng = { _, output ->
					writeMayFinish.await()
					output.write(validPngBytes)
					true
				},
				decodeFile = { "decoded-from-disk" }
			)
			assertFalse(store.awaitPersisted(reference.paperKey, 60_000), "nothing pending, nothing to wait for")
			store.adopt(reference.paperKey, "paper")
			assertFalse(store.awaitPersisted(reference.paperKey, 20))
			writeMayFinish.countDown()
			assertTrue(store.awaitPersisted(reference.paperKey, 60_000))
			assertEquals("paper", store.loadPersisted(reference.paperKey))
		} finally {
			saver.shutdownNow()
			root.deleteRecursively()
		}
	}

	@Test
	fun aFailedPaperSaveReleasesTheWaitingPage() {
		val root = kotlin.io.path.createTempDirectory("paper-wait-fail").toFile()
		val saver = java.util.concurrent.Executors.newSingleThreadExecutor()
		try {
			val store = ReaderPagePaperPersistence<String>(
				root = root,
				executor = saver,
				writePng = { _, _ -> error("disk full") },
				decodeFile = { "decoded" }
			)
			store.adopt(reference.paperKey, "paper")
			val startedAt = System.nanoTime()
			assertFalse(store.awaitPersisted(reference.paperKey, 60_000))
			assertTrue(System.nanoTime() - startedAt < 30_000_000_000L)
		} finally {
			saver.shutdownNow()
			root.deleteRecursively()
		}
	}
}
