package paige.navic.data.remote

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import paige.navic.di.scopeArtworkApiKeys
import kotlin.test.Test
import kotlin.test.assertEquals

class ArtworkSessionSecurityTest {
	@Test
	fun artworkUsesTheKeyOnlyOnItsOwnOriginIncludingAfterRedirect() = runTest {
		val requests = mutableListOf<Pair<String, String?>>()
		val engine = MockEngine { request ->
			requests += request.url.host to request.headers["X-Api-Key"]
			if (request.url.host == "catalog.example") {
				respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://images.example/cover"))
			} else {
				respond("artwork")
			}
		}
		HttpClient(engine) {
			scopeArtworkApiKeys(
				binderyApiKeyScope = { "https://catalog.example/opds" to "fixture-catalog-key" },
				musicApiKeyScope = { "https://music.example" to "fixture-music-key" }
			)
		}.use { client ->
			client.get("https://images.example/direct") { header("X-Api-Key", "fixture-catalog-key") }
			client.get("https://catalog.example/cover") { header("X-Api-Key", "fixture-catalog-key") }
			client.get("https://music.example/cover") { header("X-Api-Key", "fixture-music-key") }
		}
		assertEquals(
			listOf("images.example" to null, "catalog.example" to "fixture-catalog-key",
				"images.example" to null, "music.example" to "fixture-music-key"),
			requests
		)
	}
}
