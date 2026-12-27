package paige.navic.reader

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import paige.navic.data.remote.bindery.binderyIllustrationImageUrl
import paige.navic.data.remote.bindery.binderyIllustrationLivingUrl
import paige.navic.data.remote.bindery.binderyIllustrationsIndexUrl
import paige.navic.data.remote.bindery.binderyIllustrationsReadinessUrl
import paige.navic.domain.manager.BinderyReaderPrefetcher
import paige.navic.domain.manager.ReaderPublicationPrefetch
import paige.navic.domain.repositories.BinderyMetadataCacheRecord
import paige.navic.domain.repositories.BinderyMetadataPayloadType
import paige.navic.domain.repositories.FakeBinderyApiClient
import paige.navic.domain.repositories.RecordingBinderyMetadataCache
import paige.navic.domain.repositories.configuredBinderyRepository
import paige.navic.ui.navigation.Screen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class ReaderIllustrationsTest {
	private val imageA = "plate-a".encodeToByteArray()
	private val imageB = "plate-b".encodeToByteArray()
	private val shaA = imageA.readerIllustrationSha256()
	private val shaB = imageB.readerIllustrationSha256()

	@Test
	fun routesAreCanonicalAndSameOrigin() {
		val base = "https://bindery.example.com/opds"
		assertEquals("https://bindery.example.com/api/v1/books/7/illustrations", binderyIllustrationsReadinessUrl(base, 7))
		assertEquals(
			"https://bindery.example.com/api/v1/books/7/illustrations/11/index",
			binderyIllustrationsIndexUrl(base, 7, 11, advertisedHref = null)
		)
		assertEquals(
			"https://bindery.example.com/api/v1/books/7/illustrations/11/index",
			binderyIllustrationsIndexUrl(base, 7, 11, "/api/v1/books/7/illustrations/11/index")
		)
		assertFailsWith<IllegalArgumentException> {
			binderyIllustrationsIndexUrl(base, 7, 11, "https://evil.example.com/api/v1/books/7/illustrations/11/index")
		}
		assertFailsWith<IllegalArgumentException> {
			binderyIllustrationsIndexUrl(base, 7, 11, "/api/v1/books/8/illustrations/11/index")
		}
		assertEquals(
			"https://bindery.example.com/api/v1/books/7/illustrations/images/$shaA",
			binderyIllustrationImageUrl(base, 7, shaA)
		)
		assertFailsWith<IllegalArgumentException> { binderyIllustrationImageUrl(base, 7, "../etc") }
	}

	@Test
	fun indexSkipsUnsupportedPositionsAndOffsets() {
		val index = decodeReaderIllustrationIndex(
			indexJson(
				placement("s1", shaA),
				placement("s2", shaB, position = "inline"),
				placement("s3", shaB, ebookStart = 120),
				placement("s4", "not-a-hash"),
				placement("s5", shaB, position = ReaderIllustrationPositionPlateBeforeBlock, ebookStart = 4812),
				placement("s6", shaB, position = ReaderIllustrationPositionPlateBeforeBlock, ebookStart = -1)
			),
			expectedBookId = 7,
			expectedEbookBookFileId = 11
		)

		assertEquals(listOf("s1", "s5"), index.placements.map { it.sceneId })
		assertEquals(4, index.rejectedPlacementCount)
		assertEquals("digest-1", index.digest)
		// A mid-chapter plate keeps its kind and offset; a chapter plate stays at byte 0.
		assertEquals(ReaderIllustrationPositionPlateBeforeChapter, index.placements[0].position)
		assertEquals(ReaderIllustrationPositionPlateBeforeBlock, index.placements[1].position)
		assertEquals(4812, index.placements[1].ebookStart)
	}

	@Test
	fun documentFiguresKeepTheirReplacedBlockRange() {
		val figure = { id: String, start: Int, end: String -> placement(id, shaB, position = ReaderIllustrationPositionFigureReplacesBlocks, ebookStart = start).dropLast(1) + end + "}" }
		val index = decodeReaderIllustrationIndex(
			indexJson(
				figure("note", 2588, ""","endBlock":2667,"ebookEnd":2684"""),
				figure("no-end", 2588, ""),
				figure("backwards", 2588, ""","endBlock":2500,"ebookEnd":2684"""),
				figure("empty", 2588, ""","endBlock":2667,"ebookEnd":2667""")
			),
			expectedBookId = 7,
			expectedEbookBookFileId = 11
		)

		assertEquals(listOf("note"), index.placements.map { it.sceneId })
		assertEquals(3, index.rejectedPlacementCount)
		val note = index.placements.single()
		assertEquals(ReaderIllustrationPositionFigureReplacesBlocks, note.position)
		assertEquals(2588, note.ebookStart)
		assertEquals(2667, note.endBlock)
		assertEquals(2684, note.ebookEnd)
	}

	@Test
	fun indexRejectsUnknownSchemaAndOtherFiles() {
		assertFailsWith<IllegalArgumentException> {
			decodeReaderIllustrationIndex(
				indexJson(placement("s1", shaA)).replace(ReaderIllustrationIndexSchema, "bindery.illustrations.index.v2"),
				expectedBookId = 7,
				expectedEbookBookFileId = 11
			)
		}
		assertFailsWith<IllegalArgumentException> {
			decodeReaderIllustrationIndex(indexJson(placement("s1", shaA)), expectedBookId = 7, expectedEbookBookFileId = 12)
		}
		assertFailsWith<IllegalArgumentException> {
			decodeReaderIllustrationIndex(indexJson(placement("s1", shaA)), expectedBookId = 8, expectedEbookBookFileId = 11)
		}
	}

	@Test
	fun prefetchStoresVerifiedImagesAndResolverKeepsOnlyOnDiskPlates() = runTest {
		val storage = MemoryIllustrationStorage()
		val repository = configuredBinderyRepository(
			FakeBinderyApiClient(
				illustrationsReadinessJson = ReadinessJson,
				illustrationsIndexJson = indexJson(placement("s1", shaA), placement("s2", shaB)),
				// s2's bytes do not match its hash, so it must not be stored.
				illustrationImages = mapOf(shaA to imageA, shaB to "tampered".encodeToByteArray())
			),
			RecordingBinderyMetadataCache()
		) { 10_000L }

		assertEquals(1, prefetchReaderIllustrations(repository, storage, "7"))
		assertEquals(setOf(shaA), storage.images.keys)

		val resolver = ReaderIllustrationResolver(repository, storage, scope = backgroundScope)
		val set = resolver.resolve("7", ebookBookFileId = null, enabled = true)
		assertEquals("digest-1", set.digest)
		assertEquals(listOf("s1"), set.placements.map { it.sceneId })
		assertEquals("asset://$shaA", set.placements.single().imageUrl)

		assertSame(ReaderIllustrationSet.None, resolver.resolve("7", ebookBookFileId = 11, enabled = false))
		assertSame(ReaderIllustrationSet.None, resolver.resolve("7", ebookBookFileId = 99, enabled = true))
	}

	@Test
	fun livingPlatesDecodeAndDownloadVerifiedLoopsAndRevealMaps() = runTest {
		val loop = "loop-mp4".encodeToByteArray()
		val reveal = "reveal-png".encodeToByteArray()
		val loopSha = loop.readerIllustrationSha256()
		val revealSha = reveal.readerIllustrationSha256()
		val living = ""","living":{"loopSha256":"$loopSha","revealSha256":"$revealSha","seconds":8,""" +
			""""fps":24,"loopBytes":${loop.size},"revealBytes":${reveal.size}}}"""
		val storage = MemoryIllustrationStorage()
		val calls = mutableListOf<String>()
		val repository = configuredBinderyRepository(
			FakeBinderyApiClient(
				illustrationsReadinessJson = ReadinessJson,
				illustrationsIndexJson = indexJson(placement("s1", shaA).dropLast(1) + living),
				illustrationImages = mapOf(shaA to imageA),
				illustrationLiving = mapOf("$loopSha.mp4" to loop, "$revealSha.png" to "tampered".encodeToByteArray()),
				callLog = calls
			),
			RecordingBinderyMetadataCache()
		) { 10_000L }

		assertEquals(1, prefetchReaderIllustrations(repository, storage, "7"))
		val set = ReaderIllustrationResolver(repository, storage, scope = backgroundScope)
			.resolve("7", ebookBookFileId = null, enabled = true)
		assertEquals(ReaderIllustrationLiving(loopSha, revealSha, 8.0, loop.size.toLong(), reveal.size.toLong()), set.placements.single().living)

		// The tampered reveal map is rejected; the verified loop is stored.
		assertEquals(1, prefetchReaderIllustrationLiving(repository, storage, "7"))
		assertEquals(setOf("$loopSha.mp4"), storage.living.keys)
		// Loops paused: a living plate is drawn grey for its one-time ink reveal at a level that colours
		// plates in, with or without its loop files on disk; off at the lower levels.
		val index = decodeReaderIllustrationIndex(indexJson(placement("s1", shaA).dropLast(1) + living), 7L, null)
		assertEquals(true, ReaderLivingPlateLoopsPaused)
		assertEquals(true, readerIllustrationSet(index, storage, living = true).placements.single().livingPlayable)
		storage.living["$revealSha.png"] = reveal
		assertEquals(true, readerIllustrationSet(index, storage, living = true).placements.single().livingPlayable)
		assertEquals(false, readerIllustrationSet(index, storage, living = false).placements.single().livingPlayable)
		// A plate Bindery does not mark living keeps its plain static plate.
		val plain = decodeReaderIllustrationIndex(indexJson(placement("s1", shaA)), 7L, null)
		assertEquals(false, readerIllustrationSet(plain, storage, living = true).placements.single().livingPlayable)
		assertEquals(0, prefetchReaderIllustrationLiving(repository, storage.also { it.free = 0L }, "7"))
		assertEquals(
			"https://bindery.example.com/api/v1/books/7/illustrations/living/$loopSha.mp4",
			binderyIllustrationLivingUrl("https://bindery.example.com", 7L, loopSha, "mp4")
		)
		assertFailsWith<IllegalArgumentException> { binderyIllustrationLivingUrl("https://bindery.example.com", 7L, loopSha, "exe") }
	}

	@Test
	fun advancedLoopsDecodeAndDownloadOnlyAtMagic() = runTest {
		val advanced = "advanced-mp4".encodeToByteArray()
		val advancedSha = advanced.readerIllustrationSha256()
		val fields = ""","livingAdvanced":{"loopSha256":"$advancedSha","loopBytes":${advanced.size},""" +
			""""posterSha256":"$shaA","seconds":8,"fps":16,"width":1024,"height":1536}}"""
		val storage = MemoryIllustrationStorage()
		val repository = configuredBinderyRepository(
			FakeBinderyApiClient(
				illustrationsReadinessJson = ReadinessJson,
				illustrationsIndexJson = indexJson(placement("s1", shaA).dropLast(1) + fields),
				illustrationImages = mapOf(shaA to imageA),
				illustrationLiving = mapOf("$advancedSha.mp4" to advanced)
			),
			RecordingBinderyMetadataCache()
		) { 10_000L }

		assertEquals(1, prefetchReaderIllustrations(repository, storage, "7"))
		val placement = ReaderIllustrationResolver(repository, storage, scope = backgroundScope)
			.resolve("7", ebookBookFileId = null, enabled = true).placements.single()
		assertEquals(null, placement.living)
		assertEquals(ReaderIllustrationLivingAdvanced(advancedSha, 8.0, advanced.size.toLong()), placement.livingAdvanced)

		// Moderate keeps the warp loops only; Magic also stores the verified advanced loop.
		assertEquals(0, prefetchReaderIllustrationLiving(repository, storage, "7"))
		assertEquals(1, prefetchReaderIllustrationLiving(repository, storage, "7", advanced = true))
		assertEquals(setOf("$advancedSha.mp4"), storage.living.keys)
		val index = decodeReaderIllustrationIndex(indexJson(placement("s1", shaA).dropLast(1) + fields), 7L, null)
		// Loops paused: the plate only inks in, whether or not its advanced loop is cached.
		assertEquals(true, readerIllustrationSet(index, storage, living = true).placements.single().livingPlayable)
		assertEquals(true, readerIllustrationSet(index, storage, living = true, advanced = true).placements.single().livingPlayable)
		// A saved Magic level no longer turns advanced loops on.
		assertEquals(false, readerLivingAdvancedEnabled(ReaderDragAnimationCanvas, ReaderAnimationLevelModerate))
		assertEquals(false, readerLivingAdvancedEnabled(ReaderDragAnimationCanvas, ReaderAnimationLevelMagic))
		assertEquals(false, readerLivingAdvancedEnabled(ReaderDragAnimationNone, ReaderAnimationLevelMagic))
		assertEquals(true, readerLivingPlatesEnabled(ReaderDragAnimationCanvas, ReaderAnimationLevelMagic))
	}

	@Test
	fun pausedLoopsAreNeverDownloadedEvenAtSavedMagic() = runTest {
		val loop = "loop-mp4".encodeToByteArray()
		val advanced = "advanced-mp4".encodeToByteArray()
		val loopSha = loop.readerIllustrationSha256()
		val advancedSha = advanced.readerIllustrationSha256()
		val fields = ""","living":{"loopSha256":"$loopSha","revealSha256":"$shaB","seconds":8,"fps":24,""" +
			""""loopBytes":${loop.size},"revealBytes":1},"livingAdvanced":{"loopSha256":"$advancedSha",""" +
			""""loopBytes":${advanced.size},"posterSha256":"$shaA","seconds":8,"fps":16,"width":1024,"height":1536}}"""
		val storage = MemoryIllustrationStorage()
		val calls = mutableListOf<String>()
		val repository = configuredBinderyRepository(
			FakeBinderyApiClient(
				illustrationsReadinessJson = ReadinessJson,
				illustrationsIndexJson = indexJson(placement("s1", shaA).dropLast(1) + fields),
				illustrationImages = mapOf(shaA to imageA),
				illustrationLiving = mapOf("$loopSha.mp4" to loop, "$advancedSha.mp4" to advanced),
				callLog = calls
			),
			RecordingBinderyMetadataCache()
		) { 10_000L }

		val set = ReaderIllustrationResolver(repository, storage, scope = backgroundScope).resolve(
			"7",
			ebookBookFileId = null,
			enabled = true,
			fetchMissing = true,
			living = readerLivingPlatesEnabled(ReaderDragAnimationCanvas, ReaderAnimationLevelMagic),
			advanced = readerLivingAdvancedEnabled(ReaderDragAnimationCanvas, ReaderAnimationLevelMagic)
		)
		testScheduler.advanceUntilIdle()

		assertEquals(true, set.placements.single().livingPlayable)
		assertEquals(emptyList(), calls.filter { it.startsWith("illustration-living:") })
		assertEquals(emptyMap(), storage.living)
	}

	@Test
	fun openFetchesPlatesAndPicksUpPlatesPublishedSinceAFreshCache() = runTest {
		val storage = MemoryIllustrationStorage()
		val cache = RecordingBinderyMetadataCache()
		val before = configuredBinderyRepository(
			FakeBinderyApiClient(
				illustrationsReadinessJson = ReadinessJson,
				illustrationsIndexJson = indexJson(placement("s1", shaA)),
				illustrationImages = mapOf(shaA to imageA)
			),
			cache
		) { 10_000L }
		// The first open fetches the plates itself.
		val first = ReaderIllustrationResolver(before, storage, scope = backgroundScope)
			.resolve("7", ebookBookFileId = 11, enabled = true)
		assertEquals(listOf("s1"), first.placements.map { it.sceneId })

		// A mid-chapter plate is published while the cached readiness is still fresh.
		val after = configuredBinderyRepository(
			FakeBinderyApiClient(
				illustrationsReadinessJson = ReadinessJson.replace("digest-1", "digest-2"),
				illustrationsIndexJson = indexJson(
					placement("s1", shaA),
					placement("s2", shaB, position = ReaderIllustrationPositionPlateBeforeBlock, ebookStart = 40)
				).replace("digest-1", "digest-2"),
				illustrationImages = mapOf(shaA to imageA, shaB to imageB)
			),
			cache
		) { 10_000L }
		val next = ReaderIllustrationResolver(after, storage, scope = backgroundScope)
			.resolve("7", ebookBookFileId = 11, enabled = true)
		assertEquals("digest-2", next.digest)
		assertEquals(listOf("s1", "s2"), next.placements.map { it.sceneId })
	}

	@Test
	fun republishedPlatesAreDeletedOneRefreshAfterTheyLeaveTheIndex() = runTest {
		val storage = MemoryIllustrationStorage()
		val cache = RecordingBinderyMetadataCache()
		fun repository(digest: String, sha: String, image: ByteArray) = configuredBinderyRepository(
			FakeBinderyApiClient(
				illustrationsReadinessJson = ReadinessJson.replace("digest-1", digest),
				illustrationsIndexJson = indexJson(placement("s1", sha)).replace("digest-1", digest),
				illustrationImages = mapOf(sha to image)
			),
			cache
		) { 10_000L }

		prefetchReaderIllustrations(repository("digest-1", shaA, imageA), storage, "7", forceRefresh = true)
		assertEquals(setOf(shaA), storage.images.keys)

		// The repaint replaces plate A with B. A may still be on screen, so it is only recorded.
		prefetchReaderIllustrations(repository("digest-2", shaB, imageB), storage, "7", forceRefresh = true)
		assertEquals(setOf(shaA, shaB), storage.images.keys)
		assertEquals(setOf("$shaA.webp"), storage.retired[7L])

		// The next complete refresh deletes A and clears the record; B stays.
		prefetchReaderIllustrations(repository("digest-3", shaB, imageB), storage, "7", forceRefresh = true)
		assertEquals(setOf(shaB), storage.images.keys)
		assertEquals(null, storage.retired[7L])
	}

	@Test
	fun retirementKeepsSharedFilesUntilOtherIndexesProveTheyAreUnreferenced() = runTest {
		val storage = MemoryIllustrationStorage().apply {
			images[shaA] = imageA
			retired[7L] = setOf("$shaA.webp")
		}
		val cache = RecordingBinderyMetadataCache()
		val other = BinderyMetadataCacheRecord(
			"other-edition", "https://bindery.example.com/opds", BinderyMetadataPayloadType.IllustrationsIndex,
			"book:8|ebook:11", indexJson(placement("shared", shaA)).replace("\"bookId\":7", "\"bookId\":8"), 1L
		)
		val repository = configuredBinderyRepository(
			FakeBinderyApiClient(
				illustrationsReadinessJson = ReadinessJson,
				illustrationsIndexJson = indexJson(placement("new", shaB))
			), cache
		) { 10_000L }

		cache.put(other)
		prefetchReaderIllustrations(repository, storage, "7")
		assertEquals(setOf(shaA), storage.images.keys)
		cache.put(other.copy(payloadJson = "{unreadable"))
		prefetchReaderIllustrations(repository, storage, "7")
		assertEquals(setOf(shaA), storage.images.keys)
		assertEquals(setOf("$shaA.webp"), storage.retired[7L])

		cache.put(other.copy(payloadJson = indexJson()))
		prefetchReaderIllustrations(repository, storage, "7")
		assertEquals(emptySet(), storage.images.keys)
		assertEquals(null, storage.retired[7L])
	}

	@Test
	fun noIndexAtAllDeletesNothing() = runTest {
		val storage = MemoryIllustrationStorage().apply {
			images[shaA] = imageA
			retired[7L] = setOf("$shaA.webp")
		}
		val repository = configuredBinderyRepository(
			FakeBinderyApiClient(illustrationsReadinessJson = ReadinessJson, illustrationsIndexJson = "{broken"),
			RecordingBinderyMetadataCache()
		) { 10_000L }

		prefetchReaderIllustrations(repository, storage, "7")

		assertEquals(setOf(shaA), storage.images.keys)
		assertEquals(setOf("$shaA.webp"), storage.retired[7L])
	}

	@Test
	fun aPlateThatReturnsBeforeItsDeletionIsKept() = runTest {
		val storage = MemoryIllustrationStorage().apply {
			images[shaA] = imageA
			retired[7L] = setOf("$shaA.webp")
		}
		val repository = configuredBinderyRepository(
			FakeBinderyApiClient(
				illustrationsReadinessJson = ReadinessJson,
				illustrationsIndexJson = indexJson(placement("s1", shaA)),
				illustrationImages = mapOf(shaA to imageA)
			),
			RecordingBinderyMetadataCache()
		) { 10_000L }

		prefetchReaderIllustrations(repository, storage, "7")

		assertEquals(setOf(shaA), storage.images.keys)
		assertEquals(null, storage.retired[7L])
	}

	@Test
	fun storedFileNamesCoverPlatesLoopsAndRevealMaps() {
		val loop = "a".repeat(64)
		val reveal = "b".repeat(64)
		val advanced = "c".repeat(64)
		val fields = ""","living":{"loopSha256":"$loop","revealSha256":"$reveal","seconds":8,"fps":24,"loopBytes":1,"revealBytes":1},""" +
			""""livingAdvanced":{"loopSha256":"$advanced","loopBytes":1,"posterSha256":"$shaA","seconds":8,"fps":16,"width":1024,"height":1536}}"""
		val index = decodeReaderIllustrationIndex(indexJson(placement("s1", shaA).dropLast(1) + fields), 7L, null)
		assertEquals(setOf("$shaA.webp", "$loop.mp4", "$reveal.png", "$advanced.mp4"), index.storedFileNames())
	}

	@Test
	fun fixtureReplacesCachedIndex() = runTest {
		val storage = MemoryIllustrationStorage().apply {
			images[shaB] = imageB
			fixtures[7L] = indexJson(placement("fixture", shaB)).replace("\"digest-1\"", "\"fixture-digest\"")
		}
		val repository = configuredBinderyRepository(FakeBinderyApiClient(), RecordingBinderyMetadataCache()) { 10_000L }

		val set = ReaderIllustrationResolver(repository, storage, scope = backgroundScope).resolve("7", ebookBookFileId = null, enabled = true)

		assertEquals("fixture-digest", set.digest)
		assertEquals(listOf("fixture"), set.placements.map { it.sceneId })
	}

	@Test
	fun missingIllustrationsRouteNeverFailsReaderPrefetch() = runTest {
		val calls = mutableListOf<String>()
		val repository = configuredBinderyRepository(
			FakeBinderyApiClient(callLog = calls),
			RecordingBinderyMetadataCache()
		) { 10_000L }
		val prefetcher = BinderyReaderPrefetcher(
			repository = repository,
			publication = ReaderPublicationPrefetch { reader -> calls += "publication:${reader.bookId}" },
			canPrefetch = { true },
			illustrations = MemoryIllustrationStorage(),
			scope = this
		)

		prefetcher.enqueue(listOf(reader("7"), reader("8")), highIntent = true)
		advanceUntilIdle()

		assertEquals(
			listOf("publication:7", "illustrations-readiness", "publication:8", "illustrations-readiness"),
			calls
		)
	}

	private fun reader(bookId: String) = Screen.Reader(
		title = "Book",
		publicationUrl = "https://bindery.example.com/opds/books/$bookId/resources/ebook-1",
		bookId = bookId,
		resourceHref = "/opds/books/$bookId/resources/ebook-1",
		kind = ReaderPublicationKind.Ebook
	)

	private fun placement(
		sceneId: String,
		sha256: String,
		position: String = ReaderIllustrationPositionPlateBeforeChapter,
		ebookStart: Int = 0
	): String =
		"""{"sceneId":"$sceneId","spineIndex":3,"ebookHref":"OEBPS/ch1.xhtml","ebookStart":$ebookStart,""" +
			""""width":1024,"height":1536,"imageHref":"/api/v1/books/7/illustrations/images/$sha256",""" +
			""""sha256":"$sha256","position":"$position"}"""

	private fun indexJson(vararg placements: String): String =
		"""{"schema":"$ReaderIllustrationIndexSchema","bookId":7,"ebookBookFileId":11,""" +
			""""coordinateBasis":{"extractor":"bindery-epub-text","extractorVersion":"1"},""" +
			""""spines":[{"spineIndex":3,"href":"OEBPS/ch1.xhtml","sourceHash":"a","extractedTextHash":"b"}],""" +
			""""placements":[${placements.joinToString(",")}],"digest":"digest-1"}"""
}

private const val ReadinessJson =
	"""{"bookId":7,"illustrationsStatus":"ready","files":[{"bookFileId":11,"status":"ready",""" +
		""""indexHref":"/api/v1/books/7/illustrations/11/index","digest":"digest-1"}]}"""

private class MemoryIllustrationStorage : ReaderIllustrationStorage {
	val images = linkedMapOf<String, ByteArray>()
	val fixtures = mutableMapOf<Long, String>()

	override fun imageSizeBytes(sha256: String): Long = images[sha256]?.size?.toLong() ?: 0L

	override suspend fun writeImage(sha256: String, bytes: ByteArray) {
		images[sha256] = bytes
	}

	override fun readFixtureIndexJson(bookId: Long): String? = fixtures[bookId]
	override suspend fun readFixtureIndexes(): List<String> = fixtures.values.toList()

	override fun imageUrl(sha256: String): String = "asset://$sha256"

	val living = linkedMapOf<String, ByteArray>()
	var free = Long.MAX_VALUE

	override fun livingFilePath(sha256: String, extension: String): String? =
		"$sha256.$extension".takeIf { it in living }

	override suspend fun writeLiving(sha256: String, extension: String, bytes: ByteArray) {
		living["$sha256.$extension"] = bytes
	}

	override fun freeSpaceBytes(): Long = free

	val retired = mutableMapOf<Long, Set<String>>()

	override fun retiredFileNames(bookId: Long): Set<String> = retired[bookId].orEmpty()

	override suspend fun setRetiredFileNames(bookId: Long, names: Set<String>) {
		if (names.isEmpty()) retired.remove(bookId) else retired[bookId] = names
	}

	override suspend fun deleteStoredFiles(names: Set<String>): Int = names.count { name ->
		if (name.endsWith(".webp")) images.remove(name.substringBeforeLast('.')) != null else living.remove(name) != null
	}
}
