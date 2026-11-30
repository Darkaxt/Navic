package paige.navic.reader

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import paige.navic.domain.repositories.BinderyRepository
import paige.navic.util.core.Logger
import kotlin.coroutines.cancellation.CancellationException

private const val ReaderPaperStyleTag = "ReaderPaperStyles"

/** One file of a stock or effect folder in Bindery's `/opds/paper-styles` index. */
data class ReaderPaperStyleFile(
	val role: String,
	val variant: Int,
	val sha256: String,
	val extension: String
)

data class ReaderPaperStyleFolder(
	val files: List<ReaderPaperStyleFile>,
	val params: JsonObject
)

data class ReaderPaperStylesIndex(
	val version: Int,
	val stocks: Map<String, ReaderPaperStyleFolder>,
	val effects: Map<String, ReaderPaperStyleFolder>
)

/** What the reader draws for one book: files are role -> WebView URLs, in variant order. */
data class ReaderPaperProfile(
	val stock: String,
	val effects: List<String>,
	val stockFiles: Map<String, List<String>>,
	val effectFiles: Map<String, Map<String, List<String>>>,
	val stockParams: JsonObject,
	val effectParams: Map<String, JsonObject>
) {
	companion object {
		val Modern = ReaderPaperProfile(
			stock = ReaderPaperDefaultStock,
			effects = emptyList(),
			stockFiles = emptyMap(),
			effectFiles = emptyMap(),
			stockParams = JsonObject(emptyMap()),
			effectParams = emptyMap()
		)
	}
}

private val PaperFileExtensions = mapOf(
	"image/webp" to "webp",
	"image/png" to "png",
	"image/jpeg" to "jpg"
)

private val PaperIndexJson = Json { ignoreUnknownKeys = true }

/** Lenient decode: malformed folders and files are skipped; a non-object root throws. */
fun decodeReaderPaperStylesIndex(json: String): ReaderPaperStylesIndex {
	val root = PaperIndexJson.parseToJsonElement(json).jsonObject
	fun folders(key: String, allowed: List<String>): Map<String, ReaderPaperStyleFolder> =
		(root[key] as? JsonObject).orEmpty().mapNotNull { (name, value) ->
			val folderName = name.trim().lowercase().takeIf { it in allowed } ?: return@mapNotNull null
			val folder = value as? JsonObject ?: return@mapNotNull null
			val files = (folder["files"] as? JsonArray).orEmpty().mapNotNull { entry ->
				val file = entry as? JsonObject ?: return@mapNotNull null
				val sha = (file["sha256"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
					?.takeIf { it.isReaderIllustrationSha256() } ?: return@mapNotNull null
				val role = (file["role"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
					?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
				val type = (file["type"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
				val extension = PaperFileExtensions[type] ?: "webp".takeIf { type == null } ?: return@mapNotNull null
				ReaderPaperStyleFile(role, (file["variant"] as? JsonPrimitive)?.intOrNull ?: 0, sha, extension)
			}
			folderName to ReaderPaperStyleFolder(files, folder["params"] as? JsonObject ?: JsonObject(emptyMap()))
		}.toMap()
	return ReaderPaperStylesIndex(
		version = (root["version"] as? JsonPrimitive)?.intOrNull ?: 0,
		stocks = folders("stocks", ReaderPaperStocks),
		effects = folders("effects", ReaderPaperEffects)
	)
}

/** Paper-style files, kept permanently like book data (`<managed root>/reader-paper-styles/`). */
interface ReaderPaperStyleStorage {
	fun fileSizeBytes(sha256: String, extension: String): Long
	suspend fun writeFile(sha256: String, extension: String, bytes: ByteArray)
	fun fileUrl(sha256: String, extension: String): String
}

/** Where the index and files come from; production delegates to BinderyRepository. */
interface ReaderPaperStyleSource {
	suspend fun indexJson(): Result<String>
	suspend fun fileBytes(sha256: String): Result<ByteArray>
}

class BinderyReaderPaperStyleSource(private val repository: BinderyRepository) : ReaderPaperStyleSource {
	override suspend fun indexJson(): Result<String> = repository.getPaperStylesIndexJson()
	override suspend fun fileBytes(sha256: String): Result<ByteArray> = repository.getPaperStyleFileBytes(sha256)
}

/**
 * Turns a book's [ReaderPaperChoice] into a [ReaderPaperProfile]. Missing files are downloaded and
 * verified once, then kept. A stock is used only when every file of its `paper` role is stored;
 * otherwise the reader keeps its built-in modern paper. An event effect (blood, water, soot) needs at
 * least one stored `mark`; wear is a modifier and needs no files.
 */
class ReaderPaperStyleRepository(
	private val source: ReaderPaperStyleSource,
	private val storage: ReaderPaperStyleStorage
) {
	private val downloadLock = Mutex()

	suspend fun profileFor(choice: ReaderPaperChoice): ReaderPaperProfile {
		val index = try {
			source.indexJson().getOrNull()?.let(::decodeReaderPaperStylesIndex)
		} catch (cancellation: CancellationException) {
			throw cancellation
		} catch (error: Throwable) {
			Logger.w(ReaderPaperStyleTag, "Paper styles index unusable", error)
			null
		}
		val stock = normalizeReaderPaperStock(choice.stock)
		val effects = normalizeReaderPaperEffects(choice.effects)
		if (index == null) {
			return ReaderPaperProfile.Modern.copy(effects = effects.filter { it == "wear" })
		}
		val stockFolder = index.stocks[stock]?.let { ensureStored(it) }
		val stockUsable = stockFolder != null && stockFolder.complete && "paper" in stockFolder.urls
		val usedStock = if (stockUsable) stock else ReaderPaperDefaultStock
		val usedStockFolder = if (stockUsable) stockFolder else index.stocks[ReaderPaperDefaultStock]?.let { ensureStored(it) }
		val effectFolders = effects.mapNotNull { effect ->
			val folder = index.effects[effect]?.let { ensureStored(it) }
			when {
				effect == "wear" -> effect to (folder ?: StoredFolder.Empty)
				folder != null && "mark" in folder.urls -> effect to folder
				else -> null
			}
		}.toMap()
		Logger.i(
			ReaderPaperStyleTag,
			"Paper profile requested=$stock used=$usedStock effects=${effectFolders.keys} index=${index.version}"
		)
		return ReaderPaperProfile(
			stock = usedStock,
			effects = effectFolders.keys.toList(),
			stockFiles = usedStockFolder?.urls.orEmpty(),
			effectFiles = effectFolders.mapValues { it.value.urls },
			stockParams = usedStockFolder?.params ?: JsonObject(emptyMap()),
			effectParams = effectFolders.mapValues { it.value.params }
		)
	}

	private class StoredFolder(
		val urls: Map<String, List<String>>,
		val params: JsonObject,
		val complete: Boolean
	) {
		companion object {
			val Empty = StoredFolder(emptyMap(), JsonObject(emptyMap()), complete = true)
		}
	}

	/** Downloads the folder's missing files; [StoredFolder.urls] lists only stored ones. */
	private suspend fun ensureStored(folder: ReaderPaperStyleFolder): StoredFolder = downloadLock.withLock {
		var paperComplete = true
		val urls = folder.files
			.sortedWith(compareBy({ it.role }, { it.variant }))
			.mapNotNull { file ->
				val stored = storage.fileSizeBytes(file.sha256, file.extension) > 0L || download(file)
				if (!stored && file.role == "paper") paperComplete = false
				if (stored) file.role to storage.fileUrl(file.sha256, file.extension) else null
			}
			.groupBy({ it.first }, { it.second })
		StoredFolder(urls, folder.params, paperComplete)
	}

	private suspend fun download(file: ReaderPaperStyleFile): Boolean {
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
