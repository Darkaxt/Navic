package paige.navic.ui.screens.reader

import java.io.File
import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import paige.navic.reader.ReaderPageBitmapQuality

class ReaderPageRasterCacheTest {
	private val cacheSourceFile =
		File("src/androidMain/kotlin/paige/navic/ui/screens/reader/ReaderPageRasterCache.android.kt")

	@Test
	fun keyIdentityIsByteIdenticalToTheManifestJsonEncoding() {
		val keys = listOf(
			key(),
			key(chapterPageIndex = 0).copy(visualPageOrdinal = -1, pageCount = 412),
			key().copy(quality = ReaderPageBitmapQuality.Native, spineIndex = 0),
			key().copy(hrefHash = "quote\"back\\slash"),
			key().copy(layoutHash = "tab\tnew\nline\u0001"),
			key().copy(decorationHash = "acentuación-ü")
		)
		keys.forEach { candidate ->
			assertEquals(
				candidate.encodedIdentityForTest(),
				readerPageRasterKeyIdentity(candidate)
			)
			assertEquals(candidate.encodedIdentityForTest(), candidate.identity)
		}
	}

	@Test
	fun rasterEncodingAndDiskSyncHappenBeforeTheAtomicCacheCommitLock() {
		val source = cacheSourceFile.readText()
		val write = source
			.substringAfter("fun write(\n")
			.substringBefore("private fun commitWrite(")
		val encodeIndex = write.indexOf("codec.encode(value, temporary)")
		val syncIndex = write.indexOf("output.fd.sync()")
		val commitIndex = write.indexOf("commitWrite(")
		val commit = source
			.substringAfter("private fun commitWrite(")
			.substringBefore("private fun writeFailed(")

		assertTrue(encodeIndex >= 0, "Raster writes must encode the immutable value.")
		assertTrue(syncIndex > encodeIndex, "Disk synchronization must follow encoding.")
		assertTrue(
			commitIndex > syncIndex,
			"PNG encoding and fsync must precede the cache state commit."
		)
		assertTrue(
			"synchronized(disk)" in commit,
			"The atomic cache commit must own the disk state monitor."
		)
		assertFalse(
			source.contains("@Synchronized\n\tfun write("),
			"The whole raster write must not be synchronized."
		)
	}

	@Test
	fun overlappingReaderFramesKeepBothPagesInTheDurableManifest() {
		val root = createTempDirectory("overlapping-reader-rasters").toFile()
		fun open() = ReaderPageRasterCache(root, ByteArrayRasterCodec(), shareFrameDisk = true)
		val a = key(chapterPageIndex = 0)
		val b = key(chapterPageIndex = 1)
		val c = key(chapterPageIndex = 2)
		val first = open()
		val second = open()
		try {
			assertTrue(first.write(a, metadata(), pngBytes("first")))
			assertTrue(second.write(b, metadata(), pngBytes("second")))
			assertTrue(first.write(c, metadata(), pngBytes("third")))
			assertTrue(second.write(a, metadata(), pngBytes("updated")))
			assertContentEquals(pngBytes("updated"), first.read(a)?.value)
			first.close()
			second.close()
			val reopened = open()
			try {
				assertTrue(reopened.pathFor(a).isFile)
				assertContentEquals(pngBytes("second"), reopened.read(b)?.value)
				assertContentEquals(pngBytes("third"), reopened.read(c)?.value)
			} finally {
				reopened.close()
			}
		} finally {
			first.close()
			second.close()
			root.deleteRecursively()
		}
	}

	@Test
	fun foregroundRasterReadIsNotBlockedByBackgroundEncoding() {
		val codec = ByteArrayRasterCodec()
		val fixture = fixture(codec = codec)
		val existingKey = key(chapterPageIndex = 1)
		val writingKey = key(chapterPageIndex = 2)
		assertTrue(fixture.cache.write(existingKey, metadata(), pngBytes("existing")))

		val encodeStarted = CountDownLatch(1)
		val releaseEncode = CountDownLatch(1)
		val readFinished = AtomicBoolean(false)
		codec.beforeEncode = {
			encodeStarted.countDown()
			releaseEncode.await()
		}
		val writer = Thread {
			fixture.cache.write(writingKey, metadata(), pngBytes("writing"))
		}
		writer.start()
		encodeStarted.await()

		val reader = Thread {
			val copied = fixture.cache.readCopy(existingKey) { cached -> cached.copyOf() }
			readFinished.set(copied?.value?.contentEquals(pngBytes("existing")) == true)
		}
		reader.start()
		var observationCount = 0
		while (!readFinished.get() && observationCount < 100) {
			Thread.sleep(5L)
			observationCount += 1
		}
		val completedBeforeEncodeRelease = readFinished.get()
		releaseEncode.countDown()
		writer.join()
		reader.join()

		assertTrue(
			completedBeforeEncodeRelease,
			"A foreground raster read must not wait for background PNG encoding or fsync."
		)
	}

	@Test
	fun completeRasterIdentitySeparatesEveryLayoutInput() {
		val base = key()
		val variants = listOf(
			base.copy(publicationHash = "publication-2"),
			base.copy(paginationHash = "pagination-2"),
			base.copy(spineIndex = 8),
			base.copy(hrefHash = "href-2"),
			base.copy(chapterPageIndex = 4),
			base.copy(visualPageOrdinal = 12),
			base.copy(viewportWidth = 1_201),
			base.copy(viewportHeight = 1_801),
			base.copy(layoutHash = "layout-2"),
			base.copy(decorationHash = "decoration-2"),
			base.copy(quality = ReaderPageBitmapQuality.Native),
			base.copy(schemaVersion = base.schemaVersion + 1)
		)

		variants.forEach { variant ->
			assertNotEquals(base.identity, variant.identity)
			assertNotEquals(base.digest, variant.digest)
		}
	}

	@Test
	fun pageAndManifestArePublishedAtomically() {
		val fixture = fixture()
		val value = pngBytes("page-one")

		assertTrue(fixture.cache.write(key(), metadata(), value))

		assertContentEquals(value, fixture.cache.pathFor(key()).readBytes())
		assertTrue(fixture.cache.manifestPath().readText().contains(key().digest))
		assertFalse(fixture.root.walkTopDown().any { file -> file.name.endsWith(".tmp") })
	}

	@Test
	fun failedImageWriteDoesNotPublishManifestEntry() {
		val diagnostics = mutableListOf<String>()
		val fixture = fixture(
			codec = ByteArrayRasterCodec(failEncoding = true),
			onDiagnostic = diagnostics::add
		)

		assertFalse(fixture.cache.write(key(), metadata(), pngBytes("broken")))

		assertFalse(fixture.cache.pathFor(key()).exists())
		assertFalse(fixture.cache.manifestPath().takeIf(File::exists)?.readText().orEmpty().contains(key().digest))
		assertTrue(diagnostics.single().contains("reason=encode-failed"))
		assertTrue(diagnostics.single().contains("availableBytes="))
	}

	@Test
	fun corruptRasterIsDeletedAndReportedAsMiss() {
		val fixture = fixture(maxDecodedEntries = 0)
		assertTrue(fixture.cache.write(key(), metadata(), pngBytes("valid")))
		fixture.cache.pathFor(key()).writeText("not-an-image")

		assertNull(fixture.cache.read(key()))

		assertFalse(fixture.cache.pathFor(key()).exists())
		assertFalse(fixture.cache.manifestPath().readText().contains(key().digest))
	}

	@Test
	fun diskLruEvictsLeastRecentlyUsedRaster() {
		var now = 1_000L
		val fixture = fixture(maxDiskBytes = 10L, maxDecodedEntries = 0, clock = { now++ })
		val first = key(chapterPageIndex = 1)
		val second = key(chapterPageIndex = 2)
		val third = key(chapterPageIndex = 3)
		assertTrue(fixture.cache.write(first, metadata(), pngBytes("a")))
		assertTrue(fixture.cache.write(second, metadata(), pngBytes("b")))
		assertContentEquals(pngBytes("a"), fixture.cache.read(first)?.value)

		assertTrue(fixture.cache.write(third, metadata(), pngBytes("c")))

		assertTrue(fixture.cache.pathFor(first).isFile)
		assertFalse(fixture.cache.pathFor(second).exists())
		assertTrue(fixture.cache.pathFor(third).isFile)
		assertEquals(2, fixture.cache.metrics().diskEntries)
		assertTrue(
			fixture.cache.metrics().diskBytes <= fixture.cache.metrics().diskByteLimit
		)
	}

	@Test
	fun encodedBlockingWindowIsPinnedAndFarthestBehindIsEvictedFirst() {
		val fixture = fixture(maxDiskBytes = 5L, maxDecodedEntries = 0)
		val farBehind = ownedKey(0)
		val nearBehind = ownedKey(3)
		val blocking = listOf(ownedKey(4), ownedKey(5), ownedKey(6))
		val forward = ownedKey(7)
		listOf(farBehind, nearBehind).forEach { rasterKey ->
			assertTrue(fixture.cache.write(rasterKey, metadata(), byteArrayOf(1)))
		}
		fixture.cache.protectEncodedWindow(
			profile = blocking.first().profile,
			centerPageOrdinal = 5,
			pinnedPageOrdinals = blocking.mapTo(linkedSetOf()) { key ->
				key.visualPageOrdinal
			}
		)
		blocking.forEach { rasterKey ->
			assertTrue(fixture.cache.write(rasterKey, metadata(), byteArrayOf(1)))
		}

		assertTrue(fixture.cache.write(forward, metadata(), byteArrayOf(1)))

		assertFalse(fixture.cache.contains(farBehind))
		assertTrue(fixture.cache.contains(nearBehind))
		blocking.forEach { rasterKey -> assertTrue(fixture.cache.contains(rasterKey)) }
		assertTrue(fixture.cache.contains(forward))
		assertEquals(5, fixture.cache.metrics().diskEntries)
	}

	@Test
	fun fartherForwardWriteReportsBoundedDiskCapacity() {
		val fixture = fixture(maxDiskBytes = 5L, maxDecodedEntries = 0)
		val blocking = listOf(ownedKey(0), ownedKey(1), ownedKey(2))
		val retainedForward = listOf(ownedKey(3), ownedKey(4))
		fixture.cache.protectEncodedWindow(
			profile = blocking.first().profile,
			centerPageOrdinal = 0,
			pinnedPageOrdinals = blocking.mapTo(linkedSetOf()) { key ->
				key.visualPageOrdinal
			}
		)
		(blocking + retainedForward).forEach { rasterKey ->
			assertTrue(fixture.cache.write(rasterKey, metadata(), byteArrayOf(1)))
		}

		val rejectedForward = ownedKey(5)
		val result = fixture.cache.write(rejectedForward, metadata(), byteArrayOf(1))

		assertFalse(result.persisted)
		assertEquals(
			ReaderPageRasterWriteFailureReason.DiskCapacity,
			result.failureReason
		)
		assertFalse(fixture.cache.contains(rejectedForward))
		blocking.forEach { rasterKey -> assertTrue(fixture.cache.contains(rasterKey)) }
		retainedForward.forEach { rasterKey -> assertTrue(fixture.cache.contains(rasterKey)) }
		assertEquals(5, fixture.cache.metrics().diskEntries)
		assertTrue(fixture.cache.metrics().diskBytes <= 5L)
	}

	@Test
	fun rejectedNearerForwardWritePreservesPreviouslyDurableRasters() {
		val fixture = fixture(maxDiskBytes = 5L, maxDecodedEntries = 0)
		val pinned = ownedKey(0)
		val retainedForward = listOf(ownedKey(2), ownedKey(3), ownedKey(4))
		fixture.cache.protectEncodedWindow(
			profile = pinned.profile,
			centerPageOrdinal = pinned.visualPageOrdinal,
			pinnedPageOrdinals = setOf(pinned.visualPageOrdinal)
		)
		assertTrue(
			fixture.cache.write(
				pinned,
				metadata(),
				byteArrayOf(1, 1)
			)
		)
		retainedForward.forEach { rasterKey ->
			assertTrue(fixture.cache.write(rasterKey, metadata(), byteArrayOf(1)))
		}

		val rejectedForward = ownedKey(1)
		val result = fixture.cache.write(
			rejectedForward,
			metadata(),
			byteArrayOf(1, 1, 1, 1)
		)

		assertFalse(result.persisted)
		assertEquals(
			ReaderPageRasterWriteFailureReason.DiskCapacity,
			result.failureReason
		)
		assertFalse(fixture.cache.contains(rejectedForward))
		assertTrue(fixture.cache.contains(pinned))
		retainedForward.forEach { rasterKey ->
			assertTrue(fixture.cache.contains(rasterKey))
		}
		assertEquals(4, fixture.cache.metrics().diskEntries)
		assertEquals(5L, fixture.cache.metrics().diskBytes)
	}

	@Test
	fun stagedEncodedWindowProtectionAppliesToTheNextInFlightWrite() {
		val fixture = fixture(maxDiskBytes = 4L, maxDecodedEntries = 0)
		val newBackwardEdge = ownedKey(0)
		val unpinned = ownedKey(4)
		val oldCenter = ownedKey(5)
		listOf(newBackwardEdge, unpinned, oldCenter).forEach { rasterKey ->
			assertTrue(fixture.cache.write(rasterKey, metadata(), byteArrayOf(1)))
		}
		fixture.cache.protectEncodedWindow(
			profile = oldCenter.profile,
			centerPageOrdinal = oldCenter.visualPageOrdinal,
			pinnedPageOrdinals = setOf(oldCenter.visualPageOrdinal)
		)
		fixture.cache.stageEncodedWindowProtection(
			profile = newBackwardEdge.profile,
			centerPageOrdinal = 1,
			pinnedPageOrdinals = setOf(newBackwardEdge.visualPageOrdinal)
		)

		fixture.cache.write(ownedKey(6), metadata(), byteArrayOf(1, 1))

		assertTrue(fixture.cache.contains(newBackwardEdge))
	}

	@Test
	fun unequalEncodedSizesNeverRetainFarBehindAfterDroppingNearBehind() {
		val fixture = fixture(maxDiskBytes = 5L, maxDecodedEntries = 0)
		val farBehind = ownedKey(0)
		val nearBehind = ownedKey(4)
		val pinned = ownedKey(5)
		assertTrue(fixture.cache.write(farBehind, metadata(), byteArrayOf(1)))
		assertTrue(fixture.cache.write(nearBehind, metadata(), byteArrayOf(1, 1, 1)))
		fixture.cache.protectEncodedWindow(
			profile = pinned.profile,
			centerPageOrdinal = pinned.visualPageOrdinal,
			pinnedPageOrdinals = setOf(pinned.visualPageOrdinal)
		)

		assertTrue(fixture.cache.write(pinned, metadata(), byteArrayOf(1, 1, 1)))

		assertTrue(fixture.cache.contains(pinned))
		assertFalse(fixture.cache.contains(nearBehind))
		assertFalse(fixture.cache.contains(farBehind))
	}

	@Test
	fun encodedPinsAreQualifiedByTheActiveRasterProfile() {
		val fixture = fixture(maxDiskBytes = 2L, maxDecodedEntries = 0)
		val active = ownedKey(5)
		val activeForward = ownedKey(6)
		val staleProfile = ownedKey(5).copy(paginationHash = "stale-pagination")
		fixture.cache.protectEncodedWindow(
			profile = active.profile,
			centerPageOrdinal = active.visualPageOrdinal,
			pinnedPageOrdinals = setOf(active.visualPageOrdinal, activeForward.visualPageOrdinal)
		)
		assertTrue(fixture.cache.write(staleProfile, metadata(), byteArrayOf(1)))
		assertTrue(fixture.cache.write(active, metadata(), byteArrayOf(1)))

		assertTrue(fixture.cache.write(activeForward, metadata(), byteArrayOf(1)))

		assertFalse(fixture.cache.contains(staleProfile))
		assertTrue(fixture.cache.contains(active))
		assertTrue(fixture.cache.contains(activeForward))
	}

	@Test
	fun protectedChapterLargerThanDiskLimitIsNotRetained() {
		val value = pngBytes("oversized")
		val fixture = fixture(
			maxDiskBytes = value.size.toLong() - 1L,
			maxDecodedEntries = 1
		)
		val rasterKey = key(chapterPageIndex = 1)
		fixture.cache.protectChapter(rasterKey.chapter)

		val result = fixture.cache.write(rasterKey, metadata(), value)

		assertFalse(result.persisted)
		assertEquals(ReaderPageRasterValueOwnership.Caller, result.ownership)
		assertFalse(fixture.cache.contains(rasterKey))
		assertTrue(fixture.cache.metrics().diskBytes <= fixture.cache.metrics().diskByteLimit)
		assertEquals(0, fixture.cache.metrics().decodedEntries)
	}

	@Test
	fun writeExactlyAtDiskByteLimitIsRetained() {
		val value = pngBytes("exact")
		val fixture = fixture(
			maxDiskBytes = value.size.toLong(),
			maxDecodedEntries = 0
		)

		val result = fixture.cache.write(key(), metadata(), value)

		assertTrue(result.persisted)
		assertEquals(value.size.toLong(), fixture.cache.metrics().diskBytes)
		assertEquals(value.size.toLong(), fixture.cache.metrics().diskByteLimit)
	}

	@Test
	fun rastersOfEveryScopeSurviveWritesAndReopen() {
		val fixture = fixture(maxDecodedEntries = 0)
		val live = key(chapterPageIndex = 1)
		// The live and passive preparation WebViews may publish under different retention scopes;
		// neither set may delete the other, and both must be readable by the next process.
		val passive = live.copy(chapterPageIndex = 2, paginationHash = "passive-pagination")
		val otherQuality = live.copy(chapterPageIndex = 3, quality = ReaderPageBitmapQuality.Native)
		listOf(live, passive, otherQuality, live.copy(chapterPageIndex = 4)).forEach { rasterKey ->
			assertTrue(fixture.cache.write(rasterKey, metadata(), pngBytes(rasterKey.digest.take(1))))
		}

		val reopened = ReaderPageRasterCache(
			root = fixture.root,
			codec = ByteArrayRasterCodec(),
			maxDiskBytes = 1_024L,
			maxDecodedEntries = 0
		)

		assertTrue(reopened.contains(live))
		assertTrue(reopened.contains(passive))
		assertTrue(reopened.contains(otherQuality))
		assertEquals(4, reopened.metrics().diskEntries)
	}

	@Test
	fun decodedMemoryTierIsBoundedAndDiskFilesAreNeverSymlinks() {
		val codec = ByteArrayRasterCodec()
		val fixture = fixture(codec = codec, maxDecodedEntries = 1)
		val first = key(chapterPageIndex = 1)
		val second = key(chapterPageIndex = 2)
		assertTrue(fixture.cache.write(first, metadata(), pngBytes("a")))
		assertTrue(fixture.cache.write(second, metadata(), pngBytes("b")))

		assertContentEquals(pngBytes("a"), fixture.cache.read(first)?.value)

		assertTrue(codec.decodeCalls > 0)
		assertEquals(1, fixture.cache.metrics().decodedEntries)
		assertFalse(fixture.root.walkTopDown().filter(File::isFile).any { file -> java.nio.file.Files.isSymbolicLink(file.toPath()) })
	}

	@Test
	fun protectedDecodedWindowSurvivesFullChapterInsertion() {
		val codec = ByteArrayRasterCodec()
		val fixture = fixture(codec = codec, maxDecodedEntries = 2)
		val current = key(chapterPageIndex = 1).copy(visualPageOrdinal = 10)
		val adjacent = key(chapterPageIndex = 2).copy(visualPageOrdinal = 11)
		fixture.cache.protectDecodedPageIndices(setOf(10, 11))

		listOf(current, adjacent).forEach { rasterKey ->
			assertTrue(fixture.cache.write(rasterKey, metadata(), pngBytes(rasterKey.visualPageOrdinal.toString())))
		}
		(12..18).forEach { ordinal ->
			val rasterKey = key(chapterPageIndex = ordinal - 9).copy(visualPageOrdinal = ordinal)
			assertTrue(fixture.cache.write(rasterKey, metadata(), pngBytes(ordinal.toString())))
		}

		val decodeCallsBeforeReads = codec.decodeCalls
		assertContentEquals(pngBytes("10"), fixture.cache.read(current)?.value)
		assertContentEquals(pngBytes("11"), fixture.cache.read(adjacent)?.value)
		assertEquals(decodeCallsBeforeReads, codec.decodeCalls)
		assertEquals(2, fixture.cache.metrics().decodedEntries)
	}

	@Test
	fun memoryTrimDropsOnlyUnprotectedDecodedCopies() {
		val codec = ByteArrayRasterCodec()
		val fixture = fixture(codec = codec, maxDecodedEntries = 4)
		val protected = listOf(
			key(chapterPageIndex = 1).copy(visualPageOrdinal = 20),
			key(chapterPageIndex = 2).copy(visualPageOrdinal = 21)
		)
		val unprotected = listOf(
			key(chapterPageIndex = 3).copy(visualPageOrdinal = 22),
			key(chapterPageIndex = 4).copy(visualPageOrdinal = 23)
		)
		fixture.cache.protectDecodedPageIndices(protected.mapTo(mutableSetOf()) { it.visualPageOrdinal })
		(protected + unprotected).forEach { rasterKey ->
			assertTrue(fixture.cache.write(rasterKey, metadata(), pngBytes(rasterKey.visualPageOrdinal.toString())))
		}

		assertEquals(2, fixture.cache.trimDecodedToProtectedWindow())
		assertEquals(2, fixture.cache.metrics().decodedEntries)
		assertEquals(4, fixture.cache.metrics().diskEntries)
		val decodeCallsBeforeReads = codec.decodeCalls
		protected.forEach { rasterKey -> fixture.cache.read(rasterKey) }
		assertEquals(decodeCallsBeforeReads, codec.decodeCalls)
		fixture.cache.read(unprotected.first())
		assertEquals(decodeCallsBeforeReads + 1, codec.decodeCalls)
		assertEquals(4, fixture.cache.metrics().diskEntries)
	}

	@Test
	fun versionSevenManifestAndRasterArePrunedOnVersionEightCacheOpen() {
		assertEquals(8, ReaderPageRasterSchemaVersion)
		val fixture = fixture(maxDecodedEntries = 0)
		val rasterKey = key()
		assertTrue(fixture.cache.write(rasterKey, metadata(), pngBytes("version-five")))
		val currentRaster = fixture.cache.pathFor(rasterKey)
		val versionFiveKey = rasterKey.copy(schemaVersion = 7)
		val obsoleteRaster = fixture.cache.pathFor(versionFiveKey)
		assertTrue(currentRaster.renameTo(obsoleteRaster))
		val manifest = fixture.cache.manifestPath()
		manifest.writeText(
			manifest.readText()
				.replace(currentRaster.name, obsoleteRaster.name)
				.replace(
					"\"schemaVersion\":$ReaderPageRasterSchemaVersion",
					"\"schemaVersion\":7"
				)
		)

		val reopened = ReaderPageRasterCache(
			root = fixture.root,
			codec = ByteArrayRasterCodec(),
			maxDiskBytes = 1_024L,
			maxDecodedEntries = 1
		)

		assertFalse(reopened.contains(rasterKey))
		assertFalse(obsoleteRaster.exists())
		assertEquals(0, reopened.metrics().diskEntries)
		assertEquals(0L, reopened.metrics().diskBytes)
		assertTrue(
			manifest.readText().contains(
				"\"schemaVersion\":8"
			)
		)
	}

	@Test
	fun versionEightManifestAndRasterRemainReadableOnCacheReopen() {
		assertEquals(8, ReaderPageRasterSchemaVersion)
		val fixture = fixture(maxDecodedEntries = 0)
		val rasterKey = key(chapterPageIndex = 4)
		val rasterMetadata = metadata()
		val value = pngBytes("version-six")
		assertTrue(fixture.cache.write(rasterKey, rasterMetadata, value))

		val reopened = ReaderPageRasterCache(
			root = fixture.root,
			codec = ByteArrayRasterCodec(),
			maxDiskBytes = 1_024L,
			maxDecodedEntries = 1
		)
		val restored = reopened.read(rasterKey)

		assertEquals(rasterMetadata, restored?.metadata)
		assertContentEquals(value, restored?.value)
		assertTrue(reopened.contains(rasterKey))
		assertEquals(1, reopened.metrics().diskEntries)
	}

	@Test
	fun manifestRestoresRasterMetadataAcrossCacheInstances() {
		val fixture = fixture(maxDecodedEntries = 0)
		val rasterKey = key()
		val rasterMetadata = metadata()
		assertTrue(fixture.cache.write(rasterKey, rasterMetadata, pngBytes("persisted")))

		val reopened = ReaderPageRasterCache(
			root = fixture.root,
			codec = ByteArrayRasterCodec(),
			maxDiskBytes = 1_024L,
			maxDecodedEntries = 1
		)
		val restored = reopened.read(rasterKey)

		assertEquals(rasterMetadata, restored?.metadata)
		assertContentEquals(pngBytes("persisted"), restored?.value)
	}

	@Test
	fun publicationWritePersistsWithoutAdoptingTheCallersValue() {
		val fixture = fixture(maxDecodedEntries = 2)
		val rasterKey = key(chapterPageIndex = 4)
		val value = pngBytes("publication")

		val result = fixture.cache.write(
			key = rasterKey,
			metadata = metadata(),
			value = value,
			mode = ReaderPageRasterWriteMode.PersistOnly
		)

		assertTrue(result.persisted)
		assertEquals(ReaderPageRasterValueOwnership.Caller, result.ownership)
		assertEquals(0, fixture.cache.metrics().decodedEntries)
		assertTrue(fixture.cache.contains(rasterKey))
	}

	@Test
	fun schedulerWriteReportsWhenDecodedResidencyIsDisabled() {
		val fixture = fixture(maxDecodedEntries = 0)
		val rasterKey = key(chapterPageIndex = 5)

		val result = fixture.cache.write(
			key = rasterKey,
			metadata = metadata(),
			value = pngBytes("scheduler"),
			mode = ReaderPageRasterWriteMode.AdoptDecoded
		)

		assertTrue(result.persisted)
		assertEquals(ReaderPageRasterValueOwnership.Caller, result.ownership)
		assertEquals(0, fixture.cache.metrics().decodedEntries)
	}

	@Test
	fun protectedDecodedCapacityLeavesNewWriteCallerOwned() {
		val fixture = fixture(maxDecodedEntries = 1)
		val protected = key(chapterPageIndex = 5).copy(visualPageOrdinal = 20)
		val incoming = key(chapterPageIndex = 6).copy(visualPageOrdinal = 21)
		fixture.cache.protectDecodedPageIndices(setOf(20, 21))
		val first = fixture.cache.write(
			protected,
			metadata(),
			pngBytes("protected"),
			ReaderPageRasterWriteMode.AdoptDecoded
		)

		val second = fixture.cache.write(
			incoming,
			metadata(),
			pngBytes("incoming"),
			ReaderPageRasterWriteMode.AdoptDecoded
		)

		assertEquals(ReaderPageRasterValueOwnership.Store, first.ownership)
		assertTrue(second.persisted)
		assertEquals(ReaderPageRasterValueOwnership.Caller, second.ownership)
		assertEquals(1, fixture.cache.metrics().decodedEntries)
		assertTrue(fixture.cache.contains(incoming))
	}

	@Test
	fun schedulerWriteTransfersOwnershipOnlyAfterDecodedAdoption() {
		val fixture = fixture(maxDecodedEntries = 1)
		val rasterKey = key(chapterPageIndex = 6)

		val result = fixture.cache.write(
			key = rasterKey,
			metadata = metadata(),
			value = pngBytes("adopted"),
			mode = ReaderPageRasterWriteMode.AdoptDecoded
		)

		assertTrue(result.persisted)
		assertEquals(ReaderPageRasterValueOwnership.Store, result.ownership)
		assertEquals(1, fixture.cache.metrics().decodedEntries)
	}

	@Test
	fun manifestFailureDoesNotPublishEntryOrLeavePromotedRaster() {
		val fixture = fixture(maxDecodedEntries = 1)
		val rasterKey = key(chapterPageIndex = 7)
		fixture.cache.manifestPath().delete()
		assertTrue(fixture.cache.manifestPath().mkdir())

		val result = fixture.cache.write(
			rasterKey,
			metadata(),
			pngBytes("manifest-failure"),
			ReaderPageRasterWriteMode.AdoptDecoded
		)

		assertFalse(result.persisted)
		assertEquals(ReaderPageRasterValueOwnership.Caller, result.ownership)
		assertFalse(fixture.cache.contains(rasterKey))
		assertEquals(0, fixture.cache.metrics().decodedEntries)
		assertFalse(fixture.root.listFiles().orEmpty().any { it.extension == "png" })
	}

	@Test
	fun rollbackManifestFailureLeavesReceiptOwnerIntact() {
		val fixture = fixture(maxDecodedEntries = 0)
		val rasterKey = key(chapterPageIndex = 8)
		val write = fixture.cache.write(
			rasterKey,
			metadata(),
			pngBytes("rollback-failure"),
			ReaderPageRasterWriteMode.PersistOnly
		)
		fixture.cache.manifestPath().delete()
		assertTrue(fixture.cache.manifestPath().mkdir())

		assertFailsWith<IllegalStateException> {
			fixture.cache.rollbackPublication(assertNotNull(write.receipt))
		}

		assertTrue(fixture.cache.contains(rasterKey))
		assertTrue(fixture.cache.pathFor(rasterKey).isFile)
	}

	@Test
	fun exactReceiptRollbackRemovesItsDurableEntry() {
		val fixture = fixture(maxDecodedEntries = 0)
		val rasterKey = key(chapterPageIndex = 7)
		val write = fixture.cache.write(
			rasterKey,
			metadata(),
			pngBytes("rollback"),
			ReaderPageRasterWriteMode.PersistOnly
		)

		assertTrue(fixture.cache.rollbackPublication(assertNotNull(write.receipt)))

		assertFalse(fixture.cache.contains(rasterKey))
		assertFalse(fixture.cache.manifestPath().readText().contains(rasterKey.digest))
		assertFalse(fixture.cache.pathFor(rasterKey).exists())
	}

	@Test
	fun staleReceiptCannotRemoveNewerSameKeyWrite() {
		val fixture = fixture(maxDecodedEntries = 0)
		val rasterKey = key(chapterPageIndex = 8)
		val stale = fixture.cache.write(
			rasterKey,
			metadata(),
			pngBytes("old"),
			ReaderPageRasterWriteMode.PersistOnly
		)
		val current = fixture.cache.write(
			rasterKey,
			metadata(),
			pngBytes("new"),
			ReaderPageRasterWriteMode.PersistOnly
		)

		assertFalse(
			fixture.cache.rollbackPublication(assertNotNull(stale.receipt))
		)

		assertTrue(current.persisted)
		assertContentEquals(pngBytes("new"), fixture.cache.read(rasterKey)?.value)
	}

	@Test
	fun retentionExclusionLeavesNoOrphanOrDecodedAdoption() {
		val fixture = fixture(maxDiskBytes = 7L, maxDecodedEntries = 1)
		val protected = key(chapterPageIndex = 9)
		val excluded = protected.copy(
			spineIndex = 8,
			hrefHash = "other-href",
			chapterPageIndex = 1,
			visualPageOrdinal = 12
		)
		assertTrue(fixture.cache.write(protected, metadata(), pngBytes("old")))
		fixture.cache.protectChapter(protected.chapter)

		val result = fixture.cache.write(
			excluded,
			metadata(),
			pngBytes("new"),
			ReaderPageRasterWriteMode.AdoptDecoded
		)

		assertFalse(result.persisted)
		assertEquals(ReaderPageRasterValueOwnership.Caller, result.ownership)
		assertFalse(fixture.cache.contains(excluded))
		assertEquals(1, fixture.cache.metrics().decodedEntries)
		assertEquals(1, fixture.root.listFiles().orEmpty().count { it.extension == "png" })
	}

	@Test
	fun rejectedCommitFenceDoesNotPromoteTemporaryFile() {
		val fixture = fixture(maxDecodedEntries = 0)
		val rasterKey = key(chapterPageIndex = 10)
		var commitCalled = false

		val result = fixture.cache.write(
			key = rasterKey,
			metadata = metadata(),
			value = pngBytes("stale"),
			mode = ReaderPageRasterWriteMode.PersistOnly,
			commitFence = ReaderPageRasterCommitFence {
				commitCalled = false
				ReaderPageRasterWriteResult(
					persisted = false,
					ownership = ReaderPageRasterValueOwnership.Caller
				)
			}
		)

		assertFalse(result.persisted)
		assertFalse(commitCalled)
		assertFalse(fixture.cache.contains(rasterKey))
		assertFalse(fixture.root.walkTopDown().any { it.name.endsWith(".tmp") })
	}

	@Test
	fun invalidationBeforeCommitFenceCannotPublishRaster() {
		val fixture = fixture(maxDecodedEntries = 0)
		val rasterKey = key(chapterPageIndex = 11)
		val value = pngBytes("before-fence")
		val ledger = ReaderPageRasterPublicationLedger<ByteArray> { }
		val registration = assertIs<
			ReaderPageRasterPublicationRegistration.Started
		>(ledger.begin(rasterKey.digest, value) { })
		assertSame(value, ledger.acquireForPersistence(registration.request))
		ledger.invalidate()

		val write = fixture.cache.write(
			key = rasterKey,
			metadata = metadata(),
			value = value,
			mode = ReaderPageRasterWriteMode.PersistOnly,
			commitFence = ledger.commitFence(registration.request)
		)

		assertFalse(write.persisted)
		assertFalse(ledger.complete(registration.request, write.persisted))
		assertFalse(fixture.cache.contains(rasterKey))
	}

	@Test
	fun newerSameKeyWriteSurvivesStalePublicationRollback() {
		val fixture = fixture(maxDecodedEntries = 0)
		val rasterKey = key(chapterPageIndex = 12)
		val staleValue = pngBytes("publication")
		val ledger = ReaderPageRasterPublicationLedger<ByteArray> { }
		val registration = assertIs<
			ReaderPageRasterPublicationRegistration.Started
		>(ledger.begin(rasterKey.digest, staleValue) { })
		assertSame(
			staleValue,
			ledger.acquireForPersistence(registration.request)
		)
		val staleWrite = fixture.cache.write(
			key = rasterKey,
			metadata = metadata(),
			value = staleValue,
			mode = ReaderPageRasterWriteMode.PersistOnly,
			commitFence = ledger.commitFence(registration.request)
		)
		ledger.invalidate()
		val currentWrite = fixture.cache.write(
			rasterKey,
			metadata(),
			pngBytes("current"),
			ReaderPageRasterWriteMode.PersistOnly
		)

		assertFalse(
			ledger.complete(registration.request, staleWrite.persisted)
		)
		assertFalse(
			fixture.cache.rollbackPublication(
				assertNotNull(staleWrite.receipt)
			)
		)
		assertTrue(currentWrite.persisted)
		assertContentEquals(pngBytes("current"), fixture.cache.read(rasterKey)?.value)
	}

	@Test
	fun copiedReadTransfersIndependentValueOwnershipToCaller() {
		val fixture = fixture(maxDecodedEntries = 1)
		val rasterKey = key()
		val original = pngBytes("owned-by-cache")
		assertTrue(fixture.cache.write(rasterKey, metadata(), original))

		val copied = fixture.cache.readCopy(rasterKey) { cached -> cached.copyOf() }

		assertEquals(metadata(), copied?.metadata)
		assertContentEquals(original, copied?.value)
		assertNotSame(original, copied?.value)
		fixture.cache.close()
		assertContentEquals(pngBytes("owned-by-cache"), copied?.value)
	}

	@Test
	fun conditionalRemovalCannotDeleteAReplacementRaster() {
		val fixture = fixture(maxDecodedEntries = 0)
		val rasterKey = key()
		val staleMetadata = metadata()
		val currentMetadata = staleMetadata.copy(
			leftLeafRect = ReaderPageRasterRect(0, 0, 40, 100),
			rightLeafRect = ReaderPageRasterRect(60, 0, 100, 100)
		)
		assertTrue(fixture.cache.write(rasterKey, staleMetadata, pngBytes("stale")))
		val staleRead = assertNotNull(
			fixture.cache.readCopy(rasterKey) { cached -> cached.copyOf() }
		)
		assertTrue(fixture.cache.write(rasterKey, currentMetadata, pngBytes("current")))

		assertFalse(fixture.cache.remove(rasterKey, staleRead.metadata))
		assertFalse(fixture.cache.contains(rasterKey, staleMetadata))
		assertTrue(fixture.cache.contains(rasterKey, currentMetadata))
		assertContentEquals(pngBytes("current"), fixture.cache.read(rasterKey)?.value)
	}

	@Test
	fun sharedIdentitySurvivesSingleKeyRemovalAndCapacityEviction() {
		val attempts = mutableListOf<Any>()
		val shared = Any()
		val distinct = Any()
		val cache = rasterCache<Any>(
			maxDecodedEntries = 2,
			release = attempts::add
		)
		assertTrue(cache.write(ownedKey(1), metadata(), shared).persisted)
		assertTrue(cache.write(ownedKey(2), metadata(), shared).persisted)

		assertTrue(cache.remove(ownedKey(1)))
		assertTrue(attempts.isEmpty())
		assertSame(shared, cache.read(ownedKey(2))?.value)

		assertTrue(cache.write(ownedKey(3), metadata(), distinct).persisted)
		cache.protectDecodedPageIndices(setOf(3))
		cache.trimDecodedToProtectedWindow()
		assertEquals(listOf(shared), attempts)
		assertSame(distinct, cache.read(ownedKey(3))?.value)
	}

	@Test
	fun fullyProtectedIdentityCapacityLeavesNewValueWithCaller() {
		val releases = mutableListOf<Any>()
		val protected = Any()
		val rejected = Any()
		val cache = rasterCache<Any>(
			maxDecodedEntries = 1,
			release = releases::add
		)
		cache.protectDecodedPageIndices(setOf(1))
		val first = cache.write(ownedKey(1), metadata(), protected)

		val second = cache.write(ownedKey(2), metadata(), rejected)

		assertTrue(first.persisted)
		assertEquals(ReaderPageRasterValueOwnership.Store, first.ownership)
		assertTrue(second.persisted)
		assertEquals(ReaderPageRasterValueOwnership.Caller, second.ownership)
		assertSame(protected, cache.read(ownedKey(1))?.value)
		assertNull(cache.read(ownedKey(2)))
		assertTrue(releases.isEmpty())
		assertTrue(cache.remove(ownedKey(1)))
		assertEquals(listOf(protected), releases)
		assertFalse(releases.any { it === rejected })
	}

	@Test
	fun fullyProtectedDecodedWindowStillAllowsTransientCopiedRead() {
		val codec = ByteArrayRasterCodec()
		val fixture = fixture(codec = codec, maxDecodedEntries = 5)
		val protected = (0 until 5).map(::ownedKey)
		fixture.cache.protectDecodedPageIndices(
			protected.mapTo(linkedSetOf()) { key -> key.visualPageOrdinal }
		)
		protected.forEach { key ->
			assertTrue(fixture.cache.write(key, metadata(), pngBytes("protected-${key.visualPageOrdinal}")))
		}
		val transient = ownedKey(5)
		assertTrue(
			fixture.cache.write(
				transient,
				metadata(),
				pngBytes("transient"),
				ReaderPageRasterWriteMode.PersistOnly
			)
		)

		val copied = fixture.cache.readCopy(transient) { value -> value.copyOf() }

		assertContentEquals(pngBytes("transient"), copied?.value)
		assertEquals(metadata(), copied?.metadata)
		assertEquals(5, fixture.cache.metrics().decodedEntries)
		assertEquals(5, fixture.cache.metrics().uniqueDecodedBitmaps)
		assertEquals(1, codec.decodeCalls)
		assertEquals(1, codec.releaseCalls)
	}

	@Test
	fun closeUsesIdentityAndAttemptsEveryReleaseBeforeFailing() {
		class Value(val label: String)
		val attempts = mutableListOf<Value>()
		val cache = rasterCache<Value>(release = { value ->
			attempts += value
			error("release-failed-${value.label}")
		})
		val shared = Value("shared")
		val distinct = Value("distinct")
		assertTrue(cache.write(ownedKey(1), metadata(), shared).persisted)
		assertTrue(cache.write(ownedKey(2), metadata(), shared).persisted)
		assertTrue(cache.write(ownedKey(3), metadata(), distinct).persisted)

		val failure = assertFailsWith<IllegalStateException> { cache.close() }

		assertEquals(2, attempts.size)
		assertTrue(attempts.any { value -> value === shared })
		assertTrue(attempts.any { value -> value === distinct })
		assertEquals(1, failure.suppressed.size)
		assertEquals(0, cache.metrics().decodedEntries)
		assertEquals(0, cache.metrics().uniqueDecodedBitmaps)
		assertEquals(0, cache.metrics().pendingDecodedReleases)
		cache.close()
		assertEquals(2, attempts.size)
	}

	@Test
	fun protectedChapterTrimDetachesOnlyTheRetiredAlias() {
		var now = 1L
		val releases = mutableListOf<Any>()
		val shared = Any()
		val distinct = Any()
		val retired = ownedKey(1)
		val retained = ownedKey(2)
		val next = ownedKey(3).copy(spineIndex = 8, hrefHash = "next")
		val cache = rasterCache<Any>(
			maxDiskBytes = 2,
			maxDecodedEntries = 2,
			encodedBytesPerValue = 1,
			clock = { now++ },
			release = releases::add
		)
		cache.protectChapter(retired.chapter)
		assertTrue(cache.write(retired, metadata(), shared).persisted)
		assertTrue(cache.write(retained, metadata(), shared).persisted)
		assertEquals(2, cache.metrics().diskEntries)
		assertEquals(2L, cache.metrics().diskBytes)
		assertEquals(2L, cache.metrics().diskByteLimit)

		cache.protectChapter(next.chapter)
		assertTrue(cache.write(next, metadata(), distinct).persisted)

		assertEquals(2, cache.metrics().diskEntries)
		assertTrue(cache.metrics().diskBytes <= cache.metrics().diskByteLimit)
		assertFalse(cache.contains(retired))
		assertTrue(cache.contains(retained))
		assertTrue(cache.contains(next))
		assertSame(shared, cache.read(retained)?.value)
		assertTrue(releases.isEmpty())
		assertTrue(cache.remove(retained))
		assertEquals(listOf(shared), releases)
		cache.close()
		assertEquals(1, releases.count { it === distinct })
	}

	@Test
	fun corruptEntryRemovalDoesNotReleaseAStillReferencedIdentity() {
		val releases = mutableListOf<Any>()
		val shared = Any()
		val corrupt = ownedKey(1)
		val retained = ownedKey(2)
		val cache = rasterCache<Any>(
			maxDecodedEntries = 2,
			decode = { shared },
			release = releases::add
		)
		assertTrue(cache.write(corrupt, metadata(), shared).persisted)
		assertTrue(cache.write(retained, metadata(), shared).persisted)
		cache.protectDecodedPageIndices(setOf(retained.visualPageOrdinal))
		cache.trimDecodedToProtectedWindow()
		cache.pathFor(corrupt).writeText("corrupt")

		assertNull(cache.read(corrupt))
		assertSame(shared, cache.read(retained)?.value)
		assertTrue(releases.isEmpty())
		assertTrue(cache.remove(retained))
		assertEquals(listOf(shared), releases)
	}

	@Test
	fun sameDigestReplacementDoesNotDuplicateIdentityReferences() {
		val releases = mutableListOf<Any>()
		val shared = Any()
		val replacement = Any()
		val cache = rasterCache<Any>(release = releases::add)
		val rasterKey = ownedKey(1)
		assertTrue(cache.write(rasterKey, metadata(), shared).persisted)
		assertTrue(cache.write(rasterKey, metadata(), shared).persisted)

		assertTrue(cache.write(rasterKey, metadata(), replacement).persisted)
		assertEquals(listOf(shared), releases)
		assertSame(replacement, cache.read(rasterKey)?.value)
		assertTrue(cache.remove(rasterKey))
		assertEquals(listOf(shared, replacement), releases)
	}

	@Test
	fun writeStartingAfterReleaseCallbackEntryFailsBeforeEncode() {
		val releaseEntered = CountDownLatch(1)
		val allowRelease = CountDownLatch(1)
		val encodeCounts = IdentityHashMap<Any, Int>()
		val releases = mutableListOf<Any>()
		val shared = Any()
		val replacement = Any()
		val cache = rasterCache<Any>(
			maxDecodedEntries = 1,
			encode = { value, target ->
				synchronized(encodeCounts) {
					encodeCounts[value] = (encodeCounts[value] ?: 0) + 1
				}
				target.writeText("raster")
				true
			},
			release = { value ->
				synchronized(releases) { releases += value }
				if (value === shared) {
					releaseEntered.countDown()
					check(allowRelease.await(5, TimeUnit.SECONDS))
				}
			}
		)
		assertTrue(cache.write(ownedKey(1), metadata(), shared).persisted)
		val eviction = thread(start = true) {
			cache.write(ownedKey(2), metadata(), replacement)
		}
		assertTrue(releaseEntered.await(5, TimeUnit.SECONDS))
		var result: ReaderPageRasterWriteResult? = null
		val writeFinished = CountDownLatch(1)
		val writer = thread(start = true) {
			result = cache.write(ownedKey(3), metadata(), shared)
			writeFinished.countDown()
		}

		val completedWhileReleaseBlocked = writeFinished.await(1, TimeUnit.SECONDS)
		allowRelease.countDown()
		eviction.join(5_000)
		writer.join(5_000)

		assertTrue(completedWhileReleaseBlocked)
		val writeResult = assertNotNull(result)
		assertFalse(writeResult.persisted)
		assertEquals(ReaderPageRasterValueOwnership.Store, writeResult.ownership)
		assertNull(writeResult.receipt)
		assertEquals(
			ReaderPageRasterWriteFailureReason.EncodeIdentityReleasing,
			writeResult.failureReason
		)
		assertEquals(1, synchronized(encodeCounts) { encodeCounts[shared] })
		assertFalse(eviction.isAlive)
		assertFalse(writer.isAlive)
		assertNull(cache.read(ownedKey(3)))
		cache.close()
		assertEquals(1, synchronized(releases) { releases.count { it === shared } })
	}

	@Test
	fun encodePinDefersLastAliasReleaseUntilEncodeAndAdoptionDecisionReturns() {
		val secondEncodeEntered = CountDownLatch(1)
		val allowSecondEncode = CountDownLatch(1)
		val releases = mutableListOf<Any>()
		val shared = Any()
		val sharedEncodeCount = AtomicInteger()
		val cache = rasterCache<Any>(
			encode = { value, target ->
				if (value === shared && sharedEncodeCount.incrementAndGet() == 2) {
					secondEncodeEntered.countDown()
					check(allowSecondEncode.await(5, TimeUnit.SECONDS))
				}
				target.writeText("raster")
				true
			},
			release = releases::add
		)
		assertTrue(cache.write(ownedKey(1), metadata(), shared).persisted)
		val writer = thread(start = true) {
			cache.write(ownedKey(2), metadata(), shared)
		}
		assertTrue(secondEncodeEntered.await(5, TimeUnit.SECONDS))

		assertTrue(cache.remove(ownedKey(1)))
		assertTrue(releases.isEmpty())
		allowSecondEncode.countDown()
		writer.join(5_000)
		assertFalse(writer.isAlive)
		assertSame(shared, cache.read(ownedKey(2))?.value)
		assertTrue(releases.isEmpty())
		assertTrue(cache.remove(ownedKey(2)))
		assertEquals(listOf(shared), releases)
	}

	@Test
	fun twoConcurrentEncodesOfSameIdentityReleaseOnlyAfterLastPin() {
		val bothEntered = CountDownLatch(2)
		val allowEncodes = CountDownLatch(1)
		val releases = mutableListOf<Any>()
		val shared = Any()
		val encodeCount = AtomicInteger()
		val cache = rasterCache<Any>(
			encode = { value, target ->
				if (value === shared && encodeCount.incrementAndGet() > 1) {
					bothEntered.countDown()
					check(allowEncodes.await(5, TimeUnit.SECONDS))
				}
				target.writeText("raster")
				true
			},
			release = releases::add
		)
		assertTrue(cache.write(ownedKey(0), metadata(), shared).persisted)
		val first = thread(start = true) {
			cache.write(ownedKey(1), metadata(), shared)
		}
		val second = thread(start = true) {
			cache.write(ownedKey(2), metadata(), shared)
		}
		assertTrue(bothEntered.await(5, TimeUnit.SECONDS))

		assertTrue(cache.remove(ownedKey(0)))
		assertTrue(releases.isEmpty())
		allowEncodes.countDown()
		first.join(5_000)
		second.join(5_000)
		assertFalse(first.isAlive)
		assertFalse(second.isAlive)
		assertTrue(cache.remove(ownedKey(1)))
		assertTrue(releases.isEmpty())
		assertTrue(cache.remove(ownedKey(2)))
		assertEquals(listOf(shared), releases)
	}

	@Test
	fun failedEncodeOfAlreadyOwnedIdentityStillReturnsStoreOwnership() {
		val shared = Any()
		var encodeCount = 0
		val releases = mutableListOf<Any>()
		val cache = rasterCache<Any>(
			encode = { _, target ->
				encodeCount += 1
				if (encodeCount == 1) target.writeText("raster")
				encodeCount == 1
			},
			release = releases::add
		)
		assertTrue(cache.write(ownedKey(1), metadata(), shared).persisted)

		val failed = cache.write(ownedKey(2), metadata(), shared)

		assertFalse(failed.persisted)
		assertEquals(ReaderPageRasterValueOwnership.Store, failed.ownership)
		assertTrue(releases.isEmpty())
		assertTrue(cache.remove(ownedKey(1)))
		assertEquals(listOf(shared), releases)
	}

	@Test
	fun persistOnlyRejectsDecodedIdentityBeforeEncode() {
		val shared = Any()
		var encodeCount = 0
		val cache = rasterCache<Any>(
			encode = { _, target ->
				encodeCount += 1
				target.writeText("raster")
				true
			}
		)
		assertTrue(cache.write(ownedKey(1), metadata(), shared).persisted)

		assertFailsWith<IllegalStateException> {
			cache.write(
				key = ownedKey(2),
				metadata = metadata(),
				value = shared,
				mode = ReaderPageRasterWriteMode.PersistOnly
			)
		}
		assertEquals(1, encodeCount)
	}

	@Test
	fun ownershipObserverTracksDecodedAdmissionAndReleaseButNotNoOps() {
		var mutations = 0
		val cache = rasterCache<Any>(
			maxDecodedEntries = 1,
			onOwnershipMutated = { mutations += 1 }
		)
		val rasterKey = ownedKey(1)

		assertTrue(cache.write(rasterKey, metadata(), Any()).persisted)
		assertEquals(1, cache.metrics().decodedEntries)
		val afterAdmission = mutations
		assertTrue(afterAdmission > 0)

		assertNotNull(cache.read(rasterKey))
		assertEquals(afterAdmission, mutations)
		assertTrue(cache.remove(rasterKey))
		assertEquals(0, cache.metrics().decodedEntries)
		assertTrue(mutations > afterAdmission)
		val afterRelease = mutations
		assertFalse(cache.remove(rasterKey))
		assertEquals(afterRelease, mutations)
	}

	@Test
	fun closeLeavesNoEncodePinsOrPinnedIdentitiesAndRetainsBounds() {
		val cache = rasterCache<Any>(maxDiskBytes = 4, maxDecodedEntries = 2)
		assertTrue(cache.write(ownedKey(1), metadata(), Any()).persisted)

		cache.close()

		val metrics = cache.metrics()
		assertEquals(0, metrics.decodedEntries)
		assertEquals(0, metrics.uniqueDecodedBitmaps)
		assertEquals(2, metrics.uniqueDecodedBitmapLimit)
		assertEquals(0, metrics.pendingDecodedReleases)
		assertEquals(0, metrics.activeEncodePins)
		assertEquals(0, metrics.encodePinnedIdentities)
		assertEquals(4L, metrics.diskByteLimit)
		assertTrue(metrics.diskBytes <= metrics.diskByteLimit)
	}

	@Test
	fun passiveRasterAliasRoundTripsThroughReopenedManifestUnderItsToken() {
		val fixture = fixture()
		val realized = key(chapterPageIndex = 1)
		assertTrue(fixture.cache.write(realized, metadata(), pngBytes("a")))

		assertTrue(fixture.cache.recordAlias(realized, "planned-a", "install-1"))
		assertEquals(realized, fixture.cache.aliasedKey("planned-a", "install-1"))

		val reopened = reopenedCache(fixture)
		assertEquals(realized, reopened.aliasedKey("planned-a", "install-1"))
		assertNull(reopened.aliasedKey("planned-a", "install-2"))
		assertNull(reopened.aliasedKey("planned-b", "install-1"))
	}

	@Test
	fun passiveRasterAliasRequiresTheRealizedRasterToBeStored() {
		val fixture = fixture()

		assertFalse(fixture.cache.recordAlias(key(chapterPageIndex = 1), "planned-a", "install-1"))
		assertNull(fixture.cache.aliasedKey("planned-a", "install-1"))
	}

	@Test
	fun passiveRasterAliasMovesExclusivelyToTheLatestRealizedRaster() {
		val fixture = fixture()
		val earlier = key(chapterPageIndex = 1)
		val latest = key(chapterPageIndex = 2)
		assertTrue(fixture.cache.write(earlier, metadata(), pngBytes("a")))
		assertTrue(fixture.cache.write(latest, metadata(), pngBytes("b")))

		assertTrue(fixture.cache.recordAlias(earlier, "planned-a", "install-1"))
		assertTrue(fixture.cache.recordAlias(latest, "planned-a", "install-1"))

		assertEquals(latest, fixture.cache.aliasedKey("planned-a", "install-1"))
		assertEquals(latest, reopenedCache(fixture).aliasedKey("planned-a", "install-1"))
		assertTrue(fixture.cache.remove(latest))
		assertNull(fixture.cache.aliasedKey("planned-a", "install-1"))
	}

	@Test
	fun passiveRasterAliasIsDroppedWithItsRemovedRaster() {
		val fixture = fixture()
		val realized = key(chapterPageIndex = 1)
		assertTrue(fixture.cache.write(realized, metadata(), pngBytes("a")))
		assertTrue(fixture.cache.recordAlias(realized, "planned-a", "install-1"))

		assertTrue(fixture.cache.remove(realized))

		assertNull(fixture.cache.aliasedKey("planned-a", "install-1"))
		assertNull(reopenedCache(fixture).aliasedKey("planned-a", "install-1"))
	}

	@Test
	fun passiveRasterAliasIsDroppedWhenDiskLruEvictsItsRaster() {
		var now = 1_000L
		val fixture = fixture(maxDiskBytes = 10L, maxDecodedEntries = 0, clock = { now++ })
		val first = key(chapterPageIndex = 1)
		assertTrue(fixture.cache.write(first, metadata(), pngBytes("a")))
		assertTrue(fixture.cache.recordAlias(first, "planned-a", "install-1"))
		assertTrue(fixture.cache.write(key(chapterPageIndex = 2), metadata(), pngBytes("b")))

		assertTrue(fixture.cache.write(key(chapterPageIndex = 3), metadata(), pngBytes("c")))

		assertFalse(fixture.cache.contains(first))
		assertNull(fixture.cache.aliasedKey("planned-a", "install-1"))
	}

	@Test
	fun passiveRasterAliasRequiresAnIntactRasterFile() {
		val fixture = fixture()
		val deleted = key(chapterPageIndex = 1)
		val resized = key(chapterPageIndex = 2)
		assertTrue(fixture.cache.write(deleted, metadata(), pngBytes("a")))
		assertTrue(fixture.cache.write(resized, metadata(), pngBytes("b")))
		assertTrue(fixture.cache.recordAlias(deleted, "planned-a", "install-1"))
		assertTrue(fixture.cache.recordAlias(resized, "planned-b", "install-1"))

		assertTrue(fixture.cache.pathFor(deleted).delete())
		fixture.cache.pathFor(resized).appendBytes(byteArrayOf(1))

		assertNull(fixture.cache.aliasedKey("planned-a", "install-1"))
		assertNull(fixture.cache.aliasedKey("planned-b", "install-1"))
	}

	@Test
	fun manifestWithoutPassiveRasterAliasFieldsStillLoads() {
		val fixture = fixture()
		val realized = key(chapterPageIndex = 1)
		assertTrue(fixture.cache.write(realized, metadata(), pngBytes("a")))
		assertFalse(fixture.cache.manifestPath().readText().contains("issuedDigest"))

		val reopened = reopenedCache(fixture)

		assertTrue(reopened.contains(realized))
		assertTrue(reopened.recordAlias(realized, "planned-a", "install-1"))
		assertEquals(realized, reopened.aliasedKey("planned-a", "install-1"))
	}

	@Test
	fun chapterRetentionKeepsCurrentAndPreviousChapterAcrossEveryProfileOfTheBook() {
		val fixture = fixture(maxDiskBytes = Long.MAX_VALUE, maxDecodedEntries = 0)
		val profiles = listOf(
			Triple("pagination-1", "layout-single", ReaderPageBitmapQuality.Balanced),
			Triple("pagination-2", "layout-spread", ReaderPageBitmapQuality.Balanced),
			Triple("pagination-1", "layout-single", ReaderPageBitmapQuality.High)
		)
		val book = (3..6).flatMap { spine ->
			profiles.map { (pagination, layout, quality) ->
				chapterKey(spine, pagination = pagination, layout = layout, quality = quality)
			}
		}
		val otherBook = (0..6).map { spine -> chapterKey(spine, publication = "publication-2") }
		(book + otherBook).forEach { rasterKey ->
			assertTrue(fixture.cache.write(rasterKey, metadata(), pngBytes(rasterKey.digest)))
		}
		val dropped = book.filter { rasterKey -> rasterKey.spineIndex <= 4 }
		val droppedPaths = dropped.map(fixture.cache::pathFor)
		droppedPaths.forEach { path -> assertTrue(path.isFile) }

		assertEquals(dropped.size, fixture.cache.discardChaptersBehind("publication-1", 6))

		dropped.forEach { rasterKey -> assertFalse(fixture.cache.contains(rasterKey)) }
		droppedPaths.forEach { path -> assertFalse(path.exists()) }
		book.filter { rasterKey -> rasterKey.spineIndex >= 5 }
			.forEach { rasterKey -> assertTrue(fixture.cache.contains(rasterKey)) }
		otherBook.forEach { rasterKey -> assertTrue(fixture.cache.contains(rasterKey)) }
		val manifest = fixture.cache.manifestPath().readText()
		dropped.forEach { rasterKey -> assertFalse(manifest.contains(rasterKey.digest)) }
		val reopened = reopenedCache(fixture, maxDiskBytes = Long.MAX_VALUE)
		dropped.forEach { rasterKey -> assertFalse(reopened.contains(rasterKey)) }
		book.filter { rasterKey -> rasterKey.spineIndex >= 5 }
			.forEach { rasterKey -> assertTrue(reopened.contains(rasterKey)) }
		otherBook.forEach { rasterKey -> assertTrue(reopened.contains(rasterKey)) }
		assertEquals(0, fixture.cache.discardChaptersBehind("publication-1", 6))
	}

	@Test
	fun finishedBooksArePurgedTwoDaysAfterTheirLastInteraction() {
		val fixture = fixture(maxDiskBytes = Long.MAX_VALUE, maxDecodedEntries = 0)
		var now = 1_000L
		val clocked = ReaderPageRasterCache(
			root = fixture.root,
			codec = ByteArrayRasterCodec(),
			maxDiskBytes = Long.MAX_VALUE,
			maxDecodedEntries = 0,
			clock = { now }
		)
		val finished = (0..2).map { spine -> chapterKey(spine, publication = "publication-1") }
		val unfinished = (0..2).map { spine -> chapterKey(spine, publication = "publication-2") }
		(finished + unfinished).forEach { rasterKey ->
			assertTrue(clocked.write(rasterKey, metadata(), pngBytes(rasterKey.digest)))
		}
		// Book 1 is finished while open; book 2 is merely left unfinished.
		assertEquals(0, clocked.retireFinishedBooks("publication-1", finished = true))
		assertEquals(0, clocked.retireFinishedBooks("publication-2", finished = false))

		// Within the grace period (measured from the last interaction) nothing is purged.
		now += ReaderPageRasterFinishedBookGraceMillis - 1
		assertEquals(0, clocked.retireFinishedBooks("publication-2", finished = false))
		finished.forEach { rasterKey -> assertTrue(clocked.contains(rasterKey)) }

		// After it, opening another book purges the finished one only.
		now += 2
		assertEquals(finished.size, clocked.retireFinishedBooks("publication-2", finished = false))
		finished.forEach { rasterKey ->
			assertFalse(clocked.contains(rasterKey))
			assertFalse(clocked.pathFor(rasterKey).exists())
		}
		unfinished.forEach { rasterKey -> assertTrue(clocked.contains(rasterKey)) }
		assertFalse(fixture.root.resolve(ReaderPageRasterFinishedBooksFileName).exists())
	}

	@Test
	fun theOpenBookAndRereadBooksAreNeverPurged() {
		val fixture = fixture(maxDiskBytes = Long.MAX_VALUE, maxDecodedEntries = 0)
		var now = 1_000L
		val clocked = ReaderPageRasterCache(
			root = fixture.root,
			codec = ByteArrayRasterCodec(),
			maxDiskBytes = Long.MAX_VALUE,
			maxDecodedEntries = 0,
			clock = { now }
		)
		val book = chapterKey(5, publication = "publication-1")
		assertTrue(clocked.write(book, metadata(), pngBytes(book.digest)))
		assertEquals(0, clocked.retireFinishedBooks("publication-1", finished = true))
		now += ReaderPageRasterFinishedBookGraceMillis * 3
		// The finished book itself is open: it is never purged under the reader.
		assertEquals(0, clocked.retireFinishedBooks("publication-1", finished = true))
		assertTrue(clocked.contains(book))
		// Reading back before the end clears the finished mark, so another book cannot purge it.
		assertEquals(0, clocked.retireFinishedBooks("publication-1", finished = false))
		assertEquals(0, clocked.retireFinishedBooks("publication-2", finished = false))
		assertTrue(clocked.contains(book))
	}

	@Test
	fun bookFinishedAtTheLastThreePercentOfPages() {
		assertFalse(readerBookFinished(visualPageOrdinal = 400, pageCount = 470))
		assertTrue(readerBookFinished(visualPageOrdinal = 455, pageCount = 470))
		assertTrue(readerBookFinished(visualPageOrdinal = 469, pageCount = 470))
		assertFalse(readerBookFinished(visualPageOrdinal = 5, pageCount = 0))
	}

	@Test
	fun wholeBookCannotCompleteAfterAnEarlierRasterIsEvicted() {
		val fixture = fixture(maxDecodedEntries = 0)
		val first = ownedKey(0).copy(pageCount = 2)
		val second = ownedKey(1).copy(pageCount = 2)
		val otherLayout = first.copy(paginationHash = "other-layout")
		assertTrue(fixture.cache.write(first, metadata(), pngBytes("first")))
		assertTrue(fixture.cache.write(second, metadata(), pngBytes("second")))
		assertTrue(fixture.cache.write(otherLayout, metadata(), pngBytes("other-layout")))
		assertTrue(fixture.cache.pathFor(first).delete())

		fun verify() = fixture.cache.markVerifiedBookPrepared(
			first.publicationHash, "landscape", setOf(first.paginationHash), first.quality, first.pageCount
		)
		val incomplete = verify()
		assertEquals(setOf(1), incomplete.durableOrdinals)
		assertFalse(incomplete.recorded)
		assertFalse(fixture.root.resolve(ReaderPageRasterPreparedBooksFileName).exists())
		assertTrue(fixture.cache.write(first, metadata(), pngBytes("first")))
		val complete = verify()
		assertEquals(setOf(0, 1), complete.durableOrdinals)
		assertTrue(complete.recorded)
	}

	@Test
	fun wholeBookDoesNotCountAnOlderLookOfAPageTheRunLeftOut() {
		// Paper settings keep the layout's name and page count, so page 1 of the older look matches.
		val fixture = fixture(maxDecodedEntries = 0)
		val first = ownedKey(0).copy(pageCount = 2)
		val older = ownedKey(1).copy(pageCount = 2, decorationHash = "older-paper")
		for (key in listOf(first, older)) assertTrue(fixture.cache.write(key, metadata(), pngBytes(key.digest)))

		val coverage = fixture.cache.markVerifiedBookPrepared(
			first.publicationHash, "landscape", setOf(first.paginationHash), first.quality, 2, unprepared = setOf(1)
		)
		assertEquals(setOf(0), coverage.durableOrdinals)
		assertFalse(coverage.recorded)
		assertFalse(fixture.root.resolve(ReaderPageRasterPreparedBooksFileName).exists())
	}

	@Test
	fun wholeBookCountsPagesStoredUnderThePlannedAndTheObservedLayoutName() {
		// Page 0 was captured live, pages 1 and 2 in the background.
		val fixture = fixture(maxDecodedEntries = 0)
		val live = ownedKey(0).copy(pageCount = 3, paginationHash = "navic-pagination-v1:1111")
		val background = listOf(1, 2).map { page -> ownedKey(page).copy(pageCount = 3, paginationHash = "2222") }
		(background + live).forEach { key ->
			assertTrue(fixture.cache.write(key, metadata(), pngBytes(key.digest)))
		}
		val names = ReaderPageRasterLayoutNames().apply { link(live.paginationHash, "2222") }
		for (name in listOf(live.paginationHash, "2222")) {
			val complete = fixture.cache.markVerifiedBookPrepared(
				live.publicationHash, "landscape", names.namesOf(name), live.quality, 3
			)
			assertEquals(setOf(0, 1, 2), complete.durableOrdinals)
			assertTrue(complete.recorded)
		}
		assertEquals(
			setOf("publication-1|landscape|navic-pagination-v1:1111", "publication-1|landscape|2222"),
			fixture.root.resolve(ReaderPageRasterPreparedBooksFileName).readLines().toSet()
		)
		// Both names keep their pages when the book is left far behind them.
		assertEquals(0, fixture.cache.discardChaptersBehind("publication-1", 90, "2222"))
	}

	@Test
	fun observedLayoutNameBelongsToThePlannedLayoutSeenLatest() {
		val names = ReaderPageRasterLayoutNames()
		assertEquals(setOf("small"), names.namesOf("small"))
		names.link("small", "observed")
		names.link("large", "observed")
		assertEquals(setOf("large", "observed"), names.namesOf("observed"))
		assertEquals(setOf("small", "observed"), names.namesOf("small"))
		names.link("small", "observed")
		assertEquals(setOf("small", "observed"), names.namesOf("observed"))
	}

	@Test
	fun preparedPaginationKeepsEveryChapterAndSurvivesPaginationPruning() {
		val fixture = fixture(maxDiskBytes = Long.MAX_VALUE, maxDecodedEntries = 0)
		val prepared = (0..6).map { spine -> chapterKey(spine, pagination = "navic-pagination-v1:1111") }
		val other = (0..6).map { spine -> chapterKey(spine, pagination = "navic-pagination-v1:2222") }
		(prepared + other).forEach { rasterKey ->
			assertTrue(fixture.cache.write(rasterKey, metadata(), pngBytes(rasterKey.digest)))
		}
		assertTrue(fixture.cache.markBookPrepared("publication-1", "landscape", setOf("navic-pagination-v1:1111")))
		assertFalse(fixture.cache.markBookPrepared("publication-1", "landscape", setOf("bad hash")))
		assertFalse(fixture.cache.markBookPrepared("publication-1", "sideways", setOf("navic-pagination-v1:2222")))

		// Real fingerprints are "version:hash". Only the unprepared pagination loses the chapters two or more behind.
		assertEquals(5, fixture.cache.discardChaptersBehind("publication-1", 6))
		prepared.forEach { rasterKey -> assertTrue(fixture.cache.contains(rasterKey)) }
		other.filter { it.spineIndex <= 4 }.forEach { rasterKey -> assertFalse(fixture.cache.contains(rasterKey)) }

		// #68: the record survives a reopen, and the other orientation is kept beside it.
		val reopened = reopenedCache(fixture, maxDiskBytes = Long.MAX_VALUE)
		assertEquals(0, reopened.discardChaptersBehind("publication-1", 6))
		assertTrue(reopened.markBookPrepared("publication-1", "portrait", setOf("navic-pagination-v1:2222")))
		assertEquals(0, reopened.discardChaptersBehind("publication-1", 6))
		prepared.forEach { rasterKey -> assertTrue(reopened.contains(rasterKey)) }

		// Preparing an orientation again replaces only that orientation's pagination.
		assertTrue(reopened.markBookPrepared("publication-1", "landscape", setOf("navic-pagination-v1:2222")))
		assertEquals(5, reopened.discardChaptersBehind("publication-1", 6))
		prepared.filter { it.spineIndex <= 4 }.forEach { rasterKey -> assertFalse(reopened.contains(rasterKey)) }
		assertEquals(
			setOf(
				"publication-1|portrait|navic-pagination-v1:2222",
				"publication-1|landscape|navic-pagination-v1:2222"
			),
			fixture.root.resolve(ReaderPageRasterPreparedBooksFileName).readLines().toSet()
		)
	}

	@Test
	fun supersededPaginationsBeyondTheMostRecentTwoAreDiscarded() {
		val fixture = fixture(maxDiskBytes = Long.MAX_VALUE, maxDecodedEntries = 0)
		var now = 1_000L
		val clocked = ReaderPageRasterCache(
			root = fixture.root,
			codec = ByteArrayRasterCodec(),
			maxDiskBytes = Long.MAX_VALUE,
			maxDecodedEntries = 0,
			clock = { now }
		)
		val paginations = listOf("font-a", "font-b", "font-c", "font-d")
		val keys = paginations.map { pagination ->
			now += 1_000L
			chapterKey(5, pagination = pagination).also { rasterKey ->
				assertTrue(clocked.write(rasterKey, metadata(), pngBytes(rasterKey.digest)))
			}
		}
		val otherBook = chapterKey(5, publication = "publication-2", pagination = "font-a")
		assertTrue(clocked.write(otherBook, metadata(), pngBytes(otherBook.digest)))

		assertEquals(1, clocked.discardChaptersBehind("publication-1", 5, currentPaginationHash = "font-d"))

		assertFalse(clocked.contains(keys[0]))
		assertFalse(clocked.pathFor(keys[0]).exists())
		keys.drop(1).forEach { rasterKey -> assertTrue(clocked.contains(rasterKey)) }
		assertTrue(clocked.contains(otherBook))
		assertEquals(0, clocked.discardChaptersBehind("publication-1", 5, currentPaginationHash = "font-d"))
	}

	@Test
	fun openBookKeepsEveryChapterAndTrimsOnlyWhenLeft() {
		val fixture = fixture(maxDiskBytes = Long.MAX_VALUE, maxDecodedEntries = 0)
		val behind = chapterKey(spineIndex = 1, visualPageOrdinal = 2)
		val current = chapterKey(spineIndex = 4, visualPageOrdinal = 10)
		listOf(behind, current).forEach { rasterKey ->
			assertTrue(fixture.cache.write(rasterKey, metadata(), pngBytes(rasterKey.digest)))
		}

		// While the book is open (no spine) every chapter stays, so going back needs no preparation.
		assertEquals(0, fixture.cache.discardChaptersBehind("publication-1", null))
		assertTrue(fixture.cache.contains(behind))
		// Leaving the book trims the chapters two or more behind where reading stopped.
		assertEquals(1, fixture.cache.discardChaptersBehind("publication-1", 4))
		assertFalse(fixture.cache.contains(behind))
		assertTrue(fixture.cache.contains(current))
	}

	@Test
	fun chapterRetentionNeverDiscardsThePinnedEncodedWindow() {
		val fixture = fixture(maxDiskBytes = Long.MAX_VALUE, maxDecodedEntries = 0)
		val pinnedBehind = chapterKey(spineIndex = 1, visualPageOrdinal = 9)
		val unpinnedBehind = chapterKey(spineIndex = 1, visualPageOrdinal = 2)
		val current = chapterKey(spineIndex = 4, visualPageOrdinal = 10)
		listOf(pinnedBehind, unpinnedBehind, current).forEach { rasterKey ->
			assertTrue(fixture.cache.write(rasterKey, metadata(), pngBytes(rasterKey.digest)))
		}
		fixture.cache.protectEncodedWindow(
			profile = current.profile,
			centerPageOrdinal = 10,
			pinnedPageOrdinals = setOf(9, 10, 11)
		)

		assertEquals(1, fixture.cache.discardChaptersBehind("publication-1", 4))

		assertTrue(fixture.cache.contains(pinnedBehind))
		assertTrue(fixture.cache.contains(current))
		assertFalse(fixture.cache.contains(unpinnedBehind))
	}

	@Test
	fun unlimitedDiskLimitNeverReportsCapacityWhileAnExplicitCapStillEvicts() {
		val unlimited = fixture(maxDiskBytes = ReaderPageRasterDiskMaxBytes, maxDecodedEntries = 0)
		assertEquals(Long.MAX_VALUE, unlimited.cache.metrics().diskByteLimit)
		unlimited.cache.protectEncodedWindow(
			profile = ownedKey(0).profile,
			centerPageOrdinal = 0,
			pinnedPageOrdinals = setOf(0, 1, 2)
		)
		(0 until 64).forEach { page ->
			val result = unlimited.cache.write(ownedKey(page), metadata(), ByteArray(4_096) { 1 })
			assertTrue(result.persisted)
			assertNull(result.failureReason)
		}
		assertEquals(64, unlimited.cache.metrics().diskEntries)

		val capped = fixture(maxDiskBytes = 3L, maxDecodedEntries = 0)
		capped.cache.protectEncodedWindow(
			profile = ownedKey(0).profile,
			centerPageOrdinal = 0,
			pinnedPageOrdinals = setOf(0, 1, 2)
		)
		(0..2).forEach { page ->
			assertTrue(capped.cache.write(ownedKey(page), metadata(), byteArrayOf(1)))
		}
		assertEquals(
			ReaderPageRasterWriteFailureReason.DiskCapacity,
			capped.cache.write(ownedKey(3), metadata(), byteArrayOf(1)).failureReason
		)
		assertEquals(3, capped.cache.metrics().diskEntries)
	}

	private fun chapterKey(
		spineIndex: Int,
		publication: String = "publication-1",
		pagination: String = "pagination-1",
		layout: String = "layout-1",
		quality: ReaderPageBitmapQuality = ReaderPageBitmapQuality.Balanced,
		visualPageOrdinal: Int = spineIndex * 10
	): ReaderPageRasterKey = key(chapterPageIndex = 0).copy(
		publicationHash = publication,
		paginationHash = pagination,
		spineIndex = spineIndex,
		hrefHash = "href-$spineIndex",
		visualPageOrdinal = visualPageOrdinal,
		layoutHash = layout,
		quality = quality
	)

	private fun reopenedCache(
		fixture: CacheFixture,
		maxDiskBytes: Long
	): ReaderPageRasterCache<ByteArray> =
		ReaderPageRasterCache(
			root = fixture.root,
			codec = ByteArrayRasterCodec(),
			maxDiskBytes = maxDiskBytes,
			maxDecodedEntries = 0
		)

	private fun reopenedCache(fixture: CacheFixture): ReaderPageRasterCache<ByteArray> =
		ReaderPageRasterCache(
			root = fixture.root,
			codec = ByteArrayRasterCodec(),
			maxDiskBytes = 1_024L,
			maxDecodedEntries = 0
		)

	private fun assertTrue(result: ReaderPageRasterWriteResult) {
		kotlin.test.assertTrue(result.persisted)
	}

	private fun assertFalse(result: ReaderPageRasterWriteResult) {
		kotlin.test.assertFalse(result.persisted)
	}

	private fun <T : Any> rasterCache(
		maxDiskBytes: Long = 1_024L,
		maxDecodedEntries: Int = 3,
		encodedBytesPerValue: Int = 1,
		clock: () -> Long = System::currentTimeMillis,
		encode: (T, File) -> Boolean = { _, target ->
			target.writeBytes(ByteArray(encodedBytesPerValue) { 1 })
			true
		},
		decode: (File) -> T? = { null },
		release: (T) -> Unit = {},
		onOwnershipMutated: () -> Unit = {}
	): ReaderPageRasterCache<T> {
		val root = createTempDirectory("navic-reader-page-raster-owners").toFile()
		return ReaderPageRasterCache(
			root = root,
			codec = object : ReaderPageRasterCodec<T> {
				override fun encode(value: T, target: File): Boolean =
					encode(value, target)

				override fun decode(source: File): T? = decode(source)

				override fun release(value: T) = release(value)
			},
			maxDiskBytes = maxDiskBytes,
			maxDecodedEntries = maxDecodedEntries,
			clock = clock,
			onOwnershipMutated = onOwnershipMutated
		)
	}

	private fun fixture(
		codec: ByteArrayRasterCodec = ByteArrayRasterCodec(),
		maxDiskBytes: Long = 1_024L,
		maxDecodedEntries: Int = 2,
		clock: () -> Long = System::currentTimeMillis,
		onDiagnostic: (String) -> Unit = {},
		onOwnershipMutated: () -> Unit = {}
	): CacheFixture {
		val root = createTempDirectory("navic-reader-page-raster-cache").toFile()
		return CacheFixture(
			root = root,
			cache = ReaderPageRasterCache(
				root = root,
				codec = codec,
				maxDiskBytes = maxDiskBytes,
				maxDecodedEntries = maxDecodedEntries,
				clock = clock,
				onDiagnostic = onDiagnostic,
				onOwnershipMutated = onOwnershipMutated
			)
		)
	}

	private fun key(chapterPageIndex: Int = 3) = ReaderPageRasterKey(
		publicationHash = "publication-1",
		paginationHash = "pagination-1",
		spineIndex = 7,
		hrefHash = "href-1",
		chapterPageIndex = chapterPageIndex,
		visualPageOrdinal = 11,
		viewportWidth = 1_200,
		viewportHeight = 1_800,
		layoutHash = "layout-1",
		decorationHash = "decoration-1",
		quality = ReaderPageBitmapQuality.Balanced
	)

	private fun ownedKey(page: Int): ReaderPageRasterKey =
		key(chapterPageIndex = page).copy(visualPageOrdinal = page)

	private fun metadata() = ReaderPageRasterMetadata(
		surfaceLeft = 10,
		surfaceTop = 20,
		surfaceRight = 1_210,
		surfaceBottom = 1_820,
		fullLeafRect = ReaderPageRasterRect(0, 0, 600, 900),
		leftLeafRect = null,
		gutterRect = null,
		rightLeafRect = null,
		reverseFaceColor = 0xffead9ae.toInt()
	)

	private fun pngBytes(label: String): ByteArray = "PNG:$label".encodeToByteArray()

	private data class CacheFixture(
		val root: File,
		val cache: ReaderPageRasterCache<ByteArray>
	)

	private class ByteArrayRasterCodec(
		private val failEncoding: Boolean = false
	) : ReaderPageRasterCodec<ByteArray> {
		var beforeEncode: (() -> Unit)? = null
		var decodeCalls = 0
			private set
		var releaseCalls = 0
			private set

		override fun encode(value: ByteArray, target: File): Boolean {
			beforeEncode?.invoke()
			if (failEncoding) return false
			target.writeBytes(value)
			return true
		}

		override fun decode(source: File): ByteArray? {
			decodeCalls += 1
			return source.readBytes().takeIf { bytes -> bytes.decodeToString().startsWith("PNG:") }
		}

		override fun release(value: ByteArray) {
			releaseCalls += 1
		}
	}
}
