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

	private fun num(value: Double) = BinderyPropertyValue.NumberValue(value, value.toString())

	private fun progressManifest(state: String, stage: String?, progress: Double?, plates: Int?, living: Int?) =
		BinderyManifest(
			id = "42",
			title = "Book",
			propertyValues = BinderyPropertyBag(
				mapOf(
					"illustrations" to BinderyPropertyValue.ObjectValue(
						buildMap {
							plates?.let { put("plates", num(it.toDouble())) }
							living?.let { put("living", num(it.toDouble())) }
							put(
								"request",
								BinderyPropertyValue.ObjectValue(
									buildMap {
										put("state", BinderyPropertyValue.StringValue(state))
										stage?.let { put("stage", BinderyPropertyValue.StringValue(it)) }
										progress?.let { put("progress", num(it)) }
									}
								)
							)
						}
					)
				)
			)
		)

	@Test
	fun platesStageShowsItsPercentOnTheIllustrationsLine() {
		val info = progressManifest("in_progress", "plates", 0.4, plates = null, living = null).illustrationsInfo("42")
		assertEquals(BinderyArtworkStatus(BinderyArtworkState.Generating, progress = 0.4), info.platesStatus())
		assertEquals(BinderyArtworkStatus(BinderyArtworkState.Requested), info.clipsStatus())
	}

	@Test
	fun clipStageShowsItsPercentOnTheClipsLine() {
		val info = progressManifest("in_progress", "clips", 0.25, plates = 24, living = 6).illustrationsInfo("42")
		assertEquals(BinderyArtworkStatus(BinderyArtworkState.Generated, total = 24), info.platesStatus())
		assertEquals(BinderyArtworkStatus(BinderyArtworkState.Generating, progress = 0.25), info.clipsStatus())
	}

	@Test
	fun readyEditionCountsItsClips() {
		val info = manifest(status = "ready", state = "done").illustrationsInfo("42")
			.copy(plates = 24, livingPlates = 20)
		assertEquals(BinderyArtworkStatus(BinderyArtworkState.Generated, total = 24), info.platesStatus())
		assertEquals(BinderyArtworkStatus(BinderyArtworkState.Partial, done = 20, total = 24), info.clipsStatus())
		assertEquals(BinderyArtworkState.None, BinderyIllustrationsInfo().clipsStatus().state)
		assertEquals(BinderyArtworkState.None, BinderyIllustrationsInfo().platesStatus().state)
	}

	@Test
	fun coverStateFollowsTheSidecarThenTheRequest() {
		assertEquals(BinderyArtworkState.Generated, binderyCoverStatus("ready", "requested").state)
		assertEquals(BinderyArtworkState.Generating, binderyCoverStatus("running", null).state)
		assertEquals(BinderyArtworkState.Requested, binderyCoverStatus("pending", null).state)
		assertEquals(BinderyArtworkState.Requested, binderyCoverStatus(null, "requested").state)
		assertEquals(BinderyArtworkState.Failed, binderyCoverStatus("failed", null).state)
		assertEquals(BinderyArtworkState.None, binderyCoverStatus(null, null).state)
	}
}
