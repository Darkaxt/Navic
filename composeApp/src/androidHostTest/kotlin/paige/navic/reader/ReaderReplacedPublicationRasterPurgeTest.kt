package paige.navic.reader

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import paige.navic.ui.screens.reader.ReaderPageRasterCache
import paige.navic.ui.screens.reader.ReaderPageRasterCodec
import paige.navic.ui.screens.reader.ReaderPageRasterDescriptor
import paige.navic.ui.screens.reader.ReaderPageRasterMetadata
import paige.navic.ui.screens.reader.ReaderPageRasterPreparedBooksFileName
import paige.navic.ui.screens.reader.purgeReaderPageRastersForPublication
import paige.navic.ui.screens.reader.readerFrameRasterDisks
import paige.navic.ui.screens.reader.readerPageRasterHash

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class ReaderReplacedPublicationRasterPurgeTest {
	private val stringCodec = object : ReaderPageRasterCodec<String> {
		override fun encode(value: String, target: File): Boolean {
			target.writeText(value)
			return true
		}

		override fun decode(source: File): String? =
			source.takeIf(File::isFile)?.readText()

		override fun release(value: String) = Unit
	}

	private fun epubBytes(bodyText: String): ByteArray = ByteArrayOutputStream().use { out ->
		ZipOutputStream(out).use { zip ->
			zip.putNextEntry(ZipEntry("META-INF/container.xml"))
			zip.write(
				("""<?xml version="1.0"?><container version="1.0"><rootfiles>""" +
					"""<rootfile full-path="content.opf" media-type="application/oebps-package+xml"/>""" +
					"""</rootfiles></container>""").toByteArray()
			)
			zip.closeEntry()
			zip.putNextEntry(ZipEntry("content.opf"))
			zip.write(
				("""<?xml version="1.0"?><package><manifest><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/></manifest>""" +
					"""<spine><itemref idref="c1"/></spine></package>""").toByteArray()
			)
			zip.closeEntry()
			zip.putNextEntry(ZipEntry("c1.xhtml"))
			zip.write("<html><body>$bodyText</body></html>".toByteArray())
			zip.closeEntry()
		}
		out.toByteArray()
	}

	private fun descriptorFor(publicationUrl: String) = ReaderPageRasterDescriptor(
		publicationUrl = publicationUrl,
		paginationFingerprint = "navic-pagination-v1:equal-layout",
		layoutFingerprint = "layout-equal",
		decorationFingerprint = "deco-equal",
		viewportWidth = 1280,
		viewportHeight = 800,
		pageCount = 10,
		spineIndex = 0,
		href = "c1.xhtml",
		chapterPageIndex = 0,
		chapterPageCount = 10,
		visualPageOrdinal = 0
	)

	@Test
	fun purgingWithoutAnOpenCacheLeavesNoUnboundedDiskBehind() {
		val rasterRoot = createTempDirectory("navic-purge-disk").toFile()
		try {
			assertEquals(0, purgeReaderPageRastersForPublication(rasterRoot, "https://bindery.local/a.epub"))
			assertNull(readerFrameRasterDisks[rasterRoot.absoluteFile])
		} finally {
			rasterRoot.deleteRecursively()
		}
	}

	@Test
	fun replacingBookPurgesOnlyThatBooksPagesAndAliasesWhileKeepingOtherBooks() = runBlocking {
		val cacheRoot = createTempDirectory("navic-replace-purge").toFile()
		try {
			val rasterRoot = cacheRoot
				.resolve(ReaderPageRasterStorageDirectoryName)
				.resolve(ReaderPageRasterStorageVersion)
				.apply { mkdirs() }
			val bookA = ReaderPublicationResourceRequest(
				bookId = "book-a",
				title = "Book A",
				resourceHref = "/opds/books/book-a/resources/epub",
				sourceUrl = "https://bindery.local/book-a.epub",
				kind = ReaderPublicationKind.Ebook,
				mediaOverlayEnabled = false
			)
			val bookB = ReaderPublicationResourceRequest(
				bookId = "book-b",
				title = "Book B",
				resourceHref = "/opds/books/book-b/resources/epub",
				sourceUrl = "https://bindery.local/book-b.epub",
				kind = ReaderPublicationKind.Ebook,
				mediaOverlayEnabled = false
			)
			var bytesA = epubBytes("edition-one-same-length")
			var etagA = "etag-a-1"
			val bytesB = epubBytes("other-book-unchanged")
			val resolver = BinderyReaderPublicationResolver(
				fetchResourceBytes = { href -> if (href == bookA.resourceHref) bytesA else bytesB },
				cacheRoot = cacheRoot,
				fetchResourceValidator = { href ->
					if (href == bookA.resourceHref) {
						ReaderPublicationValidator(etagA, bytesA.size.toLong())
					} else {
						ReaderPublicationValidator("etag-b-1", bytesB.size.toLong())
					}
				}
			)

			val resolvedA = resolver.resolve(bookA)
			val resolvedB = resolver.resolve(bookB)
			val keyA = descriptorFor(resolvedA.publicationUrl).key(ReaderPageBitmapQuality.Balanced)
			val keyB = descriptorFor(resolvedB.publicationUrl).key(ReaderPageBitmapQuality.Balanced)
			val metadata = ReaderPageRasterMetadata(
				surfaceLeft = 0,
				surfaceTop = 0,
				surfaceRight = 1280,
				surfaceBottom = 800,
				fullLeafRect = null,
				leftLeafRect = null,
				gutterRect = null,
				rightLeafRect = null,
				reverseFaceColor = 0xFFF4EFE6.toInt()
			)
			val cache = ReaderPageRasterCache(
				root = rasterRoot,
				codec = stringCodec,
				maxDiskBytes = 10L * 1024L * 1024L,
				maxDecodedEntries = 8,
				shareFrameDisk = true
			)
			try {
				assertTrue(cache.write(keyA, metadata, "old-page-a").persisted)
				assertTrue(cache.write(keyB, metadata, "page-b").persisted)
				assertTrue(cache.recordAlias(keyA, "issued-a", "token-1"))
				assertTrue(cache.recordAlias(keyB, "issued-b", "token-1"))
				rasterRoot.resolve(ReaderPageRasterPreparedBooksFileName).writeText(
					"${resolvedA.publicationUrl.readerPageRasterHash()}|landscape|navic-pagination-v1:equal-layout\n" +
						"${resolvedB.publicationUrl.readerPageRasterHash()}|landscape|navic-pagination-v1:equal-layout\n"
				)

				// Unchanged re-download keeps book A's pages and aliases.
				val unchanged = resolver.resolve(bookA)
				assertTrue(unchanged.fromCache)
				assertEquals("old-page-a", cache.read(keyA)?.value)
				assertEquals(keyA, cache.aliasedKey("issued-a", "token-1"))

				// Replaced EPUB with equal layout and different bytes purges only book A.
				bytesA = epubBytes("edition-two-same-length")
				etagA = "etag-a-2"
				val replaced = resolver.resolve(bookA)
				assertFalse(replaced.fromCache)
				assertContentEquals(bytesA, replaced.publicationFile.readBytes())
				assertNull(cache.read(keyA), "old page of replaced book must not be served")
				assertNull(cache.aliasedKey("issued-a", "token-1"), "old alias of replaced book must be dropped")
				assertEquals("page-b", cache.read(keyB)?.value, "other book pages must remain intact")
				assertEquals(keyB, cache.aliasedKey("issued-b", "token-1"), "other book aliases must remain intact")
				val preparedLines = rasterRoot.resolve(ReaderPageRasterPreparedBooksFileName).readLines()
				assertEquals(
					listOf("${resolvedB.publicationUrl.readerPageRasterHash()}|landscape|navic-pagination-v1:equal-layout"),
					preparedLines
				)
			} finally {
				cache.close()
			}
		} finally {
			cacheRoot.deleteRecursively()
		}
	}

	@Test
	fun failedReplacementKeepsBothOldFileAndItsStoredPages() = runBlocking {
		val cacheRoot = createTempDirectory("navic-replace-fail-keep").toFile()
		try {
			val rasterRoot = cacheRoot
				.resolve(ReaderPageRasterStorageDirectoryName)
				.resolve(ReaderPageRasterStorageVersion)
				.apply { mkdirs() }
			val book = ReaderPublicationResourceRequest(
				bookId = "book-fail",
				title = "Book Fail",
				resourceHref = "/opds/books/book-fail/resources/epub",
				sourceUrl = "https://bindery.local/book-fail.epub",
				kind = ReaderPublicationKind.Ebook,
				mediaOverlayEnabled = false
			)
			val originalBytes = epubBytes("original-edition")
			var serverBytes = originalBytes
			var etag = "etag-1"
			val resolver = BinderyReaderPublicationResolver(
				fetchResourceBytes = { serverBytes },
				cacheRoot = cacheRoot,
				fetchResourceValidator = { ReaderPublicationValidator(etag, serverBytes.size.toLong()) }
			)

			val first = resolver.resolve(book)
			val key = descriptorFor(first.publicationUrl).key(ReaderPageBitmapQuality.Balanced)
			val metadata = ReaderPageRasterMetadata(
				surfaceLeft = 0,
				surfaceTop = 0,
				surfaceRight = 1280,
				surfaceBottom = 800,
				fullLeafRect = null,
				leftLeafRect = null,
				gutterRect = null,
				rightLeafRect = null,
				reverseFaceColor = 0xFFF4EFE6.toInt()
			)
			val cache = ReaderPageRasterCache(
				root = rasterRoot,
				codec = stringCodec,
				maxDiskBytes = 10L * 1024L * 1024L,
				maxDecodedEntries = 8,
				shareFrameDisk = true
			)
			try {
				assertTrue(cache.write(key, metadata, "original-page").persisted)
				assertTrue(cache.recordAlias(key, "issued-fail", "token-1"))

				// Server returns corrupt non-EPUB bytes with a new validator: replacement fails.
				serverBytes = "not-a-valid-epub".toByteArray()
				etag = "etag-2"
				val fallback = resolver.resolve(book)
				assertTrue(fallback.fromCache)
				assertContentEquals(originalBytes, fallback.publicationFile.readBytes())
				assertEquals("original-page", assertNotNull(cache.read(key)).value)
				assertEquals(key, cache.aliasedKey("issued-fail", "token-1"))
			} finally {
				cache.close()
			}
		} finally {
			cacheRoot.deleteRecursively()
		}
	}

	private val pageMetadata = ReaderPageRasterMetadata(
		surfaceLeft = 0,
		surfaceTop = 0,
		surfaceRight = 1280,
		surfaceBottom = 800,
		fullLeafRect = null,
		leftLeafRect = null,
		gutterRect = null,
		rightLeafRect = null,
		reverseFaceColor = 0xFFF4EFE6.toInt()
	)

	private val replacedBook = ReaderPublicationResourceRequest(
		bookId = "book-r",
		title = "Book R",
		resourceHref = "/opds/books/book-r/resources/epub",
		sourceUrl = "https://bindery.local/book-r.epub",
		kind = ReaderPublicationKind.Ebook,
		mediaOverlayEnabled = false
	)

	private inner class Server(val cacheRoot: File) {
		var bytes = epubBytes("edition-one")
		var etag = "etag-1"
		var online = true
		var failLate = false
		val replaced = mutableListOf<String>()
		val rasterRoot: File = cacheRoot.resolve(ReaderPageRasterStorageDirectoryName)
			.resolve(ReaderPageRasterStorageVersion).apply { mkdirs() }

		fun resolver(keepOpen: Boolean = false) = BinderyReaderPublicationResolver(
			fetchResourceBytes = { check(online); bytes },
			cacheRoot = cacheRoot,
			fetchResourceValidator = { if (online) ReaderPublicationValidator(etag, bytes.size.toLong()) else null },
			keepOpenPublications = keepOpen,
			onReplacing = {
				check(!failLate) { "late failure" }
				replaced += it.bookId
			}
		)

		fun replace() {
			bytes = epubBytes("edition-two")
			etag = "etag-2"
		}

		fun openCache(codec: ReaderPageRasterCodec<String> = stringCodec) = ReaderPageRasterCache(
			root = rasterRoot,
			codec = codec,
			maxDiskBytes = 10L * 1024L * 1024L,
			maxDecodedEntries = 8,
			shareFrameDisk = true
		)
	}

	private fun withServer(block: suspend (Server) -> Unit) {
		val cacheRoot = createTempDirectory("navic-replace").toFile()
		try {
			runBlocking { block(Server(cacheRoot)) }
		} finally {
			cacheRoot.deleteRecursively()
		}
	}

	@Test
	fun whenTheOldPagesCannotBeRemovedTheOldBookStaysWithThem() = withServer { server ->
		val first = server.resolver().resolve(replacedBook)
		val key = descriptorFor(first.publicationUrl).key(ReaderPageBitmapQuality.Balanced)
		val cache = server.openCache()
		try {
			assertTrue(cache.write(key, pageMetadata, "old-page").persisted)
			val oldBytes = server.bytes
			val prepared = server.rasterRoot.resolve(ReaderPageRasterPreparedBooksFileName)
			val mark = "${first.publicationUrl.readerPageRasterHash()}|landscape|navic-pagination-v1:equal-layout\n"
			prepared.writeText(mark)
			server.replace()

			// A folder with content in its place makes the manifest impossible to write.
			val manifest = cache.manifestPath()
			val saved = manifest.readBytes()
			assertTrue(manifest.delete())
			manifest.resolve("blocked").mkdirs()
			val kept = server.resolver().resolve(replacedBook)
			assertTrue(kept.fromCache)
			assertContentEquals(oldBytes, kept.publicationFile.readBytes())
			assertEquals("old-page", cache.read(key)?.value)
			assertEquals(mark, prepared.readText())

			// The old ETag stayed too, so the next open replaces the book.
			assertTrue(manifest.deleteRecursively())
			manifest.writeBytes(saved)
			val replaced = server.resolver().resolve(replacedBook)
			assertFalse(replaced.fromCache)
			assertContentEquals(server.bytes, replaced.publicationFile.readBytes())
			assertNull(cache.read(key))
			assertFalse(prepared.exists())
		} finally {
			cache.close()
		}
	}

	@Test
	fun aFailureAfterTheNewBookIsInPlacePutsTheOldOneBackWithItsPages() = withServer { server ->
		val first = server.resolver().resolve(replacedBook)
		val key = descriptorFor(first.publicationUrl).key(ReaderPageBitmapQuality.Balanced)
		val cache = server.openCache()
		try {
			assertTrue(cache.write(key, pageMetadata, "old-page").persisted)
			assertTrue(cache.recordAlias(key, "issued-r", "token-1"))
			val oldBytes = server.bytes
			server.replace()
			server.failLate = true
			val kept = server.resolver().resolve(replacedBook)
			assertTrue(kept.fromCache)
			assertContentEquals(oldBytes, kept.publicationFile.readBytes())
			assertEquals("old-page", cache.read(key)?.value)
			assertEquals(key, cache.aliasedKey("issued-r", "token-1"))
			assertEquals(listOf("publication.epub", "publication.etag"), kept.publicationFile.parentFile!!.list()!!.sorted())
			assertEquals("etag-1", kept.publicationFile.resolveSibling("publication.etag").readText())

			server.failLate = false
			val replaced = server.resolver().resolve(replacedBook)
			assertFalse(replaced.fromCache)
			assertContentEquals(server.bytes, replaced.publicationFile.readBytes())
			assertNull(cache.read(key))
			assertNull(cache.aliasedKey("issued-r", "token-1"))
			assertEquals(listOf("book-r"), server.replaced)
			assertEquals(listOf("publication.epub", "publication.etag"), replaced.publicationFile.parentFile!!.list()!!.sorted())
			assertEquals("etag-2", replaced.publicationFile.resolveSibling("publication.etag").readText())
		} finally {
			cache.close()
		}
	}

	@Test
	fun aNewBookWhoseEtagCannotBeStoredDoesNotOpenUntilItIs() = withServer { server ->
		val first = server.resolver().resolve(replacedBook)
		val key = descriptorFor(first.publicationUrl).key(ReaderPageBitmapQuality.Balanced)
		server.replace()
		server.bytes = epubBytes("edition-two, of another length")

		// A folder with content in its place makes the ETag impossible to store.
		val etag = first.publicationFile.resolveSibling("publication.etag")
		assertTrue(etag.delete())
		etag.resolve("blocked").mkdirs()
		repeat(2) { assertTrue(runCatching { server.resolver().resolve(replacedBook) }.isFailure) }

		assertTrue(etag.deleteRecursively())
		assertContentEquals(server.bytes, server.resolver().resolve(replacedBook).publicationFile.readBytes())
		assertEquals("etag-2", etag.readText())
		val cache = server.openCache()
		try {
			assertTrue(cache.write(key, pageMetadata, "new-page").persisted)
			assertTrue(server.resolver().resolve(replacedBook).fromCache)
			assertEquals("new-page", cache.read(key)?.value)
		} finally {
			cache.close()
		}
	}

	@Test
	fun aReplacementThatTheAppDidNotFinishIsPutRightAtTheNextOpen() = withServer { server ->
		val first = server.resolver().resolve(replacedBook)
		val key = descriptorFor(first.publicationUrl).key(ReaderPageBitmapQuality.Balanced)
		val previous = first.publicationFile.resolveSibling("publication.epub.previous")
		val pendingEtag = first.publicationFile.resolveSibling("publication.etag.next")
		val oldBytes = server.bytes
		val cache = server.openCache()
		try {
			assertTrue(cache.write(key, pageMetadata, "old-page").persisted)
			server.online = false

			// Stopped between the two moves: only the old book exists, aside.
			pendingEtag.writeText("etag-2")
			assertTrue(first.publicationFile.renameTo(previous))
			assertContentEquals(oldBytes, server.resolver().resolve(replacedBook).publicationFile.readBytes())
			assertEquals("old-page", cache.read(key)?.value)
			assertFalse(previous.exists())
			assertEquals("etag-1", first.publicationFile.resolveSibling("publication.etag").readText())

			// Stopped after them: the new book is in place, the pages are still the old ones.
			server.replace()
			pendingEtag.writeText("etag-2")
			previous.writeBytes(oldBytes)
			first.publicationFile.writeBytes(server.bytes)
			assertContentEquals(server.bytes, server.resolver().resolve(replacedBook).publicationFile.readBytes())
			assertNull(cache.read(key))
			assertFalse(previous.exists())
		} finally {
			cache.close()
		}

		// Its new pages stay: online again the server has the same book, also when the old file is still there.
		val reopened = server.openCache()
		try {
			assertTrue(reopened.write(key, pageMetadata, "new-page").persisted)
			assertTrue(reopened.recordAlias(key, "issued-r", "token-2"))
			server.online = true
			previous.writeBytes(oldBytes)
			assertTrue(server.resolver().resolve(replacedBook).fromCache)
			assertEquals("new-page", reopened.read(key)?.value)
			assertEquals(key, reopened.aliasedKey("issued-r", "token-2"))
			assertFalse(previous.exists())

			// The server going back to the old book is a change like any other.
			server.bytes = oldBytes
			server.etag = "etag-1"
			assertFalse(server.resolver().resolve(replacedBook).fromCache)
			assertNull(reopened.read(key))
		} finally {
			reopened.close()
		}
	}

	@Test
	fun aCaptureOfTheOldBookThatEndsAfterTheReplacementIsNotStored() = withServer { server ->
		val first = server.resolver().resolve(replacedBook)
		val key = descriptorFor(first.publicationUrl).key(ReaderPageBitmapQuality.Balanced)
		val encoding = CountDownLatch(1)
		val release = CountDownLatch(1)
		val oldSession = server.openCache(object : ReaderPageRasterCodec<String> by stringCodec {
			override fun encode(value: String, target: File): Boolean {
				encoding.countDown()
				check(release.await(20, TimeUnit.SECONDS))
				return stringCodec.encode(value, target)
			}
		})
		var stored: Boolean? = null
		val capture = thread { stored = oldSession.write(key, pageMetadata, "old-page").persisted }
		assertTrue(encoding.await(20, TimeUnit.SECONDS))
		server.replace()
		assertFalse(server.resolver().resolve(replacedBook).fromCache)
		release.countDown()
		capture.join(20_000)
		assertEquals(false, stored)
		val publicationHash = first.publicationUrl.readerPageRasterHash()
		val layout = setOf("navic-pagination-v1:equal-layout")
		assertFalse(oldSession.markBookPrepared(publicationHash, "landscape", layout))

		// The reopened book stores its own pages while the old session is still there, and after it.
		val newSession = server.openCache()
		try {
			assertNull(newSession.read(key))
			assertTrue(newSession.write(key, pageMetadata, "new-page").persisted)
			assertTrue(newSession.markBookPrepared(publicationHash, "landscape", layout))
			oldSession.close()
			assertEquals("new-page", newSession.read(key)?.value)
		} finally {
			newSession.close()
		}
	}

	@Test
	fun backgroundWorkKeepsABookThatAReaderShows() = withServer { server ->
		val first = server.resolver().resolve(replacedBook)
		val oldBytes = server.bytes
		server.replace()
		val close = ReaderOpenPublications.open(first.cacheKey)
		val closeSecond = ReaderOpenPublications.open(first.cacheKey)
		close()
		val whileOpen = server.resolver(keepOpen = true).resolve(replacedBook)
		assertTrue(whileOpen.fromCache)
		assertContentEquals(oldBytes, whileOpen.publicationFile.readBytes())
		closeSecond()
		assertFalse(server.resolver(keepOpen = true).resolve(replacedBook).fromCache)
	}
}
