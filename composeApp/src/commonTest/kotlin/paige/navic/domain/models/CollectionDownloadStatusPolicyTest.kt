package paige.navic.domain.models

import paige.navic.data.database.entities.DownloadEntity
import paige.navic.data.database.entities.DownloadStatus
import kotlin.test.Test
import kotlin.test.assertEquals

class CollectionDownloadStatusPolicyTest {
	@Test
	fun collectionStatusShowsQueuedWhenAnyCollectionSongIsQueued() {
		assertEquals(
			DownloadStatus.QUEUED,
			collectionDownloadStatus(
				songIds = listOf("a", "b"),
				downloads = listOf(
					DownloadEntity("a", DownloadStatus.QUEUED),
					DownloadEntity("b", DownloadStatus.NOT_DOWNLOADED)
				)
			)
		)
	}

	@Test
	fun collectionStatusPrefersActiveDownloadOverQueuedDownload() {
		assertEquals(
			DownloadStatus.DOWNLOADING,
			collectionDownloadStatus(
				songIds = listOf("a", "b"),
				downloads = listOf(
					DownloadEntity("a", DownloadStatus.QUEUED),
					DownloadEntity("b", DownloadStatus.DOWNLOADING)
				)
			)
		)
	}

	@Test
	fun collectionStatusStillRequiresEverySongDownloadedForDownloadedState() {
		assertEquals(
			DownloadStatus.NOT_DOWNLOADED,
			collectionDownloadStatus(
				songIds = listOf("a", "b"),
				downloads = listOf(DownloadEntity("a", DownloadStatus.DOWNLOADED))
			)
		)
	}

	@Test
	fun enqueueRepairsMissingAndTruncatedFilesButKeepsUsableAndActiveDownloads() {
		val sizes = mapOf("intact" to 32_768L, "damaged" to 200L)
		assertEquals(
			listOf("lost", "damaged", "missing", "failed"),
			collectionSongIdsToQueue(
				songIds = listOf("intact", "lost", "damaged", "downloading", "queued", "missing", "failed"),
				downloads = listOf(
					DownloadEntity("intact", DownloadStatus.DOWNLOADED, filePath = "intact", ownerId = "owner"),
					DownloadEntity("lost", DownloadStatus.DOWNLOADED, filePath = "lost", ownerId = "owner"),
					DownloadEntity("damaged", DownloadStatus.DOWNLOADED, filePath = "damaged", ownerId = "owner"),
					DownloadEntity("downloading", DownloadStatus.DOWNLOADING),
					DownloadEntity("queued", DownloadStatus.QUEUED),
					DownloadEntity("failed", DownloadStatus.FAILED)
				),
				isDownloadedAudioAvailable = { row ->
					downloadedAudioPath(row, "owner") { path -> sizes[path]?.let(::shouldUseDownloadedAudioFile) == true } != null
				}
			)
		)
	}
}
