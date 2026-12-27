package paige.navic.shared

import android.net.Uri
import androidx.media3.datasource.DataSpec
import com.sun.net.httpserver.HttpServer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class ServerScopedHttpDataSourceTest {
	private val received = AtomicReference<String?>()

	private fun server() = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
		createContext("/") { exchange ->
			received.set(exchange.requestHeaders.getFirst("X-Private"))
			exchange.sendResponseHeaders(200, 1)
			exchange.responseBody.use { it.write(1) }
		}
		start()
	}

	@Test
	fun privateHeadersReachOnlyTheConfiguredServer() {
		val music = server()
		val radio = server()
		try {
			val factory = ServerScopedHttpDataSourceFactory(
				serverUrl = { "http://127.0.0.1:${music.address.port}/navidrome" },
				serverHeaders = mapOf("X-Private" to "secret")
			)
			fun open(port: Int) = factory.createDataSource().run {
				open(DataSpec(Uri.parse("http://127.0.0.1:$port/rest/stream?id=1")))
				close()
			}
			open(music.address.port)
			assertEquals("secret", received.get())
			open(radio.address.port)
			assertNull(received.get())
		} finally {
			music.stop(0)
			radio.stop(0)
		}
	}

	@Test
	fun aRedirectToAnotherServerLeavesThePrivateHeadersBehind() {
		val music = server()
		val other = server()
		try {
			music.createContext("/moved") { exchange ->
				exchange.responseHeaders.set("Location", "http://127.0.0.1:${other.address.port}/file")
				exchange.sendResponseHeaders(302, -1)
				exchange.close()
			}
			music.createContext("/inside") { exchange ->
				exchange.responseHeaders.set("Location", "/rest/stream")
				exchange.sendResponseHeaders(302, -1)
				exchange.close()
			}
			val base = "http://127.0.0.1:${music.address.port}"
			val factory = ServerScopedHttpDataSourceFactory({ base }, mapOf("X-Private" to "secret"))
			fun open(path: String) = factory.createDataSource().run {
				open(DataSpec(Uri.parse(base + path)))
				close()
			}
			open("/inside")
			assertEquals("secret", received.get())
			open("/moved")
			assertNull(received.get())
		} finally {
			music.stop(0)
			other.stop(0)
		}
	}

	@Test
	fun originIgnoresCaseAndDefaultPortButNotScheme() {
		val server = Uri.parse("https://Music.example/app")
		assertTrue(isSameHttpOrigin(Uri.parse("https://music.example:443/rest"), server))
		assertFalse(isSameHttpOrigin(Uri.parse("http://music.example/rest"), server))
		assertFalse(isSameHttpOrigin(Uri.parse("https://music.example.evil/rest"), server))
		assertFalse(isSameHttpOrigin(Uri.parse("file:///rest"), Uri.parse("")))
	}
}
