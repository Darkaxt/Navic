package paige.navic.ui.screens.reader

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import paige.navic.reader.ReaderPageBitmapQuality

// #93 F3: the manifest is rebuilt from per-entry cached text instead of re-encoding every entry.
class ReaderPageRasterManifestTextTest {
	@Test
	fun cachedEntryTextRoundTripsThroughTheManifest() {
		val root = Files.createTempDirectory("manifest-text").toFile()
		try {
			val entries = (0 until 5).map { ordinal -> entry(ordinal, aliased = ordinal % 2 == 0) }
			val manifest = ReaderPageRasterManifest(root)
			assertEquals(true, manifest.write(entries))

			val json = Json.parseToJsonElement(manifest.file.readText()).jsonObject
			assertEquals(ReaderPageRasterSchemaVersion, json["schemaVersion"]!!.jsonPrimitive.int)
			assertEquals(entries.size, json["entries"]!!.jsonArray.size)
			assertEquals(entries.sortedBy { it.key.digest }, manifest.read())
		} finally {
			root.deleteRecursively()
		}
	}

	@Test
	fun anEntryIsEncodedOnceAndACopyIsEncodedAfresh() {
		val original = entry(1, aliased = false)
		val first = original.manifestJson
		assertSame(first, original.manifestJson)
		val touched = original.copy(lastAccessEpochMillis = 999L)
		assertEquals(first.replace("\"lastAccessEpochMillis\":1", "\"lastAccessEpochMillis\":999"), touched.manifestJson)
		assertEquals("{\"schemaVersion\":$ReaderPageRasterSchemaVersion,\"entries\":[]}", readerPageRasterManifestText(emptyList()))
	}

	private fun entry(ordinal: Int, aliased: Boolean): ReaderPageRasterManifestEntry {
		val key = ReaderPageRasterKey(
			publicationHash = "book".readerPageRasterHash(),
			paginationHash = "pagination".readerPageRasterHash(),
			spineIndex = 2,
			hrefHash = "chapter".readerPageRasterHash(),
			chapterPageIndex = ordinal,
			visualPageOrdinal = ordinal,
			viewportWidth = 1000,
			viewportHeight = 800,
			layoutHash = "layout".readerPageRasterHash(),
			decorationHash = "decoration".readerPageRasterHash(),
			quality = ReaderPageBitmapQuality.entries.first(),
			pageCount = 5
		)
		return ReaderPageRasterManifestEntry(
			key = key,
			rasterFileName = "${key.digest}.png",
			byteSize = 100L + ordinal,
			lastAccessEpochMillis = 1L,
			metadata = ReaderPageRasterMetadata(
				surfaceLeft = 0,
				surfaceTop = 0,
				surfaceRight = 1000,
				surfaceBottom = 800,
				fullLeafRect = ReaderPageRasterRect(10, 20, 990, 780),
				leftLeafRect = null,
				gutterRect = ReaderPageRasterRect(495, 20, 505, 780),
				rightLeafRect = null,
				reverseFaceColor = -1,
				carriesCase = ordinal == 3
			),
			issuedDigest = if (aliased) "planned-$ordinal" else null,
			aliasToken = if (aliased) "install-1" else null
		)
	}
}
