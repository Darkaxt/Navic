package paige.navic.reader

import android.graphics.BitmapFactory
import android.graphics.Color
import android.content.Context
import android.os.Build
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.w3c.dom.Element
import org.w3c.dom.NodeList
import paige.navic.domain.manager.ReaderPublicationPrefetch
import paige.navic.domain.manager.forgetReaderPreparedEdition
import paige.navic.domain.manager.readerPreparedEditionKey
import paige.navic.domain.repositories.BinderyRepository
import paige.navic.ui.navigation.Screen
import paige.navic.ui.screens.reader.purgeReaderPageRastersForPublication
import paige.navic.util.core.Logger

internal const val ReaderPublicationCachePathPrefix = "/reader-cache/"
private const val ReaderPublicationCachePublicationDirectory = "reader-publications"
private const val ReaderPublicationFetchLogTag = "ReaderPublicationRuntime"
/** The cached file's server ETag, beside it, so an in-place rewrite on the server is noticed. */
private const val ReaderPublicationEtagFileName = "publication.etag"
/**
 * During a replacement the old book stands beside the new one, with the new one's ETag (empty: none) in a
 * file of its own. Both found at an open: the replacement was interrupted.
 */
private const val ReaderPreviousPublicationSuffix = ".previous"
private const val ReaderPendingEtagFileName = "$ReaderPublicationEtagFileName.next"
private const val ReaderPublicationRevalidationTimeoutMillis = 4_000L

/** One writer per cached book, process-wide: a reader open during a background prefetch waits instead of double-writing. */
private val ReaderPublicationResolveLocks = ConcurrentHashMap<String, Mutex>()

data class ReaderPublicationResourceRequest(
	val bookId: String,
	val title: String,
	val resourceHref: String,
	val sourceUrl: String,
	val kind: ReaderPublicationKind,
	val format: ReaderPublicationFormat = ReaderPublicationFormat.Epub,
	val mediaOverlayEnabled: Boolean,
	val externalShellCoverHref: String? = null
)

data class ReaderResolvedPublicationResource(
	val publicationUrl: String,
	val publicationFile: File,
	val sessionLease: ReaderSessionLease,
	val resourceHref: String,
	val sourceUrl: String,
	val cacheKey: String,
	val fromCache: Boolean,
	val shellCoverUrl: String? = null,
	val shellCoverTint: String? = null,
	val requestHeaders: Map<String, String> = emptyMap()
)

/** A server resource's current validator (see BinderyResourceValidator). */
data class ReaderPublicationValidator(
	val etag: String?,
	val contentLength: Long?
)

/**
 * Whether a cached publication still matches the server. Unknown (offline, no ETag) keeps the cache.
 * A copy cached before ETags were recorded is adopted when its length matches the server's.
 */
internal fun readerCachedPublicationIsCurrent(
	localLength: Long,
	storedEtag: String?,
	validator: ReaderPublicationValidator?
): Boolean {
	val etag = validator?.etag?.takeIf { it.isNotBlank() } ?: return true
	if (storedEtag != null) return storedEtag == etag
	val length = validator.contentLength ?: return true
	return length == localLength
}

class BinderyReaderPublicationResolver(
	private val fetchResourceBytes: suspend (String) -> ByteArray,
	private val cacheRoot: File,
	private val fetchResourceValidator: (suspend (String) -> ReaderPublicationValidator?)? = null,
	/** Background work leaves a cached book alone while a reader shows it; the next open renews it. */
	private val keepOpenPublications: Boolean = false,
	private val onReplacing: (ReaderPublicationResourceRequest) -> Unit = {}
) {
	suspend fun resolve(request: ReaderPublicationResourceRequest): ReaderResolvedPublicationResource {
		val resourceHref = request.safeResourceHref()
		val cacheKey = request.readerPublicationCacheKey()
		// #93 F5: the book write (with fsync), the cover ZIP read and the ETag files stay off the main thread.
		return ReaderPublicationResolveLocks.computeIfAbsent(cacheKey) { Mutex() }.withLock {
			withContext(Dispatchers.IO) { resolveLocked(request, resourceHref, cacheKey) }
		}
	}

	private suspend fun resolveLocked(
		request: ReaderPublicationResourceRequest,
		resourceHref: String,
		cacheKey: String
	): ReaderResolvedPublicationResource {
		val publicationExtension = request.publicationExtension()
		val publicationFile = File(
			File(cacheRoot, "$ReaderPublicationCachePublicationDirectory/$cacheKey"),
			"publication.$publicationExtension"
		)
		finishInterruptedReplacement(request, publicationFile, cacheKey)
		val cached = publicationFile.isFile && publicationFile.length() > 0L
		val devSource = request.shouldFetchReaderDevSourceUrl(resourceHref)
		val inUse = cached && keepOpenPublications && ReaderOpenPublications.isOpen(cacheKey)
		val validator = if (devSource || inUse) null else currentValidator(resourceHref)
		val etagFile = File(publicationFile.parentFile, ReaderPublicationEtagFileName)
		val storedEtag = if (cached) etagFile.readStoredEtag() else null
		val current = cached && readerCachedPublicationIsCurrent(publicationFile.length(), storedEtag, validator)
		if (cached && !current) {
			Logger.i(
				ReaderPublicationFetchLogTag,
				"Reader publication changed on the server cacheKey=$cacheKey stored=${storedEtag ?: "none"} " +
					"server=${validator?.etag} localBytes=${publicationFile.length()} serverBytes=${validator?.contentLength}"
			)
		}
		val reused = if (current) {
			validator?.etag?.takeIf { it.isNotBlank() && it != storedEtag }?.let(etagFile::writeStoredEtag)
			true
		} else {
			val etag = validator?.etag?.takeIf { it.isNotBlank() }
			try {
				val bytes = if (devSource) request.fetchReaderDevSourceBytes() else fetchResourceBytes(resourceHref)
				publicationFile.writeBytesAtomically(bytes) { staged ->
					val valid = try {
						staged.isReaderPublication(publicationExtension)
					} catch (error: CancellationException) {
						throw error
					} catch (error: Exception) {
						if (cached) throw error
						false
					}
					if (!valid) {
						check(!cached) { "Downloaded reader publication is not a valid $publicationExtension file" }
						Logger.w(ReaderPublicationFetchLogTag, "Opening first $publicationExtension download despite an unrecognized format")
					}
					if (cached) {
						replaceCached(request, staged, etag, publicationFile, cacheKey)
					} else {
						staged.moveOver(publicationFile)
						if (etag != null) etagFile.writeStoredEtag(etag) else etagFile.delete()
					}
				}
				false
			} catch (error: CancellationException) {
				throw error
			} catch (error: Exception) {
				// With the old book still aside nothing here is safe to show; the next open puts it right.
				if (!cached || publicationFile.replacementIsPending()) throw error
				Logger.w(ReaderPublicationFetchLogTag, "Keeping the cached publication after replacement failed", error)
				true
			}
		}
		return request.resolvedPublicationResource(publicationFile, resourceHref, cacheKey, reused, publicationExtension)
			.withExternalShellCover(request.externalShellCoverHref, fetchResourceBytes)
			.withShellCoverTint()
	}

	/** The old book stays aside until everything made from it is gone; any failure before that puts it back. */
	private fun replaceCached(
		request: ReaderPublicationResourceRequest,
		staged: File,
		etag: String?,
		publicationFile: File,
		cacheKey: String
	) {
		val previous = publicationFile.previousPublication()
		check(!previous.exists()) { "An earlier replacement is not finished" }
		publicationFile.pendingEtag().writeBytesAtomically(etag.orEmpty().encodeToByteArray())
		publicationFile.moveOver(previous)
		try {
			staged.moveOver(publicationFile)
			dropDerivedFiles(request, publicationFile, cacheKey)
		} catch (error: Throwable) {
			runCatching { publicationFile.returnToPreviousPublication() }.onFailure { error.addSuppressed(it) }
			throw error
		}
		publicationFile.finishReplacement()
	}

	/** The app stopped inside [replaceCached]: the old pages may still be there beside the new book. */
	private fun finishInterruptedReplacement(
		request: ReaderPublicationResourceRequest,
		publicationFile: File,
		cacheKey: String
	) {
		if (!publicationFile.previousPublication().isFile) return
		val promoted = publicationFile.isFile && publicationFile.length() > 0L
		val finished = promoted && runCatching {
			// Without its pending ETag the replacement was complete: the pages are the new book's.
			if (publicationFile.replacementIsPending()) dropDerivedFiles(request, publicationFile, cacheKey)
		}
			.onFailure { Logger.w(ReaderPublicationFetchLogTag, "Returning to the previous publication", it) }
			.isSuccess
		if (finished) publicationFile.finishReplacement() else publicationFile.returnToPreviousPublication()
	}

	/**
	 * Cover, stored pages and extracted audio belong to the old bytes. The pages go last: the rest can be
	 * made again from the old book, so a failure in any step leaves the old book with its pages.
	 */
	private fun dropDerivedFiles(request: ReaderPublicationResourceRequest, publicationFile: File, cacheKey: String) {
		StorytellerReadaloudAudioCache.discardSession(cacheRoot, cacheKey)
		publicationFile.parentFile?.deleteExtractedShellCovers()
		onReplacing(request)
		purgeReaderPageRastersForPublication(
			rasterRoot = cacheRoot.resolve(ReaderPageRasterStorageDirectoryName).resolve(ReaderPageRasterStorageVersion),
			publicationUrl = readerPublicationAssetUrl(
				"$ReaderPublicationCachePublicationDirectory/$cacheKey/${publicationFile.name}"
			)
		)
	}

	/** Never blocks an open for long, and never fails it: an unknown validator keeps the cached book. */
	private suspend fun currentValidator(resourceHref: String): ReaderPublicationValidator? {
		val fetch = fetchResourceValidator ?: return null
		return try {
			withTimeoutOrNull(ReaderPublicationRevalidationTimeoutMillis) { fetch(resourceHref) }
		} catch (error: CancellationException) {
			throw error
		} catch (error: Exception) {
			Logger.w(ReaderPublicationFetchLogTag, "Reader publication revalidation failed", error)
			null
		}
	}
}

private fun File.readStoredEtag(): String? =
	runCatching { takeIf(File::isFile)?.readText()?.trim()?.takeIf { it.isNotEmpty() } }.getOrNull()

private fun File.writeStoredEtag(etag: String) {
	runCatching { writeBytesAtomically(etag.encodeToByteArray()) }
}

private fun File.deleteExtractedShellCovers() {
	listFiles().orEmpty()
		.filter { file -> file.isFile && file.name.startsWith("cover.") }
		.forEach { file -> check(file.delete() || !file.exists()) { "Old shell cover could not be removed" } }
}

/** The publications that readers show now, by cache key. */
internal object ReaderOpenPublications {
	private val counts = mutableMapOf<String, Int>()

	fun isOpen(cacheKey: String): Boolean = synchronized(counts) { cacheKey in counts }

	/** Call the result once, when the reader is gone. */
	fun open(cacheKey: String): () -> Unit {
		synchronized(counts) { counts[cacheKey] = (counts[cacheKey] ?: 0) + 1 }
		return {
			synchronized(counts) {
				val left = (counts[cacheKey] ?: 1) - 1
				if (left > 0) counts[cacheKey] = left else counts.remove(cacheKey)
			}
		}
	}
}

/** The single reader-to-request mapping shared by reader opens and background prefetch, so cache keys cannot drift. */
internal fun Screen.Reader.toPublicationResourceRequest(): ReaderPublicationResourceRequest {
	val preferredShellCoverUrl = readerPreferredShellCoverUrl()
	val externalShellCoverHref = preferredShellCoverUrl?.takeUnless { it.isLocalReaderPublicationUrl() }
	return ReaderPublicationResourceRequest(
		bookId = bookId,
		title = title,
		resourceHref = resourceHref,
		sourceUrl = publicationUrl,
		kind = kind,
		format = publicationFormat,
		mediaOverlayEnabled = mediaOverlayEnabled,
		externalShellCoverHref = externalShellCoverHref
	)
}

internal fun Screen.Reader.readerPreferredShellCoverUrl(): String? =
	fullscreenCoverUrl?.trim()?.takeIf { it.isNotEmpty() }

/** Local or href-less publications open as-is; nothing is resolved into the publication cache for them. */
internal fun Screen.Reader.readerDirectPublicationUrl(): String? =
	publicationUrl.takeIf { resourceHref.isBlank() || it.isLocalReaderPublicationUrl() }

internal fun String.isLocalReaderPublicationUrl(): Boolean =
	startsWith("file:", ignoreCase = true) ||
	startsWith("content:", ignoreCase = true) ||
	startsWith("${ReaderWebRuntime.AssetLoaderOrigin}$ReaderPublicationCachePathPrefix", ignoreCase = true)

internal suspend fun BinderyRepository.readerPublicationValidator(path: String): ReaderPublicationValidator? =
	getResourceValidator(path).getOrNull()?.let { validator ->
		ReaderPublicationValidator(etag = validator.etag, contentLength = validator.contentLength)
	}

internal fun forgetPreparedReaderPublication(request: ReaderPublicationResourceRequest) {
	readerPreferenceManager()?.forgetReaderPreparedEdition(
		editionKey = readerPreparedEditionKey(request.bookId, request.kind, request.format, request.resourceHref),
		bookId = request.bookId
	)
}

internal fun binderyReaderPublicationResolver(
	context: Context,
	repository: BinderyRepository,
	keepOpenPublications: Boolean = false
): BinderyReaderPublicationResolver =
	BinderyReaderPublicationResolver(
		fetchResourceBytes = { path ->
			Logger.i(
				ReaderPublicationFetchLogTag,
				"Fetching reader publication resource path=${readerPublicationResourceLogLabel(path)}"
			)
			repository.getResourceBytes(path).getOrThrow().also { bytes ->
				Logger.i(
					ReaderPublicationFetchLogTag,
					"Fetched reader publication resource path=${readerPublicationResourceLogLabel(path)} " +
						"bytes=${bytes.size}"
				)
			}
		},
		cacheRoot = readerManagedStorageRoot(context),
		fetchResourceValidator = repository::readerPublicationValidator,
		keepOpenPublications = keepOpenPublications,
		onReplacing = ::forgetPreparedReaderPublication
	)

/** Background prefetch stores plain ebook publications; read-aloud runtimes are prepared by their own host. */
internal fun androidReaderPublicationPrefetch(
	context: Context,
	repository: BinderyRepository
): ReaderPublicationPrefetch = ReaderPublicationPrefetch { reader ->
	if (reader.kind != ReaderPublicationKind.Ebook || reader.readerDirectPublicationUrl() != null) {
		return@ReaderPublicationPrefetch
	}
	binderyReaderPublicationResolver(context, repository, keepOpenPublications = true)
		.resolve(reader.toPublicationResourceRequest())
}

private fun ReaderPublicationResourceRequest.shouldFetchReaderDevSourceUrl(resourceHref: String): Boolean =
	!resourceHref.readerLooksLikeBinderyResourceHref() &&
		sourceUrl.readerLooksLikeReaderDevSourceUrl()

private fun String.readerLooksLikeBinderyResourceHref(): Boolean {
	val path = canonicalReaderResourceHref(this) ?: return false
	return path.startsWith("/opds/", ignoreCase = true) ||
		path.startsWith("/api/", ignoreCase = true)
}

private fun String.readerLooksLikeReaderDevSourceUrl(): Boolean {
	val safeUrl = trim()
	return safeUrl.startsWith("file:", ignoreCase = true) ||
		safeUrl.readerLooksLikeLoopbackHttpSource("127.0.0.1") ||
		safeUrl.readerLooksLikeLoopbackHttpSource("localhost") ||
		safeUrl.readerLooksLikeLoopbackHttpSource("10.0.2.2")
}

private fun String.readerLooksLikeLoopbackHttpSource(host: String): Boolean =
	equals("http://$host", ignoreCase = true) ||
	startsWith("http://$host/", ignoreCase = true) ||
	startsWith("http://$host:", ignoreCase = true)

private suspend fun ReaderPublicationResourceRequest.fetchReaderDevSourceBytes(): ByteArray =
	withContext(Dispatchers.IO) {
		URL(sourceUrl).openStream().use(InputStream::readBytes)
	}

/** Publications persist across runs; a torn write must never become the cached book. */
private fun File.writeBytesAtomically(bytes: ByteArray, promote: (File) -> Unit = { staged -> staged.moveOver(this) }) {
	parentFile?.mkdirs()
	val staging = File(parentFile, "$name.tmp")
	try {
		staging.outputStream().use { output ->
			output.write(bytes)
			output.fd.sync()
		}
		promote(staging)
	} finally {
		staging.delete()
	}
}

private fun File.moveOver(target: File) {
	if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
		Files.move(toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
	} else {
		// Android 7 uses POSIX rename here. Never unlink the old book to retry.
		check(renameTo(target)) { "Reader publication could not be stored" }
	}
}

private fun File.previousPublication(): File = resolveSibling(name + ReaderPreviousPublicationSuffix)

private fun File.pendingEtag(): File = resolveSibling(ReaderPendingEtagFileName)

private fun File.replacementIsPending(): Boolean = previousPublication().exists() && pendingEtag().exists()

private fun File.returnToPreviousPublication() {
	previousPublication().moveOver(this)
	pendingEtag().delete()
}

/** Gives the new book its ETag, then lets the old one go. What fails here is done again at the next open. */
private fun File.finishReplacement() {
	val pending = pendingEtag()
	val etagFile = resolveSibling(ReaderPublicationEtagFileName)
	runCatching {
		if (pending.length() > 0L) {
			pending.moveOver(etagFile)
		} else if (pending.exists()) {
			check(etagFile.delete() || !etagFile.exists()) { "Old ETag could not be removed" }
			check(pending.delete()) { "Pending ETag could not be removed" }
		}
		check(previousPublication().delete()) { "Replaced publication could not be removed" }
	}.onFailure { Logger.w(ReaderPublicationFetchLogTag, "Reader publication replacement is not finished", it) }
}

/** Format sanity checks before replacing a usable download, not a second reader/parser. */
private fun File.isReaderPublication(extension: String): Boolean = when (extension) {
	"epub" -> ZipFile(this).use { zip ->
		val opfPath = ReaderRootfileRegex.find(zip.readPublicationMetadata("META-INF/container.xml").orEmpty())
			?.groupValues?.get(1)?.readerUrlDecodedPath()?.readerSafeZipPath()
		val opf = opfPath?.let(zip::readPublicationMetadata).orEmpty()
		ReaderPackageEnd.containsMatchIn(opf) && ReaderSpineItem.containsMatchIn(opf)
	}
	"cbz" -> ZipFile(this).use { zip ->
		zip.entries().asSequence().any {
			!it.isDirectory && it.size > 0 && it.name.substringAfterLast('.').lowercase() in ReaderComicImageExtensions
		}
	}
	"pdf" -> RandomAccessFile(this, "r").use { file ->
		val header = file.readPublicationWindow(0L, 1024)
		val tail = file.readPublicationWindow((file.length() - 4096).coerceAtLeast(0L), 4096)
		header.contains("%PDF-") && tail.contains("%%EOF")
	}
	"mobi", "azw3" -> RandomAccessFile(this, "r").use { file ->
		if (file.length() < 102 || file.readPublicationWindow(60, 8) != "BOOKMOBI") return@use false
		file.seek(76)
		val recordCount = file.readUnsignedShort()
		val firstRecord = file.readInt().toLong() and 0xffffffffL
		recordCount > 0 && firstRecord >= 78L + 8L * recordCount && firstRecord + 20 <= file.length() &&
			file.readPublicationWindow(firstRecord + 16, 4) == "MOBI"
	}
	"fb2" -> RandomAccessFile(this, "r").use { file ->
		val head = file.readPublicationWindow(0, 4096).replace("\u0000", "")
		ReaderFictionBookStart.containsMatchIn(head)
	}
	else -> false
}

private fun ZipFile.readPublicationMetadata(path: String): String? = getEntry(path)
	?.takeIf { !it.isDirectory && it.size in 1L..8L * 1024 * 1024 }
	?.let { getInputStream(it).readerText() }

private fun RandomAccessFile.readPublicationWindow(offset: Long, limit: Int): String {
	seek(offset)
	return ByteArray(minOf(limit.toLong(), length() - offset).toInt()).also { readFully(it) }
		.toString(StandardCharsets.ISO_8859_1)
}

private val ReaderComicImageExtensions = setOf("jpg", "jpeg", "png", "gif", "bmp", "webp", "svg", "jxl", "avif")
private val ReaderPackageEnd = Regex("""</(?:[\w.-]+:)?package\s*>""")
private val ReaderSpineItem = Regex("""<(?:[\w.-]+:)?itemref\s+[^>]*\bidref\s*=""")
private val ReaderFictionBookStart = Regex("""<(?:[\w.-]+:)?FictionBook[\s>]""")

internal fun readerPublicationCacheRoot(context: Context): File =
	readerManagedStorageRoot(context)

internal fun readerPublicationAssetUrl(relativePath: String): String =
	ReaderWebRuntime.AssetLoaderOrigin +
		ReaderPublicationCachePathPrefix +
		relativePath.trimStart('/')

internal fun ReaderPublicationResourceRequest.safeResourceHref(): String =
	resourceHref.trim().takeIf { it.isNotEmpty() }
		?: throw IllegalStateException("Reader publication resource href is required.")

internal fun ReaderPublicationResourceRequest.readerPublicationCacheKey(): String {
	val resourceIdentity = canonicalReaderResourceHref(resourceHref) ?: safeResourceHref()
	val identity = listOf(
		bookId.trim().takeIf { it.isNotEmpty() } ?: "anonymous",
		kind.name,
		format.name,
		mediaOverlayEnabled.toString(),
		resourceIdentity
	).joinToString(separator = "|")
	return "reader-${identity.sha256Hex().take(24)}"
}

private fun ReaderPublicationResourceRequest.publicationExtension(): String =
	when {
		kind == ReaderPublicationKind.Readaloud -> "epub"
		else -> when (format) {
			ReaderPublicationFormat.Epub -> "epub"
			ReaderPublicationFormat.Pdf -> "pdf"
			ReaderPublicationFormat.Azw3 -> "azw3"
			ReaderPublicationFormat.Mobi -> "mobi"
			ReaderPublicationFormat.Cbz -> "cbz"
			ReaderPublicationFormat.Fb2 -> "fb2"
		}
	}

private fun ReaderPublicationResourceRequest.resolvedPublicationResource(
	publicationFile: File,
	resourceHref: String,
	cacheKey: String,
	fromCache: Boolean,
	publicationExtension: String
): ReaderResolvedPublicationResource {
	val shellCoverUrl = if (publicationExtension == "epub") {
		publicationFile.extractReaderShellCoverUrl(cacheKey)
	} else {
		null
	}
	return ReaderResolvedPublicationResource(
		publicationUrl = readerPublicationAssetUrl(
			"$ReaderPublicationCachePublicationDirectory/$cacheKey/publication.$publicationExtension"
		),
		publicationFile = publicationFile,
		sessionLease = ReaderSessionLease.of(publicationFile.parentFile!!),
		resourceHref = resourceHref,
		sourceUrl = sourceUrl,
		cacheKey = cacheKey,
		fromCache = fromCache,
		shellCoverUrl = shellCoverUrl,
		requestHeaders = emptyMap()
	)
}

private suspend fun ReaderResolvedPublicationResource.withExternalShellCover(
	externalShellCoverHref: String?,
	fetchResourceBytes: suspend (String) -> ByteArray
): ReaderResolvedPublicationResource {
	val shellCoverHref = externalShellCoverHref
		?.trim()
		?.takeIf { it.isNotEmpty() }
		?: return this
	val publicationDirectory = publicationFile.parentFile ?: return this
	val cachedCover = publicationDirectory.findCachedExternalShellCover(shellCoverHref)
	if (cachedCover != null) return copy(shellCoverUrl = cachedCover.toReaderShellCoverAssetUrl(cacheKey))
	return runCatching {
		val coverBytes = fetchResourceBytes(shellCoverHref)
		if (coverBytes.isEmpty()) return@runCatching this
		val coverFile = publicationDirectory.resolveExternalShellCoverFile(shellCoverHref, coverBytes)
		coverFile.writeBytesAtomically(coverBytes)
		copy(shellCoverUrl = coverFile.toReaderShellCoverAssetUrl(cacheKey))
	}.getOrElse { this }
}

private suspend fun ReaderResolvedPublicationResource.withShellCoverTint(): ReaderResolvedPublicationResource {
	val coverFile = shellCoverUrl?.readerShellCoverFile(publicationFile.parentFile) ?: return this
	val tint = withContext(Dispatchers.IO) { coverFile.readerCachedDominantTint() } ?: return this
	return copy(shellCoverTint = tint)
}

private fun String.readerShellCoverFile(publicationDirectory: File?): File? {
	val directory = publicationDirectory ?: return null
	val leaf = substringBefore('?')
		.substringBefore('#')
		.substringAfterLast('/')
		.takeIf { it.isNotBlank() }
		?.let { URLDecoder.decode(it, StandardCharsets.UTF_8.name()) }
		?: return null
	return directory.resolve(leaf).takeIf { it.isFile && it.length() > 0L }
}

private fun File.readerCachedDominantTint(): String? {
	val cacheFile = resolveSibling("$name.dominant-tint")
	if (cacheFile.isFile && cacheFile.lastModified() >= lastModified()) {
		cacheFile.readText().trim().takeIf(String::readerIsHexColor)?.let { return it }
	}
	val tint = readerDominantTint() ?: return null
	cacheFile.writeText(tint)
	return tint
}

private fun File.readerDominantTint(): String? {
	val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
	BitmapFactory.decodeFile(absolutePath, bounds)
	if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
	var sampleSize = 1
	while (bounds.outWidth / sampleSize > 96 || bounds.outHeight / sampleSize > 96) {
		sampleSize *= 2
	}
	val bitmap = BitmapFactory.decodeFile(
		absolutePath,
		BitmapFactory.Options().apply { inSampleSize = sampleSize }
	) ?: return null
	return try {
		data class Bucket(var count: Int = 0, var red: Long = 0, var green: Long = 0, var blue: Long = 0)
		val buckets = mutableMapOf<Int, Bucket>()
		val xStep = maxOf(1, bitmap.width / 32)
		val yStep = maxOf(1, bitmap.height / 32)
		for (y in 0 until bitmap.height step yStep) {
			for (x in 0 until bitmap.width step xStep) {
				val color = bitmap.getPixel(x, y)
				if (Color.alpha(color) < 128) continue
				val red = Color.red(color)
				val green = Color.green(color)
				val blue = Color.blue(color)
				if (red > 245 && green > 245 && blue > 245) continue
				if (red < 12 && green < 12 && blue < 12) continue
				val key = ((red shr 5) shl 6) or ((green shr 5) shl 3) or (blue shr 5)
				buckets.getOrPut(key, ::Bucket).apply {
					count += 1
					this.red += red.toLong()
					this.green += green.toLong()
					this.blue += blue.toLong()
				}
			}
		}
		val dominant = buckets.values.maxByOrNull(Bucket::count)?.takeIf { it.count > 0 } ?: return null
		"#%02x%02x%02x".format(
			(dominant.red / dominant.count).toInt(),
			(dominant.green / dominant.count).toInt(),
			(dominant.blue / dominant.count).toInt()
		)
	} finally {
		bitmap.recycle()
	}
}

private fun String.readerIsHexColor(): Boolean = matches(Regex("^#[0-9a-fA-F]{6}$"))

private fun File.findCachedExternalShellCover(shellCoverHref: String): File? {
	val filePrefix = shellCoverHref.externalShellCoverFilePrefix()
	return (ReaderImageExtensions + "img")
		.map { extension -> resolve("$filePrefix.$extension") }
		.firstOrNull { file -> file.isFile && file.length() > 0L }
}

private fun File.resolveExternalShellCoverFile(shellCoverHref: String, bytes: ByteArray): File =
	resolve("${shellCoverHref.externalShellCoverFilePrefix()}.${bytes.readerImageExtensionFromMagic() ?: shellCoverHref.readerShellCoverImageExtension()}")

private fun File.toReaderShellCoverAssetUrl(cacheKey: String): String =
	readerPublicationAssetUrl("$ReaderPublicationCachePublicationDirectory/$cacheKey/$name")

private fun String.externalShellCoverFilePrefix(): String =
	"shell-cover-${sha256Hex().take(24)}"

private data class ReaderOpfManifestItem(
	val id: String,
	val href: String,
	val mediaType: String,
	val properties: String
) {
	val isImage: Boolean
		get() = mediaType.lowercase().startsWith("image/") || href.readerLooksLikeImageHref()
}

private fun File.extractReaderShellCoverUrl(cacheKey: String): String? =
	runCatching {
		ZipFile(this).use { zip ->
			val cover = zip.findReaderCoverEntry() ?: return@use null
			val extension = cover.item.readerCoverImageExtension()
			val coverDirectory = parentFile ?: return@use null
			val coverFile = coverDirectory.resolve("cover.$extension")
			if (!coverFile.isFile || coverFile.length() <= 0L) {
				coverFile.writeBytesAtomically(zip.getInputStream(cover.entry).use(InputStream::readBytes))
			}
			readerPublicationAssetUrl("$ReaderPublicationCachePublicationDirectory/$cacheKey/${coverFile.name}")
		}
	}.getOrNull() ?: runCatching {
		ZipFile(this).use { zip ->
			val cover = zip.findReaderCoverEntryFromOpfText() ?: return@use null
			val extension = cover.item.readerCoverImageExtension()
			val coverDirectory = parentFile ?: return@use null
			val coverFile = coverDirectory.resolve("cover.$extension")
			if (!coverFile.isFile || coverFile.length() <= 0L) {
				coverFile.writeBytesAtomically(zip.getInputStream(cover.entry).use(InputStream::readBytes))
			}
			readerPublicationAssetUrl("$ReaderPublicationCachePublicationDirectory/$cacheKey/${coverFile.name}")
		}
	}.getOrNull()

private data class ReaderCoverZipEntry(
	val item: ReaderOpfManifestItem,
	val entry: java.util.zip.ZipEntry
)

private fun ZipFile.findReaderCoverEntry(): ReaderCoverZipEntry? {
	val containerEntry = getEntry("META-INF/container.xml") ?: return null
	val container = getInputStream(containerEntry).use(::parseReaderXml)
	val opfPath = container
		.getElementsByTagName("rootfile")
		.asElements()
		.firstNotNullOfOrNull { it.getAttribute("full-path").trim().takeIf(String::isNotEmpty) }
		?.readerSafeZipPath()
		?: return null
	val opfEntry = getEntry(opfPath) ?: return null
	val opfDocument = getInputStream(opfEntry).use(::parseReaderXml)
	val manifestItems = opfDocument
		.getElementsByTagName("item")
		.asElements()
		.mapNotNull { element ->
			val href = element.getAttribute("href").trim()
			if (href.isBlank()) return@mapNotNull null
			ReaderOpfManifestItem(
				id = element.getAttribute("id").trim(),
				href = href,
				mediaType = element.getAttribute("media-type").trim(),
				properties = element.getAttribute("properties").trim()
			)
		}
		.filter(ReaderOpfManifestItem::isImage)
	if (manifestItems.isEmpty()) return null
	val coverMetaItemId = opfDocument
		.getElementsByTagName("meta")
		.asElements()
		.firstOrNull { it.getAttribute("name").equals("cover", ignoreCase = true) }
		?.getAttribute("content")
		?.trim()
		?.takeIf(String::isNotEmpty)
	val coverItem = manifestItems.firstOrNull { item ->
		item.properties.splitToSequence(' ', '\t', '\n', '\r')
			.any { it.equals("cover-image", ignoreCase = true) }
	} ?: coverMetaItemId?.let { coverId ->
		manifestItems.firstOrNull { it.id == coverId }
	} ?: manifestItems.firstOrNull { item ->
		item.id.contains("cover", ignoreCase = true) ||
			item.href.substringAfterLast('/').contains("cover", ignoreCase = true)
	} ?: manifestItems.firstOrNull()
		?: return null
	val coverPath = readerResolveZipHref(opfPath, coverItem.href) ?: return null
	val coverEntry = getEntry(coverPath) ?: return null
	return ReaderCoverZipEntry(coverItem, coverEntry)
}

private fun ZipFile.findReaderCoverEntryFromOpfText(): ReaderCoverZipEntry? {
	val containerEntry = getEntry("META-INF/container.xml") ?: return null
	val containerText = getInputStream(containerEntry).readerText()
	val opfPath = ReaderRootfileRegex.find(containerText)
		?.groups
		?.get(1)
		?.value
		?.trim()
		?.readerUrlDecodedPath()
		?.readerSafeZipPath()
		?: return null
	val opfEntry = getEntry(opfPath) ?: return null
	val opfText = getInputStream(opfEntry).readerText()
	val manifestItems = ReaderItemTagRegex.findAll(opfText)
		.mapNotNull { match ->
			val attributes = match.groups[1]?.value?.readerXmlAttributes().orEmpty()
			val href = attributes["href"]?.trim().orEmpty()
			if (href.isBlank()) return@mapNotNull null
			ReaderOpfManifestItem(
				id = attributes["id"]?.trim().orEmpty(),
				href = href,
				mediaType = attributes["media-type"]?.trim().orEmpty(),
				properties = attributes["properties"]?.trim().orEmpty()
			)
		}
		.filter(ReaderOpfManifestItem::isImage)
		.toList()
	if (manifestItems.isEmpty()) return null
	val coverMetaItemId = ReaderMetaTagRegex.findAll(opfText)
		.map { match -> match.groups[1]?.value?.readerXmlAttributes().orEmpty() }
		.firstOrNull { attributes -> attributes["name"].equals("cover", ignoreCase = true) }
		?.get("content")
		?.trim()
		?.takeIf(String::isNotEmpty)
	val coverItem = readerSelectCoverManifestItem(manifestItems, coverMetaItemId) ?: return null
	val coverPath = readerResolveZipHref(opfPath, coverItem.href) ?: return null
	val coverEntry = getEntry(coverPath) ?: return null
	return ReaderCoverZipEntry(coverItem, coverEntry)
}

private fun parseReaderXml(input: InputStream) =
	DocumentBuilderFactory.newInstance()
		.apply {
			isNamespaceAware = false
			setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
			setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
			setFeature("http://xml.org/sax/features/external-general-entities", false)
			setFeature("http://xml.org/sax/features/external-parameter-entities", false)
		}
		.newDocumentBuilder()
		.parse(input)

private fun NodeList.asElements(): List<Element> =
	(0 until length).mapNotNull { index -> item(index) as? Element }

private fun readerResolveZipHref(opfPath: String, href: String): String? {
	val opfDirectory = opfPath.substringBeforeLast('/', missingDelimiterValue = "")
	val cleanHref = href
		.substringBefore('#')
		.substringBefore('?')
		.trim()
		.replace('\\', '/')
		.readerUrlDecodedPath()
	val candidate = if (opfDirectory.isBlank()) cleanHref else "$opfDirectory/$cleanHref"
	return candidate.readerSafeZipPath()
}

private fun String.readerUrlDecodedPath(): String =
	runCatching { URLDecoder.decode(this, StandardCharsets.UTF_8.name()) }.getOrElse { this }

private fun String.readerSafeZipPath(): String? {
	val parts = replace('\\', '/')
		.split('/')
		.filter { it.isNotBlank() && it != "." }
	if (parts.isEmpty() || parts.any { it == ".." }) return null
	return parts.joinToString("/")
}

private fun ReaderOpfManifestItem.readerCoverImageExtension(): String =
	when (mediaType.lowercase()) {
		"image/png" -> "png"
		"image/jpeg", "image/jpg" -> "jpg"
		"image/webp" -> "webp"
		"image/gif" -> "gif"
		"image/svg+xml" -> "svg"
		else -> href.substringAfterLast('.', missingDelimiterValue = "img")
			.substringBefore('?')
			.substringBefore('#')
			.lowercase()
			.takeIf { it.matches(Regex("[a-z0-9]{2,5}")) }
			?: "img"
	}

private fun readerSelectCoverManifestItem(
	manifestItems: List<ReaderOpfManifestItem>,
	coverMetaItemId: String?
): ReaderOpfManifestItem? =
	manifestItems.firstOrNull { item ->
		item.properties.splitToSequence(' ', '\t', '\n', '\r')
			.any { it.equals("cover-image", ignoreCase = true) }
	} ?: coverMetaItemId?.let { coverId ->
		manifestItems.firstOrNull { it.id == coverId }
	} ?: manifestItems.firstOrNull { item ->
		item.id.contains("cover", ignoreCase = true) ||
			item.href.substringAfterLast('/').contains("cover", ignoreCase = true)
	} ?: manifestItems.firstOrNull()

private fun InputStream.readerText(): String =
	bufferedReader(StandardCharsets.UTF_8).use { it.readText() }

private fun String.readerXmlAttributes(): Map<String, String> =
	ReaderAttributeRegex.findAll(this).associate { match ->
		val key = match.groupValues[1].substringAfterLast(':').lowercase()
		val value = match.groupValues[2].ifEmpty { match.groupValues[3] }
		key to value
	}

private fun String.readerLooksLikeImageHref(): Boolean =
	substringBefore('#')
		.substringBefore('?')
		.substringAfterLast('.', missingDelimiterValue = "")
		.lowercase() in ReaderImageExtensions

private fun String.readerShellCoverImageExtension(): String =
	substringBefore('#')
		.substringBefore('?')
		.substringAfterLast('/', missingDelimiterValue = "")
		.substringAfterLast('.', missingDelimiterValue = "")
		.lowercase()
		.takeIf { it in ReaderImageExtensions }
		?: "img"

private fun ByteArray.readerImageExtensionFromMagic(): String? =
	when {
		size >= 8 &&
			this[0] == 0x89.toByte() &&
			this[1] == 0x50.toByte() &&
			this[2] == 0x4e.toByte() &&
			this[3] == 0x47.toByte() &&
			this[4] == 0x0d.toByte() &&
			this[5] == 0x0a.toByte() &&
			this[6] == 0x1a.toByte() &&
			this[7] == 0x0a.toByte() -> "png"
		size >= 3 &&
			this[0] == 0xff.toByte() &&
			this[1] == 0xd8.toByte() &&
			this[2] == 0xff.toByte() -> "jpg"
		size >= 12 &&
			this[0] == 'R'.code.toByte() &&
			this[1] == 'I'.code.toByte() &&
			this[2] == 'F'.code.toByte() &&
			this[3] == 'F'.code.toByte() &&
			this[8] == 'W'.code.toByte() &&
			this[9] == 'E'.code.toByte() &&
			this[10] == 'B'.code.toByte() &&
			this[11] == 'P'.code.toByte() -> "webp"
		size >= 6 &&
			this[0] == 'G'.code.toByte() &&
			this[1] == 'I'.code.toByte() &&
			this[2] == 'F'.code.toByte() -> "gif"
		else -> null
	}

private val ReaderImageExtensions = setOf("png", "jpg", "jpeg", "webp", "gif", "svg")
private val ReaderRootfileRegex = Regex(
	"""<\s*(?:[\w.-]+:)?rootfile\b[^>]*\bfull-path\s*=\s*["']([^"']+)["'][^>]*>""",
	RegexOption.IGNORE_CASE
)
private val ReaderItemTagRegex = Regex("""<\s*(?:[\w.-]+:)?item\b([^>]*)>""", RegexOption.IGNORE_CASE)
private val ReaderMetaTagRegex = Regex("""<\s*(?:[\w.-]+:)?meta\b([^>]*)>""", RegexOption.IGNORE_CASE)
private val ReaderAttributeRegex = Regex("""([\w:.-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")

private fun String.sha256Hex(): String =
	MessageDigest.getInstance("SHA-256")
		.digest(encodeToByteArray())
		.joinToString(separator = "") { byte -> "%02x".format(byte) }

/** The asset URL an EPUB destination is served from, which keys its page rasters (publicationHash). */
internal fun Screen.Reader.readerEpubPublicationAssetUrl(): String =
	readerPublicationAssetUrl(
		"$ReaderPublicationCachePublicationDirectory/${toPublicationResourceRequest().readerPublicationCacheKey()}/publication.epub"
	)
