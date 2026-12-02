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
	val withdrawPath: String? = null,
	/** Plates in the illustrated edition and how many of them have a living clip. */
	val plates: Int? = null,
	val livingPlates: Int? = null,
	/** The active request's progress, 0..1, and which stage it is in ("plates" or "clips"). */
	val requestProgress: Double? = null,
	val requestStage: String? = null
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
	val request = illustrations?.objectBag("request")
	val requestState = when (request?.string("state")?.trim()?.lowercase()) {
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
	return BinderyIllustrationsInfo(
		status = status,
		requestState = requestState,
		requestPath = requestPath,
		withdrawPath = withdrawPath,
		plates = illustrations?.number("plates")?.toInt()?.takeIf { it >= 0 },
		livingPlates = illustrations?.number("living")?.toInt()?.takeIf { it >= 0 },
		requestProgress = request?.number("progress")?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0),
		requestStage = request?.string("stage")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
	)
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

/** What became of one piece of a book's generated artwork. */
enum class BinderyArtworkState { Generated, Partial, Generating, Requested, Declined, Failed, None }

/** One status line of the book's actions sheet: its state and, while generating, the progress 0..1. */
data class BinderyArtworkStatus(
	val state: BinderyArtworkState,
	val progress: Double? = null,
	/** "20 of 24" style counts, when known. */
	val done: Int? = null,
	val total: Int? = null
)

/** The landscape cover (CoverX) of one ebook file: Bindery's sidecar status, then its cover request. */
fun binderyCoverStatus(coverxStatus: String?, coverRequestState: String?): BinderyArtworkStatus =
	BinderyArtworkStatus(
		when {
			coverxStatus == "ready" -> BinderyArtworkState.Generated
			coverxStatus == "running" || coverRequestState == "in_progress" -> BinderyArtworkState.Generating
			coverxStatus == "pending" || coverRequestState == "requested" -> BinderyArtworkState.Requested
			coverRequestState == "declined" -> BinderyArtworkState.Declined
			coverxStatus == "failed" -> BinderyArtworkState.Failed
			else -> BinderyArtworkState.None
		}
	)

private fun BinderyIllustrationsInfo.activeState(): BinderyArtworkState? = when (requestState) {
	BinderyIllustrationsRequestState.InProgress -> BinderyArtworkState.Generating
	BinderyIllustrationsRequestState.Requested -> BinderyArtworkState.Requested
	else -> null
}

/** The illustrated edition: an active request wins over an older partial or failed edition. */
fun BinderyIllustrationsInfo.platesStatus(): BinderyArtworkStatus {
	val active = activeState()
	val inPlateStage = requestStage == null || requestStage == "plates"
	return when {
		status == BinderyIllustrationsStatus.Ready -> BinderyArtworkStatus(BinderyArtworkState.Generated, total = plates)
		active == BinderyArtworkState.Generating && !inPlateStage ->
			BinderyArtworkStatus(BinderyArtworkState.Generated, total = plates)
		active != null -> BinderyArtworkStatus(active, progress = requestProgress.takeIf { inPlateStage })
		requestState == BinderyIllustrationsRequestState.Declined -> BinderyArtworkStatus(BinderyArtworkState.Declined)
		status == BinderyIllustrationsStatus.Partial -> BinderyArtworkStatus(BinderyArtworkState.Partial, total = plates)
		status == BinderyIllustrationsStatus.Failed -> BinderyArtworkStatus(BinderyArtworkState.Failed)
		else -> BinderyArtworkStatus(BinderyArtworkState.None)
	}
}

/** The living clips of the plates: counted when Bindery reports them, generating in the request's clip stage. */
fun BinderyIllustrationsInfo.clipsStatus(): BinderyArtworkStatus {
	if (requestState == BinderyIllustrationsRequestState.InProgress && requestStage == "clips") {
		return BinderyArtworkStatus(BinderyArtworkState.Generating, progress = requestProgress)
	}
	val living = livingPlates ?: 0
	return when {
		living > 0 -> BinderyArtworkStatus(
			if (plates == null || living >= plates) BinderyArtworkState.Generated else BinderyArtworkState.Partial,
			done = living,
			total = plates
		)
		activeState() != null -> BinderyArtworkStatus(BinderyArtworkState.Requested)
		else -> BinderyArtworkStatus(BinderyArtworkState.None)
	}
}
