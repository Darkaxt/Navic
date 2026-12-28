package paige.navic.reader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class BinderyReaderPublicationResolverTest {
	@Test
	fun aBookRewrittenOnTheServerIsFetchedAgainWhileAnUnchangedOneIsKept() = runBlocking {
		val cacheRoot = createTempDirectory("navic-reader-publication-etag").toFile()
		val request = ReaderPublicationResourceRequest(
			bookId = "etag-book",
			title = "Etag Book",
			resourceHref = "/opds/books/etag-book/resources/epub",
			sourceUrl = "https://bindery.local/etag-book.epub",
			kind = ReaderPublicationKind.Ebook,
			mediaOverlayEnabled = false
		)
		var serverBytes = publicationFixture("epub", "omnibus")
		var serverEtag = "etag-1"
		val fetches = AtomicInteger()
		fun resolver(validatorAvailable: Boolean = true) = BinderyReaderPublicationResolver(
			fetchResourceBytes = { fetches.incrementAndGet(); serverBytes },
			cacheRoot = cacheRoot,
			fetchResourceValidator = {
				if (validatorAvailable) ReaderPublicationValidator(serverEtag, serverBytes.size.toLong()) else null
			}
		)

		val first = resolver().resolve(request)
		assertEquals(1, fetches.get())
		assertEquals("etag-1", first.publicationFile.resolveSibling("publication.etag").readText())
		val unchanged = resolver().resolve(request)
		assertTrue(unchanged.fromCache)
		assertEquals(1, fetches.get())

		// Bindery split the omnibus in place: same href, new ETag.
		serverBytes = publicationFixture("epub", "split volume one")
		serverEtag = "etag-2"
		first.publicationFile.resolveSibling("cover.jpg").writeText("old cover")
		val rewritten = resolver().resolve(request)
		assertEquals(false, rewritten.fromCache)
		assertEquals(2, fetches.get())
		assertContentEquals(serverBytes, rewritten.publicationFile.readBytes())
		assertEquals("etag-2", rewritten.publicationFile.resolveSibling("publication.etag").readText())
		assertTrue(!rewritten.publicationFile.resolveSibling("cover.jpg").exists())
		assertEquals(first.publicationUrl, rewritten.publicationUrl)

		// Offline (no validator) the kept book still opens.
		serverEtag = "etag-3"
		assertTrue(resolver(validatorAvailable = false).resolve(request).fromCache)
		assertEquals(2, fetches.get())
	}

	@Test
	fun malformedReplacementKeepsTheDownloadedBookAndItsValidator() = runBlocking {
		val cacheRoot = createTempDirectory("navic-reader-invalid-replacement").toFile()
		try {
			val request = ReaderPublicationResourceRequest(
				"book", "Book", "/opds/books/book/resources/epub", "https://bindery.local/book.epub",
				ReaderPublicationKind.Ebook, mediaOverlayEnabled = false
			)
			val original = publicationFixture("epub", "last good chapter")
			var bytes = original
			var etag = "good"
			val resolver = BinderyReaderPublicationResolver({ bytes }, cacheRoot, fetchResourceValidator = {
				ReaderPublicationValidator(etag, bytes.size.toLong())
			})
			val first = resolver.resolve(request)
			bytes = publicationFixture("cbz") // Valid ZIP, but not the requested EPUB.
			etag = "replacement"
			val reopened = resolver.resolve(request)
			assertTrue(reopened.fromCache)
			assertContentEquals(original, reopened.publicationFile.readBytes())
			assertEquals("good", first.publicationFile.resolveSibling("publication.etag").readText())
			assertTrue(!first.publicationFile.resolveSibling("publication.epub.tmp").exists())
		} finally {
			cacheRoot.deleteRecursively()
		}
	}

	@Test
	fun pdfReplacementAllowsTrailingBytesAndAnUnusualStartxref() = runBlocking {
		val cacheRoot = createTempDirectory("navic-reader-pdf-replacement").toFile()
		try {
			val request = ReaderPublicationResourceRequest(
				"book", "Book", "/opds/books/book/resources/pdf", "https://bindery.local/book.pdf",
				ReaderPublicationKind.Ebook, ReaderPublicationFormat.Pdf, mediaOverlayEnabled = false
			)
			var bytes = publicationFixture("pdf")
			var etag = "old"
			val resolver = BinderyReaderPublicationResolver({ bytes }, cacheRoot, fetchResourceValidator = {
				ReaderPublicationValidator(etag, bytes.size.toLong())
			})
			resolver.resolve(request)
			bytes = "%PDF-1.7\nstartxref\n999999\n%%EOF\ntrailing bytes".encodeToByteArray()
			etag = "new"
			val replacement = resolver.resolve(request)
			assertEquals(false, replacement.fromCache)
			assertContentEquals(bytes, replacement.publicationFile.readBytes())
			assertEquals("new", replacement.publicationFile.resolveSibling("publication.etag").readText())
		} finally {
			cacheRoot.deleteRecursively()
		}
	}

	@Test
	fun unrecognizedFirstDownloadIsStillStoredAndReturnedToTheReader() = runBlocking {
		val cacheRoot = createTempDirectory("navic-reader-first-download").toFile()
		try {
			val bytes = "nonstandard export".encodeToByteArray()
			val request = ReaderPublicationResourceRequest(
				"book", "Book", "/opds/books/book/resources/epub", "https://bindery.local/book.epub",
				ReaderPublicationKind.Ebook, mediaOverlayEnabled = false
			)
			val resolver = BinderyReaderPublicationResolver({ bytes }, cacheRoot, fetchResourceValidator = {
				ReaderPublicationValidator("first", bytes.size.toLong())
			})
			val first = resolver.resolve(request)
			assertEquals(false, first.fromCache)
			assertContentEquals(bytes, first.publicationFile.readBytes())
			assertEquals("first", first.publicationFile.resolveSibling("publication.etag").readText())
		} finally {
			cacheRoot.deleteRecursively()
		}
	}

	@Test
	fun cachedCopiesWithoutARecordedEtagAreAdoptedOnlyWhenTheirLengthMatches() {
		assertTrue(readerCachedPublicationIsCurrent(10, null, null))
		assertTrue(readerCachedPublicationIsCurrent(10, null, ReaderPublicationValidator(null, 99)))
		assertTrue(readerCachedPublicationIsCurrent(10, null, ReaderPublicationValidator("e", 10)))
		assertTrue(!readerCachedPublicationIsCurrent(10, null, ReaderPublicationValidator("e", 11)))
		assertTrue(readerCachedPublicationIsCurrent(10, null, ReaderPublicationValidator("e", null)))
		assertTrue(readerCachedPublicationIsCurrent(10, "e", ReaderPublicationValidator("e", 11)))
		assertTrue(!readerCachedPublicationIsCurrent(10, "e", ReaderPublicationValidator("f", 10)))
	}

	@Test
	fun resolvedPublicationPersistsAcrossSessionsAndIsReusedWithoutFetching() = runBlocking {
		val cacheRoot = createTempDirectory("navic-reader-publication-lease").toFile()
		val resolved = BinderyReaderPublicationResolver(
			fetchResourceBytes = { publicationFixture("epub", "original") },
			cacheRoot = cacheRoot
		).resolve(
			ReaderPublicationResourceRequest(
				bookId = "lease-book",
				title = "Lease Book",
				resourceHref = "/opds/books/lease-book/resources/epub",
				sourceUrl = "https://bindery.local/lease-book.epub",
				kind = ReaderPublicationKind.Ebook,
				mediaOverlayEnabled = false
			)
		)

		val publicationDirectory = resolved.publicationFile.parentFile!!
		assertTrue(publicationDirectory.isDirectory)
		// Books are kept on disk: closing the reader releases nothing and the next open reuses it.
		assertEquals(0, resolved.sessionLease.release())
		assertEpubChapter("original", resolved.publicationFile)
		assertTrue(publicationDirectory.listFiles().orEmpty().none { file -> file.name.endsWith(".tmp") })
		val reopened = BinderyReaderPublicationResolver(
			fetchResourceBytes = { error("A kept publication must not be fetched again") },
			cacheRoot = cacheRoot
		).resolve(
			ReaderPublicationResourceRequest(
				bookId = "lease-book",
				title = "Lease Book",
				resourceHref = "/opds/books/lease-book/resources/epub",
				sourceUrl = "https://bindery.local/lease-book.epub",
				kind = ReaderPublicationKind.Ebook,
				mediaOverlayEnabled = false
			)
		)
		assertTrue(reopened.fromCache)
		assertEquals(resolved.publicationUrl, reopened.publicationUrl)
	}

	@Test
	fun concurrentResolvesOfTheSameBookFetchOnce() = runBlocking {
		val cacheRoot = createTempDirectory("navic-reader-publication-concurrent").toFile()
		val fetches = AtomicInteger()
		val request = ReaderPublicationResourceRequest(
			bookId = "concurrent-book",
			title = "Concurrent Book",
			resourceHref = "/opds/books/concurrent-book/resources/epub",
			sourceUrl = "https://bindery.local/concurrent-book.epub",
			kind = ReaderPublicationKind.Ebook,
			mediaOverlayEnabled = false
		)
		// A background prefetch and a reader open race on the same book through separate resolver instances.
		val resolved = List(2) {
			async(Dispatchers.Default) {
				BinderyReaderPublicationResolver(
					fetchResourceBytes = {
						fetches.incrementAndGet()
						delay(50)
						publicationFixture("epub", "original")
					},
					cacheRoot = cacheRoot
				).resolve(request)
			}
		}.awaitAll()

		assertEquals(1, fetches.get())
		assertEquals(1, resolved.count { it.fromCache })
		assertEquals(resolved[0].publicationUrl, resolved[1].publicationUrl)
		assertEpubChapter("original", resolved[0].publicationFile)
		assertTrue(resolved[0].publicationFile.parentFile!!.listFiles().orEmpty().none { file -> file.name.endsWith(".tmp") })
	}

	@Test
	fun resolvesAuthenticatedBinderyResourceToLocalPublicationUriForWebView() = runBlocking {
		val fetchedPaths = mutableListOf<String>()
		val resolver = BinderyReaderPublicationResolver(
			fetchResourceBytes = { path ->
				fetchedPaths += path
				publicationFixture("epub", "original")
			},
			cacheRoot = createTempDirectory("navic-reader-publications").toFile()
		)
		val request = ReaderPublicationResourceRequest(
			bookId = "3693",
			title = "Alcatraz versus the Evil Librarians",
			resourceHref = "/opds/books/3693/resources/ebook-1",
			sourceUrl = "https://bindery.local/opds/books/3693/resources/ebook-1",
			kind = ReaderPublicationKind.Ebook,
			mediaOverlayEnabled = false
		)

		val resolved = resolver.resolve(request)

		assertEquals(listOf("/opds/books/3693/resources/ebook-1"), fetchedPaths)
		assertEquals("/opds/books/3693/resources/ebook-1", resolved.resourceHref)
		assertTrue(
			resolved.publicationUrl.startsWith("https://appassets.androidplatform.net/reader-cache/reader-publications/")
		)
		assertNotEquals(request.sourceUrl, resolved.publicationUrl)
		assertEquals(emptyMap(), resolved.requestHeaders)
		assertEquals(false, resolved.fromCache)
		assertTrue(resolved.publicationFile.exists())
		assertEpubChapter("original", resolved.publicationFile)
	}

	@Test
	fun reusesExistingPublicationCacheFileWithoutFetchingAgain() = runBlocking {
		var fetchCount = 0
		val cacheRoot = createTempDirectory("navic-reader-reuse-publications").toFile()
		val resolver = BinderyReaderPublicationResolver(
			fetchResourceBytes = {
				fetchCount += 1
				publicationFixture("epub", "entry $fetchCount")
			},
			cacheRoot = cacheRoot
		)
		val request = ReaderPublicationResourceRequest(
			bookId = "3693",
			title = "Alcatraz",
			resourceHref = "/opds/books/3693/resources/ebook-1",
			sourceUrl = "https://bindery.local/opds/books/3693/resources/ebook-1",
			kind = ReaderPublicationKind.Ebook,
			mediaOverlayEnabled = false
		)

		val first = resolver.resolve(request)
		val second = resolver.resolve(request)

		assertEquals(1, fetchCount)
		assertEquals(false, first.fromCache)
		assertEquals(true, second.fromCache)
		assertEquals(first.publicationUrl, second.publicationUrl)
		assertEquals(first.publicationFile.absolutePath, second.publicationFile.absolutePath)
		assertEpubChapter("entry 1", second.publicationFile)
	}

	@Test
	fun resolvesPdfResourcesToPdfCacheFiles() = runBlocking {
		val resolver = BinderyReaderPublicationResolver(
			fetchResourceBytes = { publicationFixture("pdf") },
			cacheRoot = createTempDirectory("navic-reader-pdf-publications").toFile()
		)
		val request = ReaderPublicationResourceRequest(
			bookId = "3816",
			title = "The Hobbit",
			resourceHref = "/opds/books/3816/resources/ebook-abb-pdf",
			sourceUrl = "https://bindery.local/opds/books/3816/resources/ebook-abb-pdf",
			kind = ReaderPublicationKind.Ebook,
			format = ReaderPublicationFormat.Pdf,
			mediaOverlayEnabled = false
		)

		val resolved = resolver.resolve(request)

		assertTrue(resolved.publicationUrl.endsWith("/publication.pdf"))
		assertTrue(resolved.publicationFile.name.endsWith(".pdf"))
		assertContentEquals(publicationFixture("pdf"), resolved.publicationFile.readBytes())
		assertNull(resolved.shellCoverUrl)
	}

	@Test
	fun resolvesReaderDevLocalSourceToPdfCacheFileWithoutBinderyResourceFetch() = runBlocking {
		val sourceFile = kotlin.io.path.createTempFile("navic-readerdev-source", ".pdf").toFile()
		sourceFile.writeBytes(publicationFixture("pdf"))
		val resolver = BinderyReaderPublicationResolver(
			fetchResourceBytes = { path -> error("Bindery fetch should not run for readerdev source: $path") },
			cacheRoot = createTempDirectory("navic-readerdev-pdf-publications").toFile()
		)
		val request = ReaderPublicationResourceRequest(
			bookId = "reader-dev",
			title = "PDF Navigation Fixture",
			resourceHref = "/fixtures/local/input.pdf",
			sourceUrl = sourceFile.toURI().toURL().toExternalForm(),
			kind = ReaderPublicationKind.Ebook,
			format = ReaderPublicationFormat.Pdf,
			mediaOverlayEnabled = false
		)

		val resolved = resolver.resolve(request)

		assertEquals("/fixtures/local/input.pdf", resolved.resourceHref)
		assertTrue(resolved.publicationUrl.endsWith("/publication.pdf"))
		assertContentEquals(sourceFile.readBytes(), resolved.publicationFile.readBytes())
		assertEquals(false, resolved.fromCache)
		assertNull(resolved.shellCoverUrl)
	}

	@Test
	fun resolvesFoliateFormatsToMatchingCacheFileExtensions() = runBlocking {
		val resolver = BinderyReaderPublicationResolver(
			fetchResourceBytes = { path -> publicationFixture(path.substringAfterLast('-')) },
			cacheRoot = createTempDirectory("navic-reader-foliate-format-publications").toFile()
		)
		val cases = listOf(
			ReaderPublicationFormat.Azw3 to "azw3",
			ReaderPublicationFormat.Mobi to "mobi",
			ReaderPublicationFormat.Cbz to "cbz",
			ReaderPublicationFormat.Fb2 to "fb2"
		)

		cases.forEach { (format, extension) ->
			val resolved = resolver.resolve(
				ReaderPublicationResourceRequest(
					bookId = "3816",
					title = "The Hobbit",
					resourceHref = "/opds/books/3816/resources/ebook-$extension",
					sourceUrl = "https://bindery.local/opds/books/3816/resources/ebook-$extension",
					kind = ReaderPublicationKind.Ebook,
					format = format,
					mediaOverlayEnabled = false
				)
			)

			assertTrue(resolved.publicationUrl.endsWith("/publication.$extension"))
			assertEquals("publication.$extension", resolved.publicationFile.name)
			assertContentEquals(publicationFixture(extension), resolved.publicationFile.readBytes())
			assertNull(resolved.shellCoverUrl)
		}
	}

	@Test
	fun extractsEpubCoverImageForNativeShellCoverSurface() = runBlocking {
		val coverBytes = embeddedCoverPngBytes()
		val resolver = BinderyReaderPublicationResolver(
			fetchResourceBytes = { minimalEpubWithCover(coverBytes) },
			cacheRoot = createTempDirectory("navic-reader-cover-publications").toFile()
		)
		val request = ReaderPublicationResourceRequest(
			bookId = "3816",
			title = "The Hobbit",
			resourceHref = "/opds/books/3816/resources/ebook-epub",
			sourceUrl = "https://bindery.local/opds/books/3816/resources/ebook-epub",
			kind = ReaderPublicationKind.Ebook,
			format = ReaderPublicationFormat.Epub,
			mediaOverlayEnabled = false
		)

		val resolved = resolver.resolve(request)

		assertEquals(
			"https://appassets.androidplatform.net/reader-cache/reader-publications/${resolved.cacheKey}/cover.png",
			resolved.shellCoverUrl
		)
		val coverFile = resolved.publicationFile.parentFile!!.resolve("cover.png")
		assertTrue(coverFile.isFile)
		assertEquals(coverBytes.toList(), coverFile.readBytes().toList())
	}

	@Test
	fun extractsEpubCoverImageWhenOpfParserRejectsDoctype() = runBlocking {
		val coverBytes = byteArrayOf(0x42, 0x49, 0x4e, 0x44, 0x45, 0x52, 0x59)
		val resolver = BinderyReaderPublicationResolver(
			fetchResourceBytes = { minimalEpubWithCover(coverBytes, opfDoctype = true) },
			cacheRoot = createTempDirectory("navic-reader-cover-doctype-publications").toFile()
		)
		val request = ReaderPublicationResourceRequest(
			bookId = "3816",
			title = "The Hobbit",
			resourceHref = "/opds/books/3816/resources/ebook-doctype-cover",
			sourceUrl = "https://bindery.local/opds/books/3816/resources/ebook-doctype-cover",
			kind = ReaderPublicationKind.Ebook,
			format = ReaderPublicationFormat.Epub,
			mediaOverlayEnabled = false
		)

		val resolved = resolver.resolve(request)

		assertEquals(
			"https://appassets.androidplatform.net/reader-cache/reader-publications/${resolved.cacheKey}/cover.jpg",
			resolved.shellCoverUrl
		)
		val coverFile = resolved.publicationFile.parentFile!!.resolve("cover.jpg")
		assertTrue(coverFile.isFile)
		assertEquals(coverBytes.toList(), coverFile.readBytes().toList())
	}

	@Test
	fun cachesExternalBinderyShellCoverAsLocalAssetUriForNativeCoverSurface() = runBlocking {
		val epubCoverBytes = embeddedCoverPngBytes()
		val externalCoverBytes = externalCoverPngBytes()
		val fetchedPaths = mutableListOf<String>()
		val resolver = BinderyReaderPublicationResolver(
			fetchResourceBytes = { path ->
				fetchedPaths += path
				when (path) {
					"/opds/books/3816/resources/ebook-epub" -> minimalEpubWithCover(epubCoverBytes)
					"/api/v1/books/3816/generated/fullscreen-cover?aspect=0.72" -> externalCoverBytes
					else -> error("Unexpected resource fetch: $path")
				}
			},
			cacheRoot = createTempDirectory("navic-reader-external-shell-cover").toFile()
		)
		val request = ReaderPublicationResourceRequest(
			bookId = "3816",
			title = "The Hobbit",
			resourceHref = "/opds/books/3816/resources/ebook-epub",
			sourceUrl = "https://bindery.local/opds/books/3816/resources/ebook-epub",
			kind = ReaderPublicationKind.Ebook,
			format = ReaderPublicationFormat.Epub,
			mediaOverlayEnabled = false,
			externalShellCoverHref = "/api/v1/books/3816/generated/fullscreen-cover?aspect=0.72"
		)

		val resolved = resolver.resolve(request)

		assertEquals(
			listOf(
				"/opds/books/3816/resources/ebook-epub",
				"/api/v1/books/3816/generated/fullscreen-cover?aspect=0.72"
			),
			fetchedPaths
		)
		assertTrue(
			resolved.shellCoverUrl.orEmpty().startsWith(
				"https://appassets.androidplatform.net/reader-cache/reader-publications/${resolved.cacheKey}/shell-cover-"
			)
		)
		assertTrue(resolved.shellCoverUrl.orEmpty().endsWith(".png"))
		val shellCoverFile = resolved.publicationFile.parentFile!!.resolve(
			resolved.shellCoverUrl!!.substringAfterLast('/')
		)
		assertTrue(shellCoverFile.isFile)
		assertEquals(externalCoverBytes.toList(), shellCoverFile.readBytes().toList())
		assertEquals(epubCoverBytes.toList(), resolved.publicationFile.parentFile!!.resolve("cover.png").readBytes().toList())
	}

	@Test
	fun localCacheContractIsStableAcrossBinderyBaseUrlChanges() = runBlocking {
		val cacheRoot = createTempDirectory("navic-reader-publications").toFile()
		val resolver = BinderyReaderPublicationResolver(
			fetchResourceBytes = { publicationFixture("epub", "original") },
			cacheRoot = cacheRoot
		)
		val first = resolver.resolve(
			ReaderPublicationResourceRequest(
				bookId = "3693",
				title = "Alcatraz",
				resourceHref = "/opds/books/3693/resources/readaloud-1",
				sourceUrl = "https://bindery.local/opds/books/3693/resources/readaloud-1",
				kind = ReaderPublicationKind.Readaloud,
				mediaOverlayEnabled = true
			)
		)
		val second = resolver.resolve(
			ReaderPublicationResourceRequest(
				bookId = "3693",
				title = "Alcatraz",
				resourceHref = "/opds/books/3693/resources/readaloud-1",
				sourceUrl = "https://mirror.local/opds/books/3693/resources/readaloud-1",
				kind = ReaderPublicationKind.Readaloud,
				mediaOverlayEnabled = true
			)
		)

		assertEquals(first.cacheKey, second.cacheKey)
		assertEquals(false, first.fromCache)
		assertEquals(true, second.fromCache)
		assertEquals(first.publicationFile.absolutePath, second.publicationFile.absolutePath)
		assertTrue(first.publicationUrl.startsWith("https://appassets.androidplatform.net/reader-cache/"))
	}

	@Test
	fun localCacheContractIsStableAcrossAbsoluteAndRelativeResourceUrls() = runBlocking {
		var fetchCount = 0
		val cacheRoot = createTempDirectory("navic-reader-publication-url-forms").toFile()
		val resolver = BinderyReaderPublicationResolver(
			fetchResourceBytes = {
				fetchCount += 1
				publicationFixture("epub", "entry $fetchCount")
			},
			cacheRoot = cacheRoot
		)
		val first = resolver.resolve(
			ReaderPublicationResourceRequest(
				bookId = "3693",
				title = "Alcatraz",
				resourceHref = "https://bindery.local/opds/books/3693/resources/ebook-1?download=1#ignored",
				sourceUrl = "https://bindery.local/opds/books/3693/resources/ebook-1?download=1#ignored",
				kind = ReaderPublicationKind.Ebook,
				mediaOverlayEnabled = false
			)
		)
		val second = resolver.resolve(
			ReaderPublicationResourceRequest(
				bookId = "3693",
				title = "Alcatraz",
				resourceHref = "/opds/books/3693/resources/ebook-1",
				sourceUrl = "https://mirror.local/opds/books/3693/resources/ebook-1",
				kind = ReaderPublicationKind.Ebook,
				mediaOverlayEnabled = false
			)
		)

		assertEquals(1, fetchCount)
		assertEquals(first.cacheKey, second.cacheKey)
		assertEquals(false, first.fromCache)
		assertEquals(true, second.fromCache)
		assertEquals(first.publicationFile.absolutePath, second.publicationFile.absolutePath)
		assertEpubChapter("entry 1", second.publicationFile)
	}
}

private fun assertEpubChapter(label: String, file: java.io.File) {
	java.util.zip.ZipFile(file).use { zip ->
		assertEquals("<html><body>$label</body></html>", zip.getInputStream(zip.getEntry("chapter.xhtml")).bufferedReader().use { it.readText() })
	}
}

private fun publicationFixture(extension: String, label: String = "chapter"): ByteArray = when (extension) {
	"epub", "cbz" -> java.io.ByteArrayOutputStream().also { output ->
		ZipOutputStream(output).use { zip ->
			val entries = if (extension == "epub") mapOf(
				"META-INF/container.xml" to "<container><rootfiles><rootfile full-path=\"content.opf\"/></rootfiles></container>".encodeToByteArray(),
				"content.opf" to "<package><manifest><item id=\"chapter\" href=\"chapter.xhtml\"/></manifest><spine><itemref idref=\"chapter\"/></spine></package>".encodeToByteArray(),
				"chapter.xhtml" to "<html><body>$label</body></html>".encodeToByteArray()
			) else mapOf("page.png" to embeddedCoverPngBytes())
			entries.forEach { (name, bytes) ->
				zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
			}
		}
	}.toByteArray()
	"pdf" -> "%PDF-1.7\nxref\n0 1\n0000000000 65535 f \ntrailer\n<< /Size 1 >>\nstartxref\n9\n%%EOF\n".encodeToByteArray()
	"azw3", "mobi" -> ByteArray(108).also { bytes ->
		"BOOKMOBI".encodeToByteArray().copyInto(bytes, 60)
		bytes[77] = 1
		bytes[81] = 88
		"MOBI".encodeToByteArray().copyInto(bytes, 104)
	}
	"fb2" -> "<FictionBook><body><section><p>$label</p></section></body></FictionBook>".encodeToByteArray()
	else -> error("Unknown fixture format $extension")
}

private fun embeddedCoverPngBytes(): ByteArray = java.util.Base64.getDecoder().decode(
	"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC"
)

private fun externalCoverPngBytes(): ByteArray = java.util.Base64.getDecoder().decode(
	"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGNgYPgPAAEDAQAIicLsAAAAAElFTkSuQmCC"
)

private fun minimalEpubWithCover(
	coverBytes: ByteArray,
	opfDoctype: Boolean = false
): ByteArray {
	val output = java.io.ByteArrayOutputStream()
	ZipOutputStream(output).use { zip ->
		zip.putNextEntry(ZipEntry("META-INF/container.xml"))
		zip.write(
			"""
			<?xml version="1.0" encoding="UTF-8"?>
			<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
				<rootfiles>
					<rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
				</rootfiles>
			</container>
			""".trimIndent().encodeToByteArray()
		)
		zip.closeEntry()
		zip.putNextEntry(ZipEntry("OEBPS/content.opf"))
		val opfDoctypeLine = if (opfDoctype) {
			"""<!DOCTYPE package [ <!ENTITY navic "cover"> ]>"""
		} else {
			""
		}
		val coverManifestItem = if (opfDoctype) {
			"""<item id="cover.jpg" href="images/cover.jpg" media-type="image/jpeg"/>"""
		} else {
			"""<item id="cover-image" href="images/cover.png" media-type="image/png" properties="cover-image"/>"""
		}
		zip.write(
			"""
			<?xml version="1.0" encoding="UTF-8"?>
			$opfDoctypeLine
			<package version="3.0" xmlns="http://www.idpf.org/2007/opf">
				<metadata>
					<meta name="cover" content="cover.jpg"/>
				</metadata>
				<manifest>
					$coverManifestItem
					<item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>
				</manifest>
				<spine>
					<itemref idref="chapter"/>
				</spine>
			</package>
			""".trimIndent().encodeToByteArray()
		)
		zip.closeEntry()
		val coverPath = if (opfDoctype) "OEBPS/images/cover.jpg" else "OEBPS/images/cover.png"
		zip.putNextEntry(ZipEntry(coverPath))
		zip.write(coverBytes)
		zip.closeEntry()
	}
	return output.toByteArray()
}
