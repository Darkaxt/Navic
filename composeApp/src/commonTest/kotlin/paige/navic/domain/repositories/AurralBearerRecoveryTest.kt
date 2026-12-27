package paige.navic.domain.repositories

import com.russhwolf.settings.MapSettings
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import paige.navic.data.remote.NetworkClientFactory
import paige.navic.data.remote.aurral.KtorAurralApiClient
import paige.navic.domain.manager.PreferenceManager
import kotlin.test.Test
import kotlin.test.assertEquals

class AurralBearerRecoveryTest {
	@Test
	fun rejectedCachedBearerLogsInOnceAndNeverRetriesTheRetry() = runTest {
		for (newTokenAccepted in listOf(true, false)) {
			val base = "https://aurral.example"
			val preferences = PreferenceManager(MapSettings()).apply {
				aurralEnabled = true
				aurralBaseUrl = base
				aurralUsername = "fixture-user"
				aurralPassword = "fixture-password"
			}
			val usedTokens = mutableListOf<String?>()
			var loginCount = 0
			val engine = MockEngine { request ->
				when (request.url.encodedPath) {
					"/api/auth/login" -> {
						loginCount++
						respond("""{"token":"fixture-$loginCount"}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
					}
					"/api/health" -> {
						val bearer = request.headers[HttpHeaders.Authorization]
						usedTokens += bearer
						respond("{}", if (newTokenAccepted && bearer == "Bearer fixture-2") HttpStatusCode.OK else HttpStatusCode.Unauthorized)
					}
					else -> error("Unexpected route: ${request.url.encodedPath}")
				}
			}
			try {
				val client = KtorAurralApiClient(NetworkClientFactory { engine })
				val auth = AurralRepositoryAuth(preferences, client)
				client.testConnection(base, auth.apiRequestHeaders(base))
				assertEquals(listOf<String?>("Bearer fixture-1", "Bearer fixture-2"), usedTokens)
				assertEquals(2, loginCount)
				if (newTokenAccepted) {
					assertEquals("Bearer fixture-2", auth.apiRequestHeaders(base)[HttpHeaders.Authorization])
					assertEquals(2, loginCount)
				}
			} finally {
				engine.close()
			}
		}
	}
}
