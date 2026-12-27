package paige.navic.ui.screens.bindery

import com.russhwolf.settings.MapSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import paige.navic.data.remote.bindery.BinderyApiClient
import paige.navic.domain.manager.PreferenceManager
import paige.navic.domain.repositories.BinderyCatalog
import paige.navic.domain.repositories.BinderyLink
import paige.navic.domain.repositories.BinderyRepository
import paige.navic.domain.repositories.FakeBinderyApiClient
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
@OptIn(ExperimentalCoroutinesApi::class)
class CatalogLibraryPaginationTest {
	@Test
	fun nextPageFailureKeepsTheLoadedCardsAndOffersRetryForTheSamePath() = runTest {
		val dispatcher = StandardTestDispatcher(testScheduler)
		Dispatchers.setMain(dispatcher)
		try {
			val firstPath = "/opds/test-catalog"
			val nextPath = "$firstPath?page=2"
			val requests = mutableListOf<String>()
			val api = object : BinderyApiClient by FakeBinderyApiClient() {
				override suspend fun fetchCatalog(
					baseUrl: String, requestHeaders: Map<String, String>, path: String
				): BinderyCatalog {
					requests += path
					return when (path) {
						firstPath -> BinderyCatalog(
							title = "Catalog",
							links = listOf(BinderyLink(nextPath, rel = listOf("next"))),
							navigation = listOf(BinderyLink("/first-card"))
						)
						nextPath -> {
							if (requests.size == 2) throw IllegalStateException("Temporary page failure")
							BinderyCatalog(title = "Catalog", navigation = listOf(BinderyLink("/second-card")))
						}
						else -> error("Unexpected catalog path: $path")
					}
				}
			}
			val preferences = PreferenceManager(MapSettings()).apply {
				binderyEnabled = true
				binderyOpdsBaseUrl = "https://bindery.invalid/opds"
				binderyApiKey = "test-key"
			}
			val viewModel = BinderyCatalogViewModel(firstPath, BinderyRepository(preferences, api), dispatcher)
			viewModel.refreshCatalog(fullRefresh = true)
			runCurrent()
			viewModel.loadNextPage()
			runCurrent()
			viewModel.clearError()
			runCurrent()
			assertEquals(BinderyNextPage.RETRY, viewModel.nextPage.value)
			assertEquals(listOf(firstPath, nextPath), requests)
			assertEquals(listOf("/first-card"), viewModel.catalogState.value.data?.navigation?.map { it.href })

			viewModel.loadNextPage()
			runCurrent()
			assertEquals(listOf(firstPath, nextPath, nextPath), requests)
			assertEquals(listOf("/first-card", "/second-card"), viewModel.catalogState.value.data?.navigation?.map { it.href })
			assertEquals(BinderyNextPage.NONE, viewModel.nextPage.value)
		} finally {
			Dispatchers.resetMain()
		}
	}
}
