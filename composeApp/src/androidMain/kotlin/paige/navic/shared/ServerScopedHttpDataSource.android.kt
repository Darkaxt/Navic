package paige.navic.shared

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.util.concurrent.TimeUnit

/**
 * Adds the user's private server headers only to requests for the configured music server. Radio
 * stations and other addresses share the player's HTTP source and must not receive them.
 */
@OptIn(UnstableApi::class)
internal class ServerScopedHttpDataSourceFactory(
	private val serverUrl: () -> String,
	private val serverHeaders: Map<String, String>,
	private val upstreamFactory: HttpDataSource.Factory = playbackHttpDataSourceFactory()
) : HttpDataSource.Factory {
	override fun createDataSource(): HttpDataSource {
		val upstream = upstreamFactory.createDataSource()
		return object : HttpDataSource by upstream {
			override fun open(dataSpec: DataSpec): Long {
				val headers = if (isSameHttpOrigin(dataSpec.uri, Uri.parse(serverUrl()))) serverHeaders else emptyMap()
				return upstream.open(
					if (headers.isEmpty()) dataSpec
					else dataSpec.withRequestHeaders(headers + dataSpec.httpRequestHeaders)
				)
			}
		}
	}

	override fun setDefaultRequestProperties(
		defaultRequestProperties: Map<String, String>
	): HttpDataSource.Factory = apply { upstreamFactory.setDefaultRequestProperties(defaultRequestProperties) }
}

/** The HTTP source of every player: a redirect to another server does not take the request's private headers along. */
@OptIn(UnstableApi::class)
internal fun playbackHttpDataSourceFactory(): HttpDataSource.Factory = OkHttpDataSource.Factory(playbackHttpClient)

private val playbackHttpClient by lazy {
	OkHttpClient.Builder()
		.connectTimeout(8, TimeUnit.SECONDS)
		.readTimeout(8, TimeUnit.SECONDS)
		.followSslRedirects(false)
		.addNetworkInterceptor(RedirectHeaderFilter)
		.build()
}

private object RedirectHeaderFilter : Interceptor {
	private val harmless = setOf("accept", "accept-encoding", "icy-metadata", "range", "user-agent")

	override fun intercept(chain: Interceptor.Chain): Response {
		val asked = chain.call().request()
		val hop = chain.request()
		val sameServer = hop.url.scheme == asked.url.scheme &&
			hop.url.host == asked.url.host && hop.url.port == asked.url.port
		if (sameServer) return chain.proceed(hop)
		val filtered = hop.newBuilder()
		asked.headers.names().filterNot { it.lowercase() in harmless }.forEach(filtered::removeHeader)
		return chain.proceed(filtered.build())
	}
}

internal fun isSameHttpOrigin(first: Uri, second: Uri): Boolean =
	first.host != null &&
		first.host.equals(second.host, ignoreCase = true) &&
		first.scheme.equals(second.scheme, ignoreCase = true) &&
		first.effectivePort() == second.effectivePort()

private fun Uri.effectivePort(): Int =
	if (port != -1) port else if (scheme.equals("https", ignoreCase = true)) 443 else 80
