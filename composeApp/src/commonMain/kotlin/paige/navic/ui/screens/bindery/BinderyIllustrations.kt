package paige.navic.ui.screens.bindery

import paige.navic.data.remote.bindery.encodeUrlPathSegment
import paige.navic.domain.repositories.BinderyCatalog
import paige.navic.domain.repositories.BinderyManifest

/** Bindery's POST action asking for an illustrated edition (Bindery `docs/illustration-requests.md`). */
internal const val BINDERY_ILLUSTRATIONS_REQUEST_REL = "https://bindery.app/opds/rel/illustrations-request"

/** The eBook feed narrowed by Bindery to books whose illustrated edition is ready. */
internal const val BinderyIllustratedEbooksPath = "/opds/formats/ebook?illustrations=ready"

enum class BinderyIllustrationsStatus { Ready, Partial, Failed }

enum class BinderyIllustrationsRequestState { Requested, InProgress, Done, Declined, Cancelled }

/**
 * A book's illustrated edition as Bindery reports it: [status] is absent when the book is not
 * illustrated, [requestState] is the active (or else latest) request. [requestPath] is the advertised
 * POST action; [withdrawPath] is the DELETE route, offered only while the request is still `requested`.
 */
data class BinderyIllustrationsInfo(
	val status: BinderyIllustrationsStatus? = null,
	val requestState: BinderyIllustrationsRequestState? = null,
	val requestPath: String? = null,
	val withdrawPath: String? = null
) {
	val isEmpty: Boolean
		get() = status == null && requestState == null && requestPath == null
}

fun BinderyManifest.illustrationsInfo(bookId: String): BinderyIllustrationsInfo {
	val illustrations = propertyValues.objectBag("illustrations")
	val status = when (illustrations?.string("status")?.trim()?.lowercase()) {
		"ready" -> BinderyIllustrationsStatus.Ready
		"partial" -> BinderyIllustrationsStatus.Partial
		"failed" -> BinderyIllustrationsStatus.Failed
		else -> null
	}
	val requestState = when (illustrations?.objectBag("request")?.string("state")?.trim()?.lowercase()) {
		"requested" -> BinderyIllustrationsRequestState.Requested
		"in_progress" -> BinderyIllustrationsRequestState.InProgress
		"done" -> BinderyIllustrationsRequestState.Done
		"declined" -> BinderyIllustrationsRequestState.Declined
		"cancelled" -> BinderyIllustrationsRequestState.Cancelled
		else -> null
	}
	val requestPath = links
		.firstOrNull { link -> link.rel.any { it.equals(BINDERY_ILLUSTRATIONS_REQUEST_REL, ignoreCase = true) } }
		?.href
		?.trim()
		?.takeIf { it.isNotEmpty() }
	val withdrawPath = bookId.trim()
		.takeIf { it.isNotEmpty() && requestState == BinderyIllustrationsRequestState.Requested }
		?.let { id -> "/opds/books/${encodeUrlPathSegment(id)}/illustrations/request" }
	return BinderyIllustrationsInfo(status, requestState, requestPath, withdrawPath)
}

/** The illustrated-books feed path with the reader's language filter applied. */
internal fun binderyIllustratedCatalogPath(languageFilter: String?): String =
	binderyAvailabilityFilteredCatalogPath(
		path = BinderyIllustratedEbooksPath,
		languageFilter = languageFilter,
		mode = BinderyAvailabilityQueryMode.List
	)

/** The hub with [BinderyHubState.illustrated] loaded through [fetch]; unchanged when it fails. */
internal suspend fun BinderyHubState.withIllustratedCatalog(
	languageFilter: String?,
	fetch: suspend (String) -> BinderyCatalog?
): BinderyHubState {
	val catalog = fetch(binderyIllustratedCatalogPath(languageFilter))
		?.withFollowingPages(fetch = fetch)
		?: return this
	return copy(illustrated = catalog)
}

fun BinderyHubState.illustratedBooks(): List<BinderyCatalogCard.Book> =
	illustrated
		?.let { catalog -> binderyCatalogCards(catalog, BinderyCatalogTab.Books) }
		.orEmpty()
		.filterIsInstance<BinderyCatalogCard.Book>()
