package paige.navic.ui.screens.reader

import paige.navic.data.remote.bindery.binderyEndpoint
import paige.navic.domain.repositories.BinderyBookSync
import paige.navic.domain.repositories.BinderyRepository
import paige.navic.domain.repositories.BinderyWordSyncReference
import paige.navic.domain.repositories.hasReadyWhispersyncArtifact
import paige.navic.domain.repositories.wordSyncReferenceOrNull
import paige.navic.reader.ReaderEngineCapability
import paige.navic.reader.supportsReaderEngineCapability
import paige.navic.ui.navigation.Screen

internal data class ReaderWhispersyncLaunchAttachment(
	val sidecarPath: String,
	val artifactId: String,
	val audiobookId: String?,
	val audiobookBookFileId: String,
	val audiobookTitle: String? = null,
	val wordSync: BinderyWordSyncReference? = null,
	val ebookBookFileId: String? = null
)

internal fun Screen.Reader.whispersyncLaunchAttachment(): ReaderWhispersyncLaunchAttachment? {
	if (!publicationFormat.supportsReaderEngineCapability(ReaderEngineCapability.MediaOverlay)) return null
	val sidecarPath = whispersyncSidecarUrl.normalizedWhispersyncRouteValue() ?: return null
	val artifactId = whispersyncArtifactId.normalizedWhispersyncRouteValue()
		?: sidecarPath.derivedWhispersyncArtifactId()
		?: return null
	val audiobookId = whispersyncAudiobookId.normalizedWhispersyncRouteValue()
	val audiobookBookFileId = whispersyncAudiobookBookFileId.normalizedWhispersyncRouteValue() ?: return null
	return ReaderWhispersyncLaunchAttachment(
		sidecarPath = sidecarPath,
		artifactId = artifactId,
		audiobookId = audiobookId,
		audiobookBookFileId = audiobookBookFileId,
		audiobookTitle = whispersyncAudiobookTitle.normalizedWhispersyncRouteValue(),
		wordSync = whispersyncWordSync,
		ebookBookFileId = ebookBookFileId.normalizedWhispersyncRouteValue()
	)
}

/**
 * Bindery keeps only the newest Whispersync artifact per pairing, so an older artifact id answers 404.
 * The book's sync listing names the current artifact for the same book, ebook and audiobook.
 */
internal fun BinderyBookSync.currentWhispersyncAttachment(
	bookId: String,
	attachment: ReaderWhispersyncLaunchAttachment,
	opdsBaseUrl: String
): ReaderWhispersyncLaunchAttachment? {
	val expectedBookId = bookId.trim().toLongOrNull()?.takeIf { it > 0L } ?: return null
	val expectedAudiobook = attachment.audiobookBookFileId.toLongOrNull()?.takeIf { it > 0L } ?: return null
	val expectedEbook = attachment.ebookBookFileId?.toLongOrNull()
	val pair = syncPairs.filter { pair ->
		pair.bookId == expectedBookId &&
			pair.audiobookBookFileId == expectedAudiobook &&
			(expectedEbook == null || pair.ebookBookFileId == expectedEbook) &&
			pair.hasReadyWhispersyncArtifact()
	}.singleOrNull() ?: return null
	val artifact = pair.whispersync ?: return null
	val artifactId = artifact.artifactId?.takeIf { it > 0L } ?: return null
	val href = artifact.artifactHref?.trim()?.takeIf { it.isNotEmpty() } ?: return null
	return attachment.copy(
		sidecarPath = binderyEndpoint(opdsBaseUrl, href),
		artifactId = artifactId.toString(),
		wordSync = pair.wordSyncReferenceOrNull()
	)
}

/** Re-reads the book's sync listing; returns an attachment only when it names a different artifact. */
internal suspend fun BinderyRepository.replacementWhispersyncAttachment(
	bookId: String,
	attachment: ReaderWhispersyncLaunchAttachment
): ReaderWhispersyncLaunchAttachment? =
	getBookSync(bookId, forceRefresh = true).getOrNull()
		?.currentWhispersyncAttachment(bookId, attachment, configuredOpdsBaseUrl)
		?.takeIf { it.artifactId != attachment.artifactId }

internal enum class ReaderWordSyncReferenceResolutionReason(val logValue: String) {
	Resolved("resolved"),
	InvalidLaunch("identity-invalid"),
	ReferenceMissing("reference-missing"),
	BookMismatch("book-mismatch"),
	AudiobookMismatch("audiobook-mismatch"),
	ArtifactMismatch("artifact-mismatch"),
	Ambiguous("ambiguous")
}

internal data class ReaderWordSyncReferenceResolution(
	val reference: BinderyWordSyncReference?,
	val reason: ReaderWordSyncReferenceResolutionReason,
	val candidateCount: Int
)

internal fun BinderyBookSync.wordSyncReferenceResolutionForLaunch(
	bookId: String,
	attachment: ReaderWhispersyncLaunchAttachment
): ReaderWordSyncReferenceResolution {
	val expectedBookId = bookId.trim().toLongOrNull()?.takeIf { it > 0L }
	val expectedAudiobookBookFileId = attachment.audiobookBookFileId.toLongOrNull()
		?.takeIf { it > 0L }
	val expectedArtifactId = attachment.artifactId.toLongOrNull()?.takeIf { it > 0L }
	if (
		expectedBookId == null ||
		expectedAudiobookBookFileId == null ||
		expectedArtifactId == null
	) {
		return ReaderWordSyncReferenceResolution(
			reference = null,
			reason = ReaderWordSyncReferenceResolutionReason.InvalidLaunch,
			candidateCount = 0
		)
	}
	val references = syncPairs.mapNotNull { pair -> pair.wordSyncReferenceOrNull() }
	if (references.isEmpty()) {
		return ReaderWordSyncReferenceResolution(
			reference = null,
			reason = ReaderWordSyncReferenceResolutionReason.ReferenceMissing,
			candidateCount = 0
		)
	}
	val bookMatches = references.filter { reference ->
		reference.identity.bookId == expectedBookId
	}
	if (bookMatches.isEmpty()) {
		return ReaderWordSyncReferenceResolution(
			reference = null,
			reason = ReaderWordSyncReferenceResolutionReason.BookMismatch,
			candidateCount = 0
		)
	}
	val audiobookMatches = bookMatches.filter { reference ->
		reference.identity.audiobookBookFileId == expectedAudiobookBookFileId
	}
	if (audiobookMatches.isEmpty()) {
		return ReaderWordSyncReferenceResolution(
			reference = null,
			reason = ReaderWordSyncReferenceResolutionReason.AudiobookMismatch,
			candidateCount = 0
		)
	}
	val artifactMatches = audiobookMatches.filter { reference ->
		reference.identity.artifactId == expectedArtifactId
	}
	return if (artifactMatches.size == 1) {
		ReaderWordSyncReferenceResolution(
			reference = artifactMatches.single(),
			reason = ReaderWordSyncReferenceResolutionReason.Resolved,
			candidateCount = 1
		)
	} else {
		ReaderWordSyncReferenceResolution(
			reference = null,
			reason = if (artifactMatches.isEmpty()) {
				ReaderWordSyncReferenceResolutionReason.ArtifactMismatch
			} else {
				ReaderWordSyncReferenceResolutionReason.Ambiguous
			},
			candidateCount = artifactMatches.size
		)
	}
}

internal fun BinderyBookSync.wordSyncReferenceForLaunch(
	bookId: String,
	attachment: ReaderWhispersyncLaunchAttachment
): BinderyWordSyncReference? = wordSyncReferenceResolutionForLaunch(
	bookId = bookId,
	attachment = attachment
).reference

private fun String?.normalizedWhispersyncRouteValue(): String? =
	this?.trim()?.takeIf { it.isNotEmpty() }

private fun String.derivedWhispersyncArtifactId(): String? {
	val path = substringBefore('#')
		.substringBefore('?')
		.trim()
		.trimEnd('/')
	return path.substringAfterLast('/', missingDelimiterValue = path)
		.trim()
		.takeIf { it.isNotEmpty() }
}
