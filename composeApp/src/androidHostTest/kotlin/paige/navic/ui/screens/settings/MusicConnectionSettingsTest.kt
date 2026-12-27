package paige.navic.ui.screens.settings

import com.russhwolf.settings.MapSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Test
import paige.navic.domain.manager.PreferenceManager
import paige.navic.domain.repositories.LastFmApiClient
import paige.navic.domain.repositories.LastFmConnectionResult
import paige.navic.domain.repositories.LastFmRepository
import paige.navic.domain.repositories.LastFmServiceProbe
import paige.navic.ui.screens.settings.viewmodels.SettingsLastFmViewModel
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MusicConnectionSettingsTest {
	@Test
	fun thePreviousKeyCannotPublishWhileTheNewKeyIsBeingTested() = runTest {
		Dispatchers.setMain(StandardTestDispatcher(testScheduler))
		val oldResponse = CompletableDeferred<LastFmServiceProbe>()
		val newResponse = CompletableDeferred<LastFmServiceProbe>()
		try {
			val keys = mutableListOf<String>()
			val api = object : LastFmApiClient {
				override suspend fun probeService(apiKey: String): LastFmServiceProbe {
					keys += apiKey
					// Simulate an old probe that returns even after cancellation.
					return if (apiKey == "first-key") withContext(NonCancellable) { oldResponse.await() }
					else newResponse.await()
				}

				override suspend fun fetchArtistTopTracks(
					apiKey: String, artistName: String?, artistMbid: String?, limit: Int
				) = error("The settings screen should only probe the connection")
			}
			val preferences = PreferenceManager(MapSettings()).apply { lastFmApiKey = "first-key" }
			val viewModel = SettingsLastFmViewModel(LastFmRepository(preferences, api))
			viewModel.testConnection()
			runCurrent()
			preferences.lastFmApiKey = "second-key"
			viewModel.clearConnectionResult()
			viewModel.testConnection()
			runCurrent()
			assertEquals(listOf("first-key", "second-key"), keys)

			oldResponse.complete(LastFmServiceProbe(1))
			runCurrent()
			assertNull(viewModel.connectionResult.value)
			assertTrue(viewModel.isTestingConnection.value)

			newResponse.complete(LastFmServiceProbe(2))
			runCurrent()
			assertEquals(LastFmConnectionResult.Connected(2), viewModel.connectionResult.value)
		} finally {
			oldResponse.cancel()
			newResponse.cancel()
			runCurrent()
			Dispatchers.resetMain()
		}
	}
}
