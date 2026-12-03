package paige.navic.reader

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import paige.navic.domain.repositories.BinderyRepository
import paige.navic.util.core.Logger
import kotlin.coroutines.cancellation.CancellationException

private const val ReaderPaperStyleTag = "ReaderPaperStyles"

/** Bindery's paper-plan algorithm version this reader draws (docs/paper-plan.md in Bindery). */
const val ReaderPaperPlanVersion = 5

/** One file the plan references: its sha256, the stored extension and its role. */
data class ReaderPaperPlanFile(val sha256: String, val extension: String, val role: String)

/** A decoded v5 plan: the book's own paper choice, the raw plan and every file it references. */
data class ReaderPaperPlan(
	val choice: ReaderPaperChoice,
	val json: JsonObject,
	val files: Map<String, ReaderPaperPlanFile>
)

/** What the reader draws for one book. [plan] is the reader-side plan (URLs for shas) or null. */
data class ReaderPaperResolution(
	val stock: String,
	val effects: List<String>,
	val automatic: ReaderPaperChoice?,
	val plan: JsonObject?
) {
	companion object {
		val Modern = ReaderPaperResolution(ReaderPaperDefaultStock, emptyList(), null, null)
	}
}

// Bindery sends a MIME type for paper and effect files and a bare extension for the case kit ("png").
private val PaperFileExtensions = mapOf(
	"image/webp" to "webp",
	"image/png" to "png",
	"image/jpeg" to "jpg",
	"webp" to "webp",
	"png" to "png",
	"jpg" to "jpg",
	"jpeg" to "jpg"
)

private val PaperPlanJson = Json { ignoreUnknownKeys = true }

private fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

/**
 * Lenient decode of `/opds/books/{id}/paper-plan`: null for `{}` (Bindery's 404) or a version this
 * reader does not draw. A non-object root throws, so a broken payload is never cached.
 */
fun decodeReaderPaperPlan(json: String): ReaderPaperPlan? {
	val root = PaperPlanJson.parseToJsonElement(json).jsonObject
	if ((root["version"] as? JsonPrimitive)?.intOrNull != ReaderPaperPlanVersion) return null
	val files = buildMap {
		fun collect(list: JsonElement?) {
			(list as? JsonArray).orEmpty().forEach { entry ->
				val file = entry as? JsonObject ?: return@forEach
				val sha = file["sha256"].stringOrNull()?.trim()?.lowercase()
					?.takeIf { it.isReaderIllustrationSha256() } ?: return@forEach
				val type = file["type"].stringOrNull()?.trim()?.lowercase()
				val extension = PaperFileExtensions[type] ?: "webp".takeIf { type == null } ?: return@forEach
				put(sha, ReaderPaperPlanFile(sha, extension, file["role"].stringOrNull()?.trim()?.lowercase().orEmpty()))
			}
		}
		collect((root["stock"] as? JsonObject)?.get("files"))
		(root["effects"] as? JsonArray).orEmpty().forEach { collect((it as? JsonObject)?.get("files")) }
		collect((root["binding"] as? JsonObject)?.get("files"))
	}
	val effects = (root["paperEffects"] as? JsonArray).orEmpty().mapNotNull { it.stringOrNull() }
	return ReaderPaperPlan(
		choice = ReaderPaperChoice(normalizeReaderPaperStock(root["paperStock"].stringOrNull()), normalizeReaderPaperEffects(effects)),
		json = root,
		files = files
	)
}

/** Roles of a case kit's art in the plan's `binding.files`: kit-left, kit-left-mask, kit-spine-worn... */
const val ReaderBindingKitRolePrefix = "kit-"

/**
 * The reader-side case kit: the plan's kit name and geometry numbers, and `images` mapping each role
 * without its prefix (left, left-mask, spine-worn, right-burnt...) to the stored file URL. Null when
 * the kit's three base pieces are not all stored, so a half-downloaded kit never draws.
 */
internal fun readerBinding(binding: JsonObject?, files: List<ReaderPaperPlanFile>, urls: Map<String, String>): JsonObject? {
	binding ?: return null
	val images = files.mapNotNull { file ->
		urls[file.sha256]?.let { file.role.removePrefix(ReaderBindingKitRolePrefix) to it }
	}.toMap()
	if (listOf("left", "spine", "right").any { it !in images }) return null
	return JsonObject(
		binding.filterKeys { it != "files" } + ("images" to JsonObject(images.mapValues { JsonPrimitive(it.value) }))
	)
}

/** Paper-style files, kept permanently like book data (`<managed root>/reader-paper-styles/`). */
interface ReaderPaperStyleStorage {
	fun fileSizeBytes(sha256: String, extension: String): Long
	suspend fun writeFile(sha256: String, extension: String, bytes: ByteArray)
	fun fileUrl(sha256: String, extension: String): String
}

/** Where the plan and files come from; production delegates to BinderyRepository. */
interface ReaderPaperStyleSource {
	suspend fun planJson(bookId: Long): Result<String>
	suspend fun fileBytes(sha256: String): Result<ByteArray>
}

class BinderyReaderPaperStyleSource(private val repository: BinderyRepository) : ReaderPaperStyleSource {
	override suspend fun planJson(bookId: Long): Result<String> = repository.getPaperPlanJson(bookId)
	override suspend fun fileBytes(sha256: String): Result<ByteArray> = repository.getPaperStyleFileBytes(sha256)
}

/**
 * Resolves a book's paper: the per-book menu override, then the book's Bindery plan, then modern.
 * The plan's files for the chosen stock and effects are downloaded and verified once, then kept;
 * the reader gets the plan with every sha replaced by its stored file URL (null when missing).
 * Only the plan's own stock and effects have plan data: a menu choice the plan lacks keeps the
 * stock colour (7b) and the bundled overlays.
 */
class ReaderPaperStyleRepository(
	private val source: ReaderPaperStyleSource,
	private val storage: ReaderPaperStyleStorage
) {
	private val downloadLock = Mutex()

	suspend fun resolve(bookId: String, override: ReaderPaperOverride): ReaderPaperResolution {
		val numericId = bookId.trim().toLongOrNull()
		val plan = numericId?.let { id ->
			try {
				source.planJson(id).getOrNull()?.let(::decodeReaderPaperPlan)
			} catch (cancellation: CancellationException) {
				throw cancellation
			} catch (error: Throwable) {
				Logger.w(ReaderPaperStyleTag, "Paper plan unusable book=$id", error)
				null
			}
		}
		val choice = resolveReaderPaperChoice(override.stock, override.effects, plan?.choice)
		val readerPlan = plan?.let { readerPlan(it, choice) }
		Logger.i(
			ReaderPaperStyleTag,
			"Paper resolved book=$bookId stock=${choice.stock} effects=${choice.effects} " +
				"plan=${plan?.json?.get("planId").stringOrNull()?.take(12)} drawn=${readerPlan != null}"
		)
		return ReaderPaperResolution(choice.stock, choice.effects, plan?.choice, readerPlan)
	}

	private suspend fun readerPlan(plan: ReaderPaperPlan, choice: ReaderPaperChoice): JsonObject? {
		val stock = plan.json["stock"] as? JsonObject
		val stockFiles = if (stock?.get("name").stringOrNull() == choice.stock) {
			(stock?.get("files") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.get("sha256").stringOrNull() }
				.mapNotNull { plan.files[it.lowercase()] }
				.filter { it.role == "paper" }
		} else emptyList()
		val effects = (plan.json["effects"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
			.filter { it["name"].stringOrNull() in choice.effects }
		val needed = stockFiles + effects.flatMap { effect ->
			(effect["files"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.get("sha256").stringOrNull() }
				.mapNotNull { plan.files[it.lowercase()] }
		}
		// The case kit belongs to the plan's own stock (cloth for paper, paperback for pulp...): a menu
		// stock the plan lacks keeps the plain board. Compared on the plan's paperStock: a procedural
		// stock (polymer) has no stock art, so Bindery sends `stock: null` alongside its slate kit.
		val binding = (plan.json["binding"] as? JsonObject)
			?.takeIf { plan.choice.stock == choice.stock }
		val bindingFiles = (binding?.get("files") as? JsonArray).orEmpty().mapNotNull { entry ->
			val file = entry as? JsonObject ?: return@mapNotNull null
			file["sha256"].stringOrNull()?.lowercase()?.let { plan.files[it] }
		}.filter { it.role.startsWith(ReaderBindingKitRolePrefix) }
		if (needed.isEmpty() && effects.isEmpty() && bindingFiles.isEmpty()) return null
		val urls = ensureStored(needed + bindingFiles)
		fun mapShas(element: JsonElement): JsonElement = when (element) {
			is JsonObject -> JsonObject(element.filterKeys { it != "files" }.mapValues { mapShas(it.value) })
			is JsonArray -> JsonArray(element.map(::mapShas))
			is JsonPrimitive -> {
				val sha = element.stringOrNull()?.lowercase()
				when {
					sha == null || !sha.isReaderIllustrationSha256() -> element
					else -> urls[sha]?.let(::JsonPrimitive) ?: JsonNull
				}
			}
		}
		return buildJsonObject {
			put("version", ReaderPaperPlanVersion)
			plan.json["planId"].stringOrNull()?.let { put("planId", it) }
			put("material", plan.json["material"].stringOrNull() ?: "paper")
			put("stock", choice.stock)
			put("papers", JsonArray(stockFiles.mapNotNull { urls[it.sha256] }.map(::JsonPrimitive)))
			put("effects", JsonArray(effects.map(::mapShas)))
			readerBinding(binding, bindingFiles, urls)?.let { put("binding", it) }
		}
	}

	/** Downloads the missing files; returns sha -> URL for every stored one. */
	private suspend fun ensureStored(files: List<ReaderPaperPlanFile>): Map<String, String> = downloadLock.withLock {
		files.distinctBy { it.sha256 }.mapNotNull { file ->
			val stored = storage.fileSizeBytes(file.sha256, file.extension) > 0L || download(file)
			if (stored) file.sha256 to storage.fileUrl(file.sha256, file.extension) else null
		}.toMap()
	}

	private suspend fun download(file: ReaderPaperPlanFile): Boolean {
		val bytes = source.fileBytes(file.sha256).getOrNull() ?: return false
		if (bytes.readerIllustrationSha256() != file.sha256) {
			Logger.w(ReaderPaperStyleTag, "Paper style file hash mismatch sha=${file.sha256.take(12)}")
			return false
		}
		return try {
			storage.writeFile(file.sha256, file.extension, bytes)
			true
		} catch (cancellation: CancellationException) {
			throw cancellation
		} catch (error: Throwable) {
			Logger.w(ReaderPaperStyleTag, "Paper style file not stored sha=${file.sha256.take(12)}", error)
			false
		}
	}
}
