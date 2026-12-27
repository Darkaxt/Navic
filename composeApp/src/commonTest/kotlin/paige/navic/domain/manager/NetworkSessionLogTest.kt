package paige.navic.domain.manager

import com.russhwolf.settings.MapSettings
import dev.zt64.subsonic.client.SubsonicAuth
import dev.zt64.subsonic.client.SubsonicClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.test.runTest
import paige.navic.util.core.AppLogLevel
import paige.navic.util.core.LoggerEvent
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NetworkSessionLogTest {
	@Test
	fun theSdkTimeoutKeepsItsOperationButNoCredentialsReachCopiedOrStoredLogs() = runTest {
		val preferences = PreferenceManager(MapSettings()).apply { issueLoggingEnabled = true }
		val logs = AppLogManager(preferences)
		val markers = mutableListOf<String>()
		val engine = MockEngine { request ->
			markers += listOf("u", "t", "s").map { requireNotNull(request.url.parameters[it]) }
			throw HttpRequestTimeoutException(request.url.toString(), 10)
		}
		try {
			SubsonicClient.Companion(
				baseUrl = "https://music.example",
				auth = SubsonicAuth.Token(username = "fixture-listener", password = "fixture-password"),
				client = "Navic",
				engine = engine
			).use { client ->
				val error = assertFailsWith<HttpRequestTimeoutException> { client.star("fixture-track") }
				assertTrue(markers.size == 3 && markers.all { it in error.message.orEmpty() })
				logs.record(LoggerEvent(AppLogLevel.Error, "SyncManager", "Failed STAR", error))
			}
			val copied = AppLogManager(preferences).exportText()
			assertTrue("Failed STAR" in copied && "timeout" in copied.lowercase())
			for (marker in markers) {
				assertFalse(marker in copied)
				assertFalse(marker in preferences.issueLogJson)
			}
		} finally {
			engine.close()
		}
	}
}
