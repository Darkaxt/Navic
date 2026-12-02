package paige.navic.ui.screens.bindery

import kotlinx.coroutines.test.runTest
import paige.navic.domain.repositories.BinderyCatalog
import paige.navic.domain.repositories.BinderyLink
import paige.navic.domain.repositories.BinderyManifest
import paige.navic.domain.repositories.BinderyPropertyBag
import paige.navic.domain.repositories.BinderyPropertyValue
import paige.navic.domain.repositories.BinderyPublication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// #84: the open sheet's illustrations line and the hub's illustrated-books feed.
class BinderyIllustrationsTest {
	private fun manifest(status: String? = null, state: String? = null, requestLink: Boolean = false): BinderyManifest {
		val illustrations = buildMap<String, BinderyPropertyValue> {
			status?.let { put("status", BinderyPropertyValue.StringValue(it)) }
			state?.let {
				put("request", BinderyPropertyValue.ObjectValue(mapOf("state" to BinderyPropertyValue.StringValue(it))))
			}
		}
		return BinderyManifest(
			id = "42",
			title = "Book",
			propertyValues = BinderyPropertyBag(
				if (illustrations.isEmpty()) emptyMap()
				else mapOf("illustrations" to BinderyPropertyValue.ObjectValue(illustrations))
			),
			links = listOfNotNull(
				BinderyLink(href = "/opds/books/42/file", rel = listOf("http://opds-spec.org/acquisition")),
				BinderyLink(
					href = "/opds/books/42/illustrations/request",
					rel = listOf(BINDERY_ILLUSTRATIONS_REQUEST_REL)
				).takeIf { requestLink }
			)
		)
	}

	@Test
	fun readyBookHasStatusAndNoActions() {
		val info = manifest(status = "ready", state = "done").illustrationsInfo("42")
		assertEquals(BinderyIllustrationsStatus.Ready, info.status)
		assertEquals(BinderyIllustrationsRequestState.Done, info.requestState)
		assertNull(info.requestPath)
		assertNull(info.withdrawPath)
	}

	@Test
	fun advertisedLinkOffersTheRequest() {
		val info = manifest(status = "partial", requestLink = true).illustrationsInfo("42")
		assertEquals(BinderyIllustrationsStatus.Partial, info.status)
		assertEquals("/opds/books/42/illustrations/request", info.requestPath)
		assertNull(info.withdrawPath)
	}

	@Test
	fun withdrawOnlyWhileRequested() {
		val requested = manifest(state = "requested").illustrationsInfo("42")
		assertNull(requested.status)
		assertEquals(BinderyIllustrationsRequestState.Requested, requested.requestState)
		assertEquals("/opds/books/42/illustrations/request", requested.withdrawPath)
		val inProgress = manifest(state = "in_progress").illustrationsInfo("42")
		assertEquals(BinderyIllustrationsRequestState.InProgress, inProgress.requestState)
		assertNull(inProgress.withdrawPath)
	}

	@Test
	fun nothingReportedIsEmpty() {
		assertTrue(manifest().illustrationsInfo("42").isEmpty)
		assertTrue(manifest(status = "bogus", state = "bogus").illustrationsInfo("42").isEmpty)
	}

	@Test
	fun illustratedFeedIsTheReadyEbookFeedWithAllItsPages() = runTest {
		val hub = BinderyHubState(root = BinderyCatalog(title = ""), rows = emptyList())
		val fetched = mutableListOf<String>()
		val loaded = hub.withIllustratedCatalog(languageFilter = null) { path ->
			fetched += path
			if (path == BinderyIllustratedEbooksPath) {
				BinderyCatalog(
					title = "Ebooks",
					links = listOf(BinderyLink(href = "/p2", rel = listOf("next"))),
					publications = listOf(BinderyPublication(id = "a", title = "a"))
				)
			} else {
				BinderyCatalog(title = "Ebooks", publications = listOf(BinderyPublication(id = "b", title = "b")))
			}
		}
		assertEquals(listOf("/opds/formats/ebook?illustrations=ready", "/p2"), fetched)
		assertEquals(listOf("a", "b"), loaded.illustrated?.publications?.map { it.id })
		// A failed or older Bindery leaves the hub as it was.
		assertEquals(hub, hub.withIllustratedCatalog(languageFilter = null) { null })
	}

	@Test
	fun languageFilterKeepsTheIllustrationsFilter() {
		val path = binderyIllustratedCatalogPath("eng")
		assertTrue(path.startsWith("/opds/formats/ebook?illustrations=ready&"), path)
		assertTrue("languages=" in path, path)
	}
}
