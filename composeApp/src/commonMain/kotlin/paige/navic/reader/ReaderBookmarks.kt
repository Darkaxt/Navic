package paige.navic.reader

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val ReaderBookmarkJson = Json {
	ignoreUnknownKeys = true
	encodeDefaults = false
}

@Serializable
data class ReaderBookmark(
	val id: String,
	val bookId: String,
	val bookTitle: String,
	val href: String? = null,
	val cfi: String? = null,
	val progress: Double? = null,
	val sectionTitle: String? = null,
	/** Edition the mark was made in; null for marks saved before editions were recorded. */
	val edition: String? = null
) {
	val displayTitle: String
		get() = sectionTitle ?: href ?: cfi ?: bookTitle

	fun toLocator(): ReaderLocator =
		ReaderLocator(
			href = href?.trim()?.takeIf { it.isNotEmpty() },
			cfi = cfi?.trim()?.takeIf { it.isNotEmpty() },
			progress = progress
		)
}

data class ReaderBookmarkState(
	val bookmarks: List<ReaderBookmark> = emptyList()
) {
	fun bookmarksForEdition(bookId: String, edition: String?): List<ReaderBookmark> =
		bookmarks.filter { it.bookId == bookId && readerMarkBelongsToEdition(it.edition, edition) }

	fun isBookmarked(bookId: String, locator: ReaderLocator?, edition: String? = null): Boolean =
		bookmarkForLocator(bookId, locator, edition) != null

	fun bookmarkForLocator(
		bookId: String,
		locator: ReaderLocator?,
		edition: String? = null
	): ReaderBookmark? {
		val key = locator?.bookmarkTargetKey() ?: return null
		return bookmarksForEdition(bookId, edition).firstOrNull { it.targetKey == key }
	}

	fun toggleBookmark(
		bookId: String,
		bookTitle: String,
		locator: ReaderLocator?,
		sectionTitle: String?,
		edition: String? = null
	): ReaderBookmarkState {
		val bookmark = readerBookmarkFromLocator(
			bookId = bookId,
			bookTitle = bookTitle,
			locator = locator,
			sectionTitle = sectionTitle,
			edition = edition
		) ?: return this
		val existing = bookmarkForLocator(bookId, locator, edition)
		return copy(bookmarks = if (existing == null) bookmarks + bookmark else bookmarks - existing)
	}
}

fun readerBookmarkFromLocator(
	bookId: String,
	bookTitle: String,
	locator: ReaderLocator?,
	sectionTitle: String?,
	edition: String? = null
): ReaderBookmark? {
	val key = locator?.bookmarkTargetKey() ?: return null
	return ReaderBookmark(
		id = readerMarkId(bookId, edition, key),
		bookId = bookId,
		bookTitle = bookTitle,
		href = locator.href?.trim()?.takeIf { it.isNotEmpty() },
		cfi = locator.cfi?.trim()?.takeIf { it.isNotEmpty() },
		progress = locator.progress?.takeIf(Double::isFinite),
		sectionTitle = sectionTitle?.trim()?.takeIf { it.isNotEmpty() },
		edition = edition
	)
}

/** The edition a mark belongs to: the EPUB resource without its server address. */
internal val ReaderPublicationIdentity.markEdition: String?
	get() = canonicalReaderResourceHref(resourceHref)

/** CFIs are paths inside one EPUB, so two editions of a book can share one. Old marks have no edition and show in all. */
internal fun readerMarkBelongsToEdition(markEdition: String?, edition: String?): Boolean =
	markEdition == null || edition == null || markEdition == edition

internal fun readerMarkId(bookId: String, edition: String?, target: String): String =
	listOfNotNull(bookId, edition, target).joinToString("|")

fun encodeReaderBookmarks(bookmarks: List<ReaderBookmark>): String =
	ReaderBookmarkJson.encodeToString(bookmarks)

fun decodeReaderBookmarks(json: String): List<ReaderBookmark> =
	runCatching {
		ReaderBookmarkJson.decodeFromString<List<ReaderBookmark>>(json)
			.filter { it.id.isNotBlank() && it.bookId.isNotBlank() }
	}.getOrDefault(emptyList())

private val ReaderBookmark.targetKey: String?
	get() = cfi?.trim()?.takeIf { it.isNotEmpty() }
		?: href?.trim()?.takeIf { it.isNotEmpty() }

private fun ReaderLocator.bookmarkTargetKey(): String? =
	cfi?.trim()?.takeIf { it.isNotEmpty() }
		?: href?.trim()?.takeIf { it.isNotEmpty() }
