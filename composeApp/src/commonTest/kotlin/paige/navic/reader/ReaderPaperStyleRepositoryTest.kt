package paige.navic.reader

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderPaperStyleRepositoryTest {
	private class FakeSource(var plan: Result<String>, val files: Map<String, ByteArray>) : ReaderPaperStyleSource {
		val fetched = mutableListOf<String>()
		val planBooks = mutableListOf<Long>()
		override suspend fun planJson(bookId: Long): Result<String> = plan.also { planBooks += bookId }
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

	private val paper1 = "pulp-paper-1".encodeToByteArray()
	private val paper2 = "pulp-paper-2".encodeToByteArray()
	private val bloodMark = "blood-mark".encodeToByteArray()
	private val bloodLiquid = "blood-liquid".encodeToByteArray()
	private val wear = "wear-1".encodeToByteArray()
	private val wearCut = "wear-cut-1".encodeToByteArray()
	private val all = listOf(paper1, paper2, bloodMark, bloodLiquid, wear, wearCut).associateBy { it.readerIllustrationSha256() }
	private fun sha(bytes: ByteArray) = bytes.readerIllustrationSha256()

	private fun file(role: String, bytes: ByteArray) =
		"""{"role":"$role","variant":1,"href":"x","sha256":"${sha(bytes)}","bytes":${bytes.size},"type":"image/webp"}"""

	private val planJson = """
		{"version":5,"book":4075,"planId":"abc123","paperStock":"pulp","paperEffects":["blood","wear"],"material":"pulp",
		 "stock":{"name":"pulp","files":[${file("paper", paper1)},${file("paper", paper2)}]},
		 "effects":[
		  {"name":"blood","files":[${file("mark", bloodMark)},${file("liquid", bloodLiquid)}],
		   "episodes":[{"at":0.12,"file":"${sha(bloodMark)}","role":"mark","x":0.5,"y":0.5,"width":0.4,"rotation":10,
		     "liquid":{"file":"${sha(bloodLiquid)}","flipY":true},"pages":[{"opacity":1},{"opacity":0.7,"dx":0.01}]}]},
		  {"name":"wear","files":[${file("wear", wear)},${file("cut", wearCut)}],"episodes":[],
		   "wear":{"variants":[{"file":"${sha(wear)}","cut":"${sha(wearCut)}"}],"leaves":[{"variant":0,"flipY":true}]}}]}
	""".trimIndent()

	private fun JsonObject.effect(name: String) =
		this["effects"]!!.jsonArray.map { it.jsonObject }.single { it["name"]!!.jsonPrimitive.content == name }

	@Test
	fun automaticDrawsThePlanWithStoredFileUrls() = runTest {
		val source = FakeSource(Result.success(planJson), all)
		val resolved = ReaderPaperStyleRepository(source, FakeStorage()).resolve("4075", ReaderPaperOverride())
		assertEquals(listOf(4075L), source.planBooks)
		assertEquals("pulp", resolved.stock)
		assertEquals(listOf("blood", "wear"), resolved.effects)
		assertEquals(ReaderPaperChoice("pulp", listOf("blood", "wear")), resolved.automatic)
		val plan = resolved.plan!!
		assertEquals("abc123", plan["planId"]!!.jsonPrimitive.content)
		assertEquals(listOf("cache/${sha(paper1)}.webp", "cache/${sha(paper2)}.webp"), plan["papers"]!!.jsonArray.map { it.jsonPrimitive.content })
		val episode = plan.effect("blood")["episodes"]!!.jsonArray.single().jsonObject
		assertEquals("cache/${sha(bloodMark)}.webp", episode["file"]!!.jsonPrimitive.content)
		assertEquals("cache/${sha(bloodLiquid)}.webp", episode["liquid"]!!.jsonObject["file"]!!.jsonPrimitive.content)
		assertEquals(true, episode["liquid"]!!.jsonObject["flipY"]!!.jsonPrimitive.content.toBoolean())
		assertNull(plan.effect("blood")["files"], "the reader gets no file lists")
		val variant = plan.effect("wear")["wear"]!!.jsonObject["variants"]!!.jsonArray.single().jsonObject
		assertEquals("cache/${sha(wearCut)}.webp", variant["cut"]!!.jsonPrimitive.content)
		assertEquals(all.keys, source.fetched.toSet())
	}

	@Test
	fun theMenuOverridesThePlanFieldByField() = runTest {
		val source = FakeSource(Result.success(planJson), all)
		val resolved = ReaderPaperStyleRepository(source, FakeStorage())
			.resolve("4075", ReaderPaperOverride(stock = "rag", effects = listOf("wear")))
		assertEquals("rag", resolved.stock)
		assertEquals(listOf("wear"), resolved.effects)
		val plan = resolved.plan!!
		assertEquals(JsonArray(emptyList()), plan["papers"], "the plan's pulp papers are not drawn on rag")
		assertEquals(listOf("wear"), plan["effects"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content })
		assertEquals(setOf(sha(wear), sha(wearCut)), source.fetched.toSet(), "only the chosen effects download")
	}

	@Test
	fun storedFilesAreNotDownloadedAgainAndBadHashesAreDropped() = runTest {
		val storage = FakeStorage()
		storage.stored["${sha(paper1)}.webp"] = paper1
		val files = all + (sha(bloodLiquid) to "tampered".encodeToByteArray())
		val source = FakeSource(Result.success(planJson), files)
		val plan = ReaderPaperStyleRepository(source, storage).resolve("4075", ReaderPaperOverride()).plan!!
		assertTrue(sha(paper1) !in source.fetched)
		val liquid = plan.effect("blood")["episodes"]!!.jsonArray.single().jsonObject["liquid"]!!.jsonObject
		assertEquals(JsonNull, liquid["file"], "an unverified file is not drawn")
		assertTrue("${sha(bloodLiquid)}.webp" !in storage.stored)
	}

	@Test
	fun noPlanResolvesToModernOrTheMenu() = runTest {
		val repository = ReaderPaperStyleRepository(FakeSource(Result.success("{}"), emptyMap()), FakeStorage())
		assertEquals(ReaderPaperResolution.Modern, repository.resolve("4075", ReaderPaperOverride()))
		val chosen = repository.resolve("4075", ReaderPaperOverride(stock = "vellum"))
		assertEquals("vellum", chosen.stock)
		assertNull(chosen.plan)
		val failed = ReaderPaperStyleRepository(FakeSource(Result.failure(IllegalStateException("offline")), emptyMap()), FakeStorage())
		assertEquals(ReaderPaperResolution.Modern, failed.resolve("4075", ReaderPaperOverride()))
	}

	private val kitLeft = "kit-left".encodeToByteArray()
	private val kitSpine = "kit-spine".encodeToByteArray()
	private val kitRight = "kit-right".encodeToByteArray()
	private val kitLeftBurnt = "kit-left-burnt".encodeToByteArray()
	private val kits = listOf(kitLeft, kitSpine, kitRight, kitLeftBurnt).associateBy { it.readerIllustrationSha256() }

	private fun kitFile(role: String, bytes: ByteArray) =
		"""{"role":"$role","sha256":"${sha(bytes)}","type":"png"}"""

	private fun planWithKit(vararg pieces: String) = planJson.removeSuffix("}") +
		""","binding":{"kit":"paperback","frame":22,"band":{"t":15,"r":18,"b":15,"l":18},"files":[${pieces.joinToString(",")}]}}"""

	@Test
	fun theCaseKitOfThePlanStockIsStoredAndMappedByRole() = runTest {
		val source = FakeSource(Result.success(planWithKit(
			kitFile("kit-left", kitLeft), kitFile("kit-spine", kitSpine), kitFile("kit-right", kitRight),
			kitFile("kit-left-burnt", kitLeftBurnt)
		)), all + kits)
		val binding = ReaderPaperStyleRepository(source, FakeStorage()).resolve("4075", ReaderPaperOverride()).plan!!["binding"]!!.jsonObject
		assertEquals("paperback", binding["kit"]!!.jsonPrimitive.content)
		assertEquals(15, binding["band"]!!.jsonObject["t"]!!.jsonPrimitive.content.toInt())
		assertNull(binding["files"], "the reader gets no file lists")
		val images = binding["images"]!!.jsonObject
		assertEquals("cache/${sha(kitLeft)}.png", images["left"]!!.jsonPrimitive.content)
		assertEquals("cache/${sha(kitLeftBurnt)}.png", images["left-burnt"]!!.jsonPrimitive.content)
		assertTrue(kits.keys.all { it in source.fetched })
	}

	@Test
	fun aProceduralStockWithoutStockArtStillGetsItsKit() = runTest {
		// Skyward (3699): polymer is procedural, so Bindery sends `stock: null` beside the slate kit.
		val polymer = """
			{"version":5,"book":3699,"planId":"8a60251da853","paperStock":"polymer","paperEffects":["wear"],"material":"polymer",
			 "stock":null,"effects":[{"name":"wear","files":[${file("wear", wear)},${file("cut", wearCut)}],"episodes":[],
			   "wear":{"variants":[{"file":"${sha(wear)}","cut":"${sha(wearCut)}"}],"leaves":[{"variant":0,"flipY":true}]}}],
			 "binding":{"kit":"slate","frame":32,"band":{"t":25,"r":28,"b":25,"l":29},
			   "files":[${kitFile("kit-left", kitLeft)},${kitFile("kit-spine", kitSpine)},${kitFile("kit-right", kitRight)}]}}
		""".trimIndent()
		val source = FakeSource(Result.success(polymer), all + kits)
		val plan = ReaderPaperStyleRepository(source, FakeStorage()).resolve("3699", ReaderPaperOverride()).plan!!
		val binding = plan["binding"]!!.jsonObject
		assertEquals("slate", binding["kit"]!!.jsonPrimitive.content)
		assertEquals("cache/${sha(kitRight)}.png", binding["images"]!!.jsonObject["right"]!!.jsonPrimitive.content)
		val onRag = ReaderPaperStyleRepository(FakeSource(Result.success(polymer), all + kits), FakeStorage())
			.resolve("3699", ReaderPaperOverride(stock = "rag")).plan
		assertNull(onRag?.get("binding"), "the slate kit is not drawn on a menu stock")
	}

	@Test
	fun aMenuStockOrAnIncompleteKitKeepsThePlainBoard() = runTest {
		val full = planWithKit(kitFile("kit-left", kitLeft), kitFile("kit-spine", kitSpine), kitFile("kit-right", kitRight))
		val rag = FakeSource(Result.success(full), all + kits)
		val onRag = ReaderPaperStyleRepository(rag, FakeStorage()).resolve("4075", ReaderPaperOverride(stock = "rag")).plan
		assertNull(onRag?.get("binding"), "the pulp kit is not drawn on rag")
		assertTrue(sha(kitLeft) !in rag.fetched)
		val missingRight = FakeSource(Result.success(full), all + kits - sha(kitRight))
		val plan = ReaderPaperStyleRepository(missingRight, FakeStorage()).resolve("4075", ReaderPaperOverride()).plan!!
		assertNull(plan["binding"], "a kit without all three pieces never draws")
	}

	@Test
	fun otherPlanVersionsAreNotDrawn() {
		assertNull(decodeReaderPaperPlan(planJson.replace("\"version\":5", "\"version\":4")))
		assertEquals(ReaderPaperChoice("pulp", listOf("blood", "wear")), decodeReaderPaperPlan(planJson)!!.choice)
		assertEquals(JsonPrimitive("abc123"), decodeReaderPaperPlan(planJson)!!.json["planId"])
	}
}
