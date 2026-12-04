package paige.navic.ui.screens.reader

import java.io.File
import paige.navic.reader.ReaderPageTurnLeafGeometry
import paige.navic.reader.ReaderPageTurnPixelRect
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderPlayLikeCurlFoliateRasterSourceTest {
	@Test
	fun backCoverStripsUseTheCoverTintDuringACurl() {
		val paper = 0xFFE8DCC4.toInt()
		assertNull(readerPlayLikeCurlBackCoverColorArgb(null, paper))
		assertNull(readerPlayLikeCurlBackCoverColorArgb("green", paper))
		val cover = assertNotNull(readerPlayLikeCurlBackCoverColorArgb("#2E7D5B", paper))
		val red = cover ushr 16 and 0xFF
		val green = cover ushr 8 and 0xFF
		val blue = cover and 0xFF
		assertEquals(0xFF, cover ushr 24)
		assertTrue(green > red && green > blue, "a green cover gives green strips, not paper")
		assertNotEquals(paper, cover)
		// #72: matches the settled strip's body (cover darkened toward the ink, ~86% over paper),
		// not the bare 90% cover tint that stepped in shade at the curl hand-off.
		val sepia = 0xFFF3EAD7.toInt()
		val body = assertNotNull(readerPlayLikeCurlBackCoverColorArgb("#46A07C", sepia))
		assertEquals(listOf(92, 160, 128), listOf(body ushr 16 and 0xFF, body ushr 8 and 0xFF, body and 0xFF))
		// A dark grey-green cover (I Am Legend) keeps its dominant colour, not a saturated teal.
		val dark = assertNotNull(readerPlayLikeCurlBackCoverColorArgb("#2A2E27", paper))
		val channels = listOf(dark ushr 16 and 0xFF, dark ushr 8 and 0xFF, dark and 0xFF)
		assertTrue(channels.max() - channels.min() < 20, "grey cover stays grey: $channels")
		assertTrue(channels.max() < 90, "dark cover stays dark: $channels")
	}

	@Test
	fun portraitUsesTheMatchingFullPageSnapshot() {
		assertEquals(
			ReaderPlayLikeCurlFoliatePageRequest(
				logicalOrdinal = 4,
				sourcePageIndex = 4,
				leaf = ReaderPlayLikeCurlFoliateLeaf.Full
			),
			readerPlayLikeCurlFoliatePageRequest(
				orientation = ReaderPlayLikeCurlOrientation.Portrait,
				readerDirection = ReaderPlayLikeCurlReaderDirection.Ltr,
				logicalOrdinal = 4,
				pageCount = 8
			)
		)
	}

	@Test
	fun landscapeLtrUsesBothLeavesFromTheSameSpreadSnapshot() {
		assertEquals(
			ReaderPlayLikeCurlFoliatePageRequest(
				logicalOrdinal = 2,
				sourcePageIndex = 1,
				leaf = ReaderPlayLikeCurlFoliateLeaf.Left
			),
			readerPlayLikeCurlFoliatePageRequest(
				orientation = ReaderPlayLikeCurlOrientation.Landscape,
				readerDirection = ReaderPlayLikeCurlReaderDirection.Ltr,
				logicalOrdinal = 2,
				pageCount = 8
			)
		)
		assertEquals(
			ReaderPlayLikeCurlFoliatePageRequest(
				logicalOrdinal = 3,
				sourcePageIndex = 1,
				leaf = ReaderPlayLikeCurlFoliateLeaf.Right
			),
			readerPlayLikeCurlFoliatePageRequest(
				orientation = ReaderPlayLikeCurlOrientation.Landscape,
				readerDirection = ReaderPlayLikeCurlReaderDirection.Ltr,
				logicalOrdinal = 3,
				pageCount = 8
			)
		)
	}

	@Test
	fun landscapeLeafOrdinalsAddressWholeFoliateSpreadSnapshots() {
		// Foliate spread 10 owns leaves 20/21; the next spread snapshot is 11, never 12.
		assertEquals(
			ReaderPlayLikeCurlFoliatePageRequest(
				logicalOrdinal = 20,
				sourcePageIndex = 10,
				leaf = ReaderPlayLikeCurlFoliateLeaf.Left
			),
			readerPlayLikeCurlFoliatePageRequest(
				orientation = ReaderPlayLikeCurlOrientation.Landscape,
				readerDirection = ReaderPlayLikeCurlReaderDirection.Ltr,
				logicalOrdinal = 20,
				pageCount = 30
			)
		)
		assertEquals(
			ReaderPlayLikeCurlFoliatePageRequest(
				logicalOrdinal = 21,
				sourcePageIndex = 10,
				leaf = ReaderPlayLikeCurlFoliateLeaf.Right
			),
			readerPlayLikeCurlFoliatePageRequest(
				orientation = ReaderPlayLikeCurlOrientation.Landscape,
				readerDirection = ReaderPlayLikeCurlReaderDirection.Ltr,
				logicalOrdinal = 21,
				pageCount = 30
			)
		)
		assertEquals(
			ReaderPlayLikeCurlFoliatePageRequest(
				logicalOrdinal = 22,
				sourcePageIndex = 11,
				leaf = ReaderPlayLikeCurlFoliateLeaf.Left
			),
			readerPlayLikeCurlFoliatePageRequest(
				orientation = ReaderPlayLikeCurlOrientation.Landscape,
				readerDirection = ReaderPlayLikeCurlReaderDirection.Ltr,
				logicalOrdinal = 22,
				pageCount = 30
			)
		)
		assertEquals(10, readerPlayLikeCurlSourcePageIndex(foliateOrdinal = 10, pageCount = 30))
		assertEquals(29, readerPlayLikeCurlSourcePageIndex(foliateOrdinal = 40, pageCount = 30))
	}

	@Test
	fun landscapeRtlReversesPhysicalLeavesWithoutChangingTheSpreadSnapshot() {
		assertEquals(
			ReaderPlayLikeCurlFoliatePageRequest(
				logicalOrdinal = 2,
				sourcePageIndex = 1,
				leaf = ReaderPlayLikeCurlFoliateLeaf.Right
			),
			readerPlayLikeCurlFoliatePageRequest(
				orientation = ReaderPlayLikeCurlOrientation.Landscape,
				readerDirection = ReaderPlayLikeCurlReaderDirection.Rtl,
				logicalOrdinal = 2,
				pageCount = 8
			)
		)
		assertEquals(
			ReaderPlayLikeCurlFoliatePageRequest(
				logicalOrdinal = 3,
				sourcePageIndex = 1,
				leaf = ReaderPlayLikeCurlFoliateLeaf.Left
			),
			readerPlayLikeCurlFoliatePageRequest(
				orientation = ReaderPlayLikeCurlOrientation.Landscape,
				readerDirection = ReaderPlayLikeCurlReaderDirection.Rtl,
				logicalOrdinal = 3,
				pageCount = 8
			)
		)
	}

	@Test
	fun requestsClampAtTheBookBoundaryBeforeChoosingTheLeaf() {
		assertEquals(
			ReaderPlayLikeCurlFoliatePageRequest(
				logicalOrdinal = 13,
				sourcePageIndex = 6,
				leaf = ReaderPlayLikeCurlFoliateLeaf.Right
			),
			readerPlayLikeCurlFoliatePageRequest(
				orientation = ReaderPlayLikeCurlOrientation.Landscape,
				readerDirection = ReaderPlayLikeCurlReaderDirection.Ltr,
				logicalOrdinal = 20,
				pageCount = 7
			)
		)
	}

	@Test
	fun protectedSourcesAreTheWholeSpreadsOfTheLeafWindow() {
		val profile = ReaderPlayLikeCurlRasterProfile(
			sourceIdentity = "book",
			orientation = ReaderPlayLikeCurlOrientation.Landscape,
			quality = paige.navic.reader.ReaderPageBitmapQuality.Balanced,
			pageCount = 30,
			readerDirection = ReaderPlayLikeCurlReaderDirection.Rtl
		)

		assertEquals(
			setOf(8, 9, 10, 11, 12),
			readerPlayLikeCurlProtectedSourcePageIndices(
				profile = profile,
				logicalOrdinals = readerPlayLikeCurlPreparedPageIndices(
					orientation = profile.orientation,
					currentOrdinal = 10,
					pageCount = profile.pageCount
				)
			)
		)
	}

	@Test
	fun landscapeRasterRequestDelegatesSpreadPlacementToSharedAuthority() {
		val source = sourceFile(
			"composeApp/src/androidMain/kotlin/paige/navic/ui/screens/reader/" +
				"ReaderPlayLikeCurlFoliateRasterSource.android.kt"
		).readText()
		val request = source
			.substringAfter("internal fun readerPlayLikeCurlFoliatePageRequest(")
			.substringBefore("internal fun readerPlayLikeCurlFoliateLeafRect(")

		assertContains(request, "readerPlayLikeCurlSpreadSlot(")
		assertFalse(request.contains("val relativeParity"))
		assertFalse(request.contains("val anchorLeaf"))
		assertFalse(request.contains("val adjacentLeaf"))
	}

	@Test
	fun requestedLeafSelectsOnlyTheMatchingFoliatePixelRect() {
		val full = ReaderPageTurnPixelRect(0, 0, 900, 1_200)
		val left = ReaderPageTurnPixelRect(0, 0, 440, 1_200)
		val gutter = ReaderPageTurnPixelRect(440, 0, 460, 1_200)
		val right = ReaderPageTurnPixelRect(460, 0, 900, 1_200)
		val portrait = ReaderPageTurnLeafGeometry(full, null, null, null)
		val landscape = ReaderPageTurnLeafGeometry(null, left, gutter, right)

		assertEquals(full, readerPlayLikeCurlFoliateLeafRect(portrait, ReaderPlayLikeCurlFoliateLeaf.Full))
		assertEquals(left, readerPlayLikeCurlFoliateLeafRect(landscape, ReaderPlayLikeCurlFoliateLeaf.Left))
		assertEquals(right, readerPlayLikeCurlFoliateLeafRect(landscape, ReaderPlayLikeCurlFoliateLeaf.Right))
		assertNull(readerPlayLikeCurlFoliateLeafRect(portrait, ReaderPlayLikeCurlFoliateLeaf.Right))
		assertNull(readerPlayLikeCurlFoliateLeafRect(landscape, ReaderPlayLikeCurlFoliateLeaf.Full))
	}

	@Test
	fun halfResolutionRasterMapsBackToTheFullPhysicalFoliateLayout() {
		val geometry = ReaderPageTurnLeafGeometry(
			fullLeafRect = null,
			leftLeafRect = ReaderPageTurnPixelRect(0, 0, 725, 924),
			gutterRect = ReaderPageTurnPixelRect(725, 0, 725, 924),
			rightLeafRect = ReaderPageTurnPixelRect(725, 0, 1_450, 924)
		)

		val layout = checkNotNull(
			readerPlayLikeCurlRasterLayout(
				geometry = geometry,
				bitmapWidth = 1_450,
				bitmapHeight = 924,
				surfaceLeftInWindow = 30,
				surfaceTopInWindow = 100,
				surfaceRightInWindow = 2_930,
				surfaceBottomInWindow = 1_948
			)
		)

		assertEquals(
			ReaderPlayLikeCurlPhysicalRect(30, 100, 2_930, 1_948),
			layout.surfaceRectInWindow
		)
		assertEquals(
			ReaderPlayLikeCurlPhysicalRect(0, 0, 1_450, 1_848),
			layout.leftLeafRect
		)
		assertEquals(
			ReaderPlayLikeCurlPhysicalRect(1_450, 0, 1_450, 1_848),
			layout.gutterRect
		)
		assertEquals(
			ReaderPlayLikeCurlPhysicalRect(1_450, 0, 2_900, 1_848),
			layout.rightLeafRect
		)
		assertEquals(1_450, checkNotNull(layout.displayRect(ReaderPlayLikeCurlFoliateLeaf.Left)).widthPx)
		assertEquals(1_848, checkNotNull(layout.displayRect(ReaderPlayLikeCurlFoliateLeaf.Left)).heightPx)
	}

	@Test
	fun physicalLeafPlacementIsRelativeToTheRendererSurface() {
		val layout = checkNotNull(
			readerPlayLikeCurlRasterLayout(
				geometry = ReaderPageTurnLeafGeometry(
					fullLeafRect = null,
					leftLeafRect = ReaderPageTurnPixelRect(0, 0, 725, 924),
					gutterRect = ReaderPageTurnPixelRect(725, 0, 725, 924),
					rightLeafRect = ReaderPageTurnPixelRect(725, 0, 1_450, 924)
				),
				bitmapWidth = 1_450,
				bitmapHeight = 924,
				surfaceLeftInWindow = 30,
				surfaceTopInWindow = 100,
				surfaceRightInWindow = 2_930,
				surfaceBottomInWindow = 1_948
			)
		)

		val left = checkNotNull(
			layout.displayRect(
				leaf = ReaderPlayLikeCurlFoliateLeaf.Left,
				rendererLeftInWindow = 10,
				rendererTopInWindow = 40,
				rendererWidth = 3_000,
				rendererHeight = 2_000
			)
		)
		val right = checkNotNull(
			layout.displayRect(
				leaf = ReaderPlayLikeCurlFoliateLeaf.Right,
				rendererLeftInWindow = 10,
				rendererTopInWindow = 40,
				rendererWidth = 3_000,
				rendererHeight = 2_000
			)
		)

		assertEquals(20, left.leftPx)
		assertEquals(60, left.topPx)
		assertEquals(1_470, left.rightPx)
		assertEquals(1_908, left.bottomPx)
		assertEquals(1_470, right.leftPx)
		assertEquals(2_920, right.rightPx)
		assertNull(
			layout.displayRect(
				leaf = ReaderPlayLikeCurlFoliateLeaf.Right,
				rendererLeftInWindow = 10,
				rendererTopInWindow = 40,
				rendererWidth = 2_900,
				rendererHeight = 2_000
			)
		)
	}

	@Test
	fun portraitPageBackingUsesTheFoliateRevealOutsideTheRaster() {
		val layout = ReaderPlayLikeCurlRasterLayout(
			surfaceRectInWindow = ReaderPlayLikeCurlPhysicalRect(30, 100, 1_030, 1_100),
			fullLeafRect = ReaderPlayLikeCurlPhysicalRect(0, 0, 990, 1_000),
			leftLeafRect = null,
			gutterRect = null,
			rightLeafRect = null
		)

		assertEquals(
			karacken.curl.PageDisplayRect(1_010, 60, 1_020, 1_060),
			layout.pageBackingRect(
				leaf = ReaderPlayLikeCurlFoliateLeaf.Full,
				rendererLeftInWindow = 10,
				rendererTopInWindow = 40,
				rendererWidth = 1_100,
				rendererHeight = 1_100
			)
		)
	}

	@Test
	fun spreadPageBackingUsesOnlyTheTwoOuterFoliateReveals() {
		val layout = ReaderPlayLikeCurlRasterLayout(
			surfaceRectInWindow = ReaderPlayLikeCurlPhysicalRect(30, 100, 1_030, 1_100),
			fullLeafRect = null,
			leftLeafRect = ReaderPlayLikeCurlPhysicalRect(10, 0, 500, 1_000),
			gutterRect = ReaderPlayLikeCurlPhysicalRect(500, 0, 500, 1_000),
			rightLeafRect = ReaderPlayLikeCurlPhysicalRect(500, 0, 990, 1_000)
		)

		assertEquals(
			karacken.curl.PageDisplayRect(20, 60, 30, 1_060),
			layout.pageBackingRect(
				leaf = ReaderPlayLikeCurlFoliateLeaf.Left,
				rendererLeftInWindow = 10,
				rendererTopInWindow = 40,
				rendererWidth = 1_100,
				rendererHeight = 1_100
			)
		)
		assertEquals(
			karacken.curl.PageDisplayRect(1_010, 60, 1_020, 1_060),
			layout.pageBackingRect(
				leaf = ReaderPlayLikeCurlFoliateLeaf.Right,
				rendererLeftInWindow = 10,
				rendererTopInWindow = 40,
				rendererWidth = 1_100,
				rendererHeight = 1_100
			)
		)
		assertNull(
			layout.pageBackingRect(
				leaf = ReaderPlayLikeCurlFoliateLeaf.Full,
				rendererLeftInWindow = 10,
				rendererTopInWindow = 40,
				rendererWidth = 1_100,
				rendererHeight = 1_100
			)
		)
	}

	@Test
	fun foliateDeckSubmitsCompleteGenerationOwnedNativePageMaterial() {
		val rasterSource = sourceFile(
			"composeApp/src/androidMain/kotlin/paige/navic/ui/screens/reader/" +
				"ReaderPlayLikeCurlFoliateRasterSource.android.kt"
		).readText()
		val controller = sourceFile(
			"composeApp/src/androidMain/kotlin/paige/navic/ui/screens/reader/" +
				"ReaderPlayLikeCurlFoliateController.android.kt"
		).readText()
		val pageBuilder = controller
			.substringAfter("private fun PreparedPages.page(")
			.substringBefore("private fun PreparedPages.filler(")

		assertContains(rasterSource, "ReaderPlayLikeCurlPageMaterial")
		assertContains(rasterSource, "frontPaperColorArgb")
		assertContains(rasterSource, "reversePaperColorArgb")
		assertContains(rasterSource, "fixedBorderColorArgb")
		assertContains(rasterSource, "uncoveredBackgroundColorArgb")
		assertContains(pageBuilder, "PageMaterial(")
		assertContains(pageBuilder, "generationId")
		assertContains(pageBuilder, "image.material")
	}

	@Test
	fun foliatePaperColorDerivesDistinctOpaqueBackAndEdgeMaterial() {
		listOf(0xFFF5F2EA.toInt(), 0xFF17191D.toInt()).forEach { paperColor ->
			val material = readerPlayLikeCurlPageMaterial(paperColor)

			assertEquals(paperColor, material.frontPaperColorArgb)
			assertEquals(paperColor, material.uncoveredBackgroundColorArgb)
			listOf(
				material.frontPaperColorArgb,
				material.reversePaperColorArgb,
				material.fixedBorderColorArgb,
				material.uncoveredBackgroundColorArgb
			).forEach { color -> assertEquals(0xFF, color ushr 24) }
			assertNotEquals(material.frontPaperColorArgb, material.reversePaperColorArgb)
			assertNotEquals(material.frontPaperColorArgb, material.fixedBorderColorArgb)
			assertNotEquals(material.reversePaperColorArgb, material.fixedBorderColorArgb)
		}
	}

	@Test
	fun portraitFillersBorrowTheFullLeafPlacement() {
		assertEquals(
			ReaderPlayLikeCurlFoliateLeaf.Full,
			readerPlayLikeCurlFillerFoliateLeaf(
				ReaderPlayLikeCurlOrientation.Portrait,
				ReaderPlayLikeCurlPhysicalLeaf.Left
			)
		)
		assertEquals(
			ReaderPlayLikeCurlFoliateLeaf.Full,
			readerPlayLikeCurlFillerFoliateLeaf(
				ReaderPlayLikeCurlOrientation.Portrait,
				ReaderPlayLikeCurlPhysicalLeaf.Right
			)
		)
		assertEquals(
			ReaderPlayLikeCurlFoliateLeaf.Left,
			readerPlayLikeCurlFillerFoliateLeaf(
				ReaderPlayLikeCurlOrientation.Landscape,
				ReaderPlayLikeCurlPhysicalLeaf.Left
			)
		)
	}

	@Test
	fun displayLayoutIsInvariantAcrossBalancedAndFullRasterQuality() {
		val balanced = readerPlayLikeCurlRasterLayout(
			geometry = ReaderPageTurnLeafGeometry(
				fullLeafRect = null,
				leftLeafRect = ReaderPageTurnPixelRect(0, 0, 725, 924),
				gutterRect = ReaderPageTurnPixelRect(725, 0, 725, 924),
				rightLeafRect = ReaderPageTurnPixelRect(725, 0, 1_450, 924)
			),
			bitmapWidth = 1_450,
			bitmapHeight = 924,
			surfaceLeftInWindow = 0,
			surfaceTopInWindow = 0,
			surfaceRightInWindow = 2_900,
			surfaceBottomInWindow = 1_848
		)
		val full = readerPlayLikeCurlRasterLayout(
			geometry = ReaderPageTurnLeafGeometry(
				fullLeafRect = null,
				leftLeafRect = ReaderPageTurnPixelRect(0, 0, 1_450, 1_848),
				gutterRect = ReaderPageTurnPixelRect(1_450, 0, 1_450, 1_848),
				rightLeafRect = ReaderPageTurnPixelRect(1_450, 0, 2_900, 1_848)
			),
			bitmapWidth = 2_900,
			bitmapHeight = 1_848,
			surfaceLeftInWindow = 0,
			surfaceTopInWindow = 0,
			surfaceRightInWindow = 2_900,
			surfaceBottomInWindow = 1_848
		)

		assertEquals(full, balanced)
	}

	@Test
	fun foliateRasterCopyUsesANativeOpaqueCropAndFlattensOnlyAlphaSources() {
		val source = sourceFile(
			"composeApp/src/androidMain/kotlin/paige/navic/ui/screens/reader/" +
				"ReaderPlayLikeCurlFoliateRasterSource.android.kt"
		).readText()

		assertTrue(source.contains("if (snapshot.bitmap.hasAlpha())"))
		assertTrue(source.contains("readerPlayLikeCurlFlattenLeafOverPaper("))
		assertTrue(source.contains("val cropped = Bitmap.createBitmap("))
		assertTrue(source.contains("if (cropped === source || cropped.config != Bitmap.Config.ARGB_8888)"))
		assertTrue(source.contains("source.getPixels("))
		assertTrue(source.contains("target.setPixels("))
		assertTrue(source.contains("target.setHasAlpha(false)"))
		assertTrue(!source.contains("Paint.FILTER_BITMAP_FLAG"))
		assertTrue(source.contains("val layout = readerPlayLikeCurlRasterLayout("))
		assertTrue(source.contains("layout = layout"))
		assertTrue(source.contains("leaf = leaf"))
		assertTrue(source.contains("snapshot.release()"))
	}

	@Test
	fun foliateLoaderResolvesRetainedThenPersistentAndCopiesOffMain() {
		val source = sourceFile(
			"composeApp/src/androidMain/kotlin/paige/navic/ui/screens/reader/" +
				"ReaderPlayLikeCurlFoliateRasterSource.android.kt"
		).readText()

		assertTrue(source.contains("bundleSource.resolveSnapshot("))
		assertTrue(source.contains("referenceSnapshotProvider(request)"))
		assertTrue(source.contains("key.publicationFence::isCurrent"))
		assertTrue(source.contains("private val copyDispatcher: CoroutineDispatcher = Dispatchers.Default"))
		assertTrue(source.contains("withContext(copyDispatcher)"))
		assertTrue(source.contains("readerPlayLikeCurlCopyRetainedFoliateLeaf(snapshot, request.leaf, cutMask)"))
		// Owner: a worn page's cuts are transparent on the turning leaf; the mask is fetched per leaf.
		assertTrue(source.contains("ReaderPlayLikeCurlCutMasks.fetch("))
		assertTrue(source.contains("cutMask?.recycle()"))
		assertTrue(!source.contains("captureCurrentSurface("))
		assertTrue(!source.contains("BitmapFactory"))
	}

	@Test
	fun qaRasterMissTargetsOnlyTheCurrentLogicalOrdinal() {
		val current = readerPlayLikeCurlFoliatePageRequest(
			orientation = ReaderPlayLikeCurlOrientation.Landscape,
			readerDirection = ReaderPlayLikeCurlReaderDirection.Ltr,
			logicalOrdinal = 2,
			pageCount = 8
		)
		val adjacentSameSnapshot = readerPlayLikeCurlFoliatePageRequest(
			orientation = ReaderPlayLikeCurlOrientation.Landscape,
			readerDirection = ReaderPlayLikeCurlReaderDirection.Ltr,
			logicalOrdinal = 3,
			pageCount = 8
		)

		assertTrue(readerPlayLikeCurlQaMissIsEligible(current, targetLogicalOrdinal = 2))
		assertFalse(
			readerPlayLikeCurlQaMissIsEligible(
				adjacentSameSnapshot,
				targetLogicalOrdinal = 2
			)
		)
		assertTrue(
			readerPlayLikeCurlQaMissIsEligible(
				adjacentSameSnapshot,
				targetLogicalOrdinal = null
			)
		)
	}

	@Test
	fun qaRasterMissAppliesAndStartsRepairInsideOneCurrentMainThreadFence() {
		val source = sourceFile(
			"composeApp/src/androidMain/kotlin/paige/navic/ui/screens/reader/" +
				"ReaderPlayLikeCurlFoliateRasterSource.android.kt"
		).readText()
		val load = source
			.substringAfter("override suspend fun load(")
			.substringBefore("internal suspend fun consumeQaMiss(")
		val qaMiss = source
			.substringAfter("internal suspend fun consumeQaMiss(")
			.substringBefore("suspend fun hydratePersistent(")

		assertContains(load, "if (consumeQaMiss(key)) return null")
		assertContains(qaMiss, "withContext(Dispatchers.Main.immediate)")
		assertContains(qaMiss, "key.publicationFence.isCurrent()")
		assertContains(qaMiss, "readerPlayLikeCurlQaMissIsEligible(")
		assertContains(qaMiss, "qaMissTargetOrdinalProvider()")
		assertContains(
			qaMiss,
			"registry.hasQueued(ReaderPageQaFault.MissNextRasterLoad)"
		)
		assertContains(qaMiss, "registry.consumeAndApply(")
		assertContains(qaMiss, "onQaMissingRaster(")
		assertTrue(
			qaMiss.indexOf("key.publicationFence.isCurrent()") <
				qaMiss.indexOf("registry.consumeAndApply(")
		)
		assertTrue(
			qaMiss.indexOf("readerPlayLikeCurlQaMissIsEligible(") <
				qaMiss.indexOf("registry.consumeAndApply(")
		)
		assertTrue(
			qaMiss.indexOf("registry.consumeAndApply(") <
				qaMiss.indexOf("onQaMissingRaster(")
		)
	}

	@Test
	fun missingFoliateRasterReportsItsSourcePageForTargetedRepair() {
		val source = sourceFile(
			"composeApp/src/androidMain/kotlin/paige/navic/ui/screens/reader/" +
				"ReaderPlayLikeCurlFoliateRasterSource.android.kt"
		).readText()

		val load = source
			.substringAfter("override suspend fun load(")
			.substringBefore("suspend fun hydratePersistent(")
		assertTrue(source.contains("private val onMissingRaster: (Int) -> Unit"))
		assertTrue(load.contains("onMissingRaster(request.sourcePageIndex)"))
		assertTrue(!load.contains("onMissingRaster(request.logicalOrdinal)"))
		assertTrue(
			load.indexOf("val snapshot = resolve(") <
				load.indexOf("onMissingRaster(request.sourcePageIndex)")
		)
	}

	private fun sourceFile(relativePath: String): File {
		var directory = File(System.getProperty("user.dir")).absoluteFile
		repeat(8) {
			File(directory, relativePath).takeIf(File::isFile)?.let { return it }
			directory = directory.parentFile ?: return@repeat
		}
		error("Could not locate $relativePath from ${System.getProperty("user.dir")}")
	}

	@Test
	fun aCaseCarryingRasterHasNoNativeBoardStrip() {
		val layout = readerPlayLikeCurlRasterLayout(
			geometry = paige.navic.reader.ReaderPageTurnLeafGeometry(
				fullLeafRect = null,
				leftLeafRect = paige.navic.reader.ReaderPageTurnPixelRect(40, 25, 500, 475),
				gutterRect = paige.navic.reader.ReaderPageTurnPixelRect(500, 25, 500, 475),
				rightLeafRect = paige.navic.reader.ReaderPageTurnPixelRect(500, 25, 960, 475),
				carriesCase = true
			),
			bitmapWidth = 1_000,
			bitmapHeight = 500,
			surfaceLeftInWindow = 0,
			surfaceTopInWindow = 0,
			surfaceRightInWindow = 1_000,
			surfaceBottomInWindow = 500
		)!!

		assertEquals(true, layout.carriesCase)
		for (leaf in listOf(ReaderPlayLikeCurlFoliateLeaf.Left, ReaderPlayLikeCurlFoliateLeaf.Right)) {
			assertNull(layout.pageBackingRect(leaf, 0, 0, 1_000, 500))
		}
		assertEquals(karacken.curl.PageDisplayRect(40, 25, 500, 475), layout.displayRect(ReaderPlayLikeCurlFoliateLeaf.Left))
		// No paper border: two 1 px borders met at the spine as a bare line after every curl.
		assertEquals(0, layout.fixedBorderWidthPx)
		assertEquals(1, layout.copy(carriesCase = false).fixedBorderWidthPx)
	}
}
