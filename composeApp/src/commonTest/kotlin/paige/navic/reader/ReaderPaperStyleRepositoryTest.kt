package paige.navic.reader

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReaderPaperStyleRepositoryTest {
	private class FakeSource(var index: Result<String>, val files: Map<String, ByteArray>) : ReaderPaperStyleSource {
		val fetched = mutableListOf<String>()
		var indexCalls = 0
		override suspend fun indexJson(): Result<String> = index.also { indexCalls++ }
		override suspend fun fileBytes(sha256: String): Result<ByteArray> {
			fetched += sha256
			return files[sha256]?.let { Result.success(it) } ?: Result.failure(IllegalStateException("404"))
		}
	}

	private class FakeStorage : ReaderPaperStyleStorage {
		val stored = mutableMapOf<String, ByteArray>()
		override fun fileSizeBytes(sha256: String, extension: String): Long = stored["$sha256.$extension"]?.size?.toLong() ?: 0L
		override suspend fun writeFile(sha256: String, extension: String, bytes: ByteArray) {
			stored["$sha256.$extension"] = bytes
		}
		override fun fileUrl(sha256: String, extension: String): String = "cache/$sha256.$extension"
	}

	private val pulpPaper1 = "pulp-paper-1".encodeToByteArray()
	private val pulpPaper2 = "pulp-paper-2".encodeToByteArray()
	private val pulpEdge = "pulp-edge".encodeToByteArray()
	private val bloodMark = "blood-mark".encodeToByteArray()
	private val all = listOf(pulpPaper1, pulpPaper2, pulpEdge, bloodMark).associateBy { it.readerIllustrationSha256() }

	private fun file(role: String, variant: Int, bytes: ByteArray) =
		"""{"role":"$role","variant":$variant,"href":"x","sha256":"${bytes.readerIllustrationSha256()}","bytes":${bytes.size},"type":"image/webp"}"""

	private val indexJson = """
		{"version":2,
		 "stocks":{"pulp":{"files":[${file("paper", 2, pulpPaper2)},${file("paper", 1, pulpPaper1)},${file("edge", 1, pulpEdge)}],
		                   "params":{"porosity":0.8}}},
		 "effects":{"blood":{"files":[${file("mark", 1, bloodMark)}],"params":{"strength":0.5}},
		            "glitter":{"files":[]}}}
	""".trimIndent()

	@Test
	fun emptyIndexResolvesToModern() = runTest {
		val source = FakeSource(Result.success("""{"version":2,"stocks":{},"effects":{}}"""), emptyMap())
		val profile = ReaderPaperStyleRepository(source, FakeStorage()).profileFor(ReaderPaperChoice("pulp", listOf("blood", "wear")))
		assertEquals("modern", profile.stock)
		assertEquals(listOf("wear"), profile.effects)
		assertTrue(source.fetched.isEmpty())
	}

	@Test
	fun downloadsOnlyMissingShas() = runTest {
		val storage = FakeStorage()
		storage.stored["${pulpPaper1.readerIllustrationSha256()}.webp"] = pulpPaper1
		val source = FakeSource(Result.success(indexJson), all)
		val profile = ReaderPaperStyleRepository(source, storage).profileFor(ReaderPaperChoice("pulp", listOf("blood")))
		assertEquals(setOf(pulpPaper2, pulpEdge, bloodMark).map { it.readerIllustrationSha256() }.toSet(), source.fetched.toSet())
		assertEquals("pulp", profile.stock)
		assertEquals(
			listOf("cache/${pulpPaper1.readerIllustrationSha256()}.webp", "cache/${pulpPaper2.readerIllustrationSha256()}.webp"),
			profile.stockFiles["paper"]
		)
		assertEquals(JsonPrimitive(0.8), profile.stockParams["porosity"])
		assertEquals(listOf("blood"), profile.effects)
		assertEquals(JsonPrimitive(0.5), profile.effectParams.getValue("blood")["strength"])

		source.fetched.clear()
		ReaderPaperStyleRepository(source, storage).profileFor(ReaderPaperChoice("pulp", listOf("blood")))
		assertTrue(source.fetched.isEmpty(), "stored files are never fetched again")
	}

	@Test
	fun offlineIndexFailureFallsBackToModern() = runTest {
		val source = FakeSource(Result.failure(IllegalStateException("offline")), all)
		val profile = ReaderPaperStyleRepository(source, FakeStorage()).profileFor(ReaderPaperChoice("pulp", listOf("blood")))
		assertEquals(ReaderPaperProfile.Modern, profile)
	}

	@Test
	fun missingPaperRoleFallsBackToModern() = runTest {
		val source = FakeSource(Result.success(indexJson), all - pulpPaper2.readerIllustrationSha256())
		val profile = ReaderPaperStyleRepository(source, FakeStorage()).profileFor(ReaderPaperChoice("pulp", emptyList()))
		assertEquals("modern", profile.stock)
		assertTrue(profile.stockFiles.isEmpty())
	}

	@Test
	fun tamperedFileIsRejected() = runTest {
		val tampered = all + (bloodMark.readerIllustrationSha256() to "other".encodeToByteArray())
		val storage = FakeStorage()
		val profile = ReaderPaperStyleRepository(FakeSource(Result.success(indexJson), tampered), storage)
			.profileFor(ReaderPaperChoice("pulp", listOf("blood")))
		assertEquals(emptyList(), profile.effects)
		assertEquals(0L, storage.fileSizeBytes(bloodMark.readerIllustrationSha256(), "webp"))
	}

	@Test
	fun unknownEffectSkipped() = runTest {
		val index = decodeReaderPaperStylesIndex(indexJson)
		assertEquals(setOf("blood"), index.effects.keys)
		val profile = ReaderPaperStyleRepository(FakeSource(Result.success(indexJson), all), FakeStorage())
			.profileFor(ReaderPaperChoice("pulp", listOf("glitter", "blood")))
		assertEquals(listOf("blood"), profile.effects)
	}
}
