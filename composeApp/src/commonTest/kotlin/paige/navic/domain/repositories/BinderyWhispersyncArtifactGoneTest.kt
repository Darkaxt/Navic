package paige.navic.domain.repositories

import com.russhwolf.settings.MapSettings
import kotlinx.coroutines.runBlocking
import paige.navic.data.remote.bindery.isBinderyNotFound
import paige.navic.domain.manager.PreferenceManager
import paige.navic.domain.models.IntegrationService
import paige.navic.reader.WordSyncTestFixtures
import paige.navic.ui.screens.reader.ReaderWhispersyncLaunchAttachment
import paige.navic.ui.screens.reader.currentWhispersyncAttachment
import paige.navic.ui.screens.reader.replacementWhispersyncAttachment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Bindery keeps only the newest Whispersync artifact; an older artifact id answers 404. */
class BinderyWhispersyncArtifactGoneTest {
	@Test
	fun goneSidecarIsNotServedFromTheStaleCacheAndKeepsBinderyUp() = runBlocking {
		val api = FakeBinderyApiClient(whispersyncSidecarJson = GoneTestSidecarJson)
		val cache = RecordingBinderyMetadataCache()
		var now = 1_000L
		val preferences = configuredPreferences()
		val repository = BinderyRepository(
			preferenceManager = preferences,
			apiClient = api,
			metadataCache = cache,
			currentTimeMillis = { now }
		)
		repository.getWhispersyncSidecar(OldSidecarPath).getOrThrow()
		now += BINDERY_METADATA_CACHE_FRESH_MILLIS + 10L
		api.goneSidecarPaths += OldSidecarPath

		val result = repository.getWhispersyncSidecar(OldSidecarPath)

		assertTrue(result.exceptionOrNull()?.isBinderyNotFound() == true)
		assertNull(repository.getCachedWhispersyncSidecar(OldSidecarPath).getOrThrow())
		assertFalse(IntegrationService.Bindery in preferences.failedIntegrationServices)
	}

	@Test
	fun goneWordSyncArtifactIsNotServedFromItsCacheAndKeepsBinderyUp() = runBlocking {
		val api = FakeBinderyApiClient(wordSyncIndexJson = WordSyncTestFixtures.indexJson(17))
		val cache = RecordingBinderyMetadataCache()
		var now = 1L
		val preferences = configuredPreferences()
		val repository = BinderyRepository(
			preferenceManager = preferences,
			apiClient = api,
			metadataCache = cache,
			currentTimeMillis = { now }
		)
		repository.getWordSyncIndex(WordSyncTestFixtures.identity(17), discovery(17)).getOrThrow()
		now += BINDERY_METADATA_CACHE_FRESH_MILLIS + 10L
		api.goneWordSyncArtifactIds += 17L

		val result = repository.getWordSyncIndex(WordSyncTestFixtures.identity(17), discovery(17))

		assertTrue(result.exceptionOrNull()?.isBinderyNotFound() == true)
		assertFalse(IntegrationService.Bindery in preferences.failedIntegrationServices)
	}

	@Test
	fun listingNamesTheCurrentArtifactForTheSameBookEbookAndAudiobook() {
		val sync = BinderyBookSync(
			bookId = 7,
			syncPairs = listOf(
				pair(ebook = 11, audiobook = 13, artifactId = 18),
				pair(ebook = 12, audiobook = 13, artifactId = 19),
				pair(ebook = 11, audiobook = 14, artifactId = 20)
			)
		)

		val current = sync.currentWhispersyncAttachment(
			bookId = "7",
			attachment = oldAttachment(ebook = "11"),
			opdsBaseUrl = "https://bindery.example.com/opds"
		)

		assertEquals("18", current?.artifactId)
		assertTrue(current?.sidecarPath.orEmpty().endsWith("/books/7/sync/18"))
		assertEquals(18L, current?.wordSync?.identity?.artifactId)
		assertEquals("13", current?.audiobookBookFileId)
		// Two ebooks share the audiobook: without the ebook id the pairing is ambiguous.
		assertNull(
			sync.currentWhispersyncAttachment("7", oldAttachment(ebook = null), "https://bindery.example.com/opds")
		)
	}

	@Test
	fun replacementForcesOneListingReadAndIgnoresAnUnchangedArtifact() = runBlocking {
		val api = FakeBinderyApiClient(
			bookSync = BinderyBookSync(bookId = 7, syncPairs = listOf(pair(ebook = 11, audiobook = 13, artifactId = 17)))
		)
		val repository = configuredBinderyRepository(api, RecordingBinderyMetadataCache()) { 1_000L }
		repository.getBookSync("7").getOrThrow()

		assertNull(repository.replacementWhispersyncAttachment("7", oldAttachment(ebook = "11")))

		api.currentBookSync = BinderyBookSync(bookId = 7, syncPairs = listOf(pair(ebook = 11, audiobook = 13, artifactId = 18)))
		val replacement = repository.replacementWhispersyncAttachment("7", oldAttachment(ebook = "11"))

		assertEquals("18", replacement?.artifactId)
		assertEquals(listOf("7", "7", "7"), api.bookSyncIds)
	}

	private fun configuredPreferences(): PreferenceManager =
		PreferenceManager(MapSettings()).apply {
			binderyEnabled = true
			binderyOpdsBaseUrl = " https://bindery.example.com/opds/ "
			binderyApiKey = " secret "
		}

	private fun oldAttachment(ebook: String?): ReaderWhispersyncLaunchAttachment =
		ReaderWhispersyncLaunchAttachment(
			sidecarPath = OldSidecarPath,
			artifactId = "17",
			audiobookId = "5",
			audiobookBookFileId = "13",
			ebookBookFileId = ebook
		)

	private fun pair(ebook: Long, audiobook: Long, artifactId: Long): BinderySyncPair =
		BinderySyncPair(
			bookId = 7,
			ebookBookFileId = ebook,
			audiobookBookFileId = audiobook,
			whispersync = BinderyWhispersyncArtifact(
				status = "ready",
				artifactId = artifactId,
				artifactHref = "/opds/books/7/sync/$artifactId",
				wordSync = discovery(artifactId)
			)
		)

	private fun discovery(artifactId: Long): BinderyWordSyncDiscovery = BinderyWordSyncDiscovery(
		status = "ready",
		schema = "bindery.whispersync.wordsync.index.v1",
		indexHref = "/opds/books/7/sync/$artifactId/wordsync/index",
		opdsIndexHref = "/opds/books/7/sync/$artifactId/wordsync/index",
		format = "chapter-sharded-json",
		compression = "http",
		timeScale = 1000,
		shardCount = 1,
		audioWordCount = 3,
		matchedAudioWordCount = 2,
		reviewAudioWordCount = 1,
		unmatchedAudioWordCount = 0,
		unmatchedEbookWordCount = 0,
		coverage = 2.0 / 3.0
	)
}

private const val OldSidecarPath = "https://bindery.example.com/opds/books/7/sync/17"

private val GoneTestSidecarJson = """
{
  "schema": "bindery.whispersync.sidecar.v1",
  "bookId": 7,
  "ebookBookFileId": 11,
  "audiobookBookFileId": 13,
  "cues": [
    {
      "id": 1,
      "audioHref": "Part 01.mp3",
      "audioStart": 0,
      "audioEnd": 18.04,
      "ebookHref": "OEBPS/Text/chapter.xhtml",
      "ebookStart": 0,
      "ebookEnd": 78,
      "text": "I am not a good person."
    }
  ]
}
""".trimIndent()
