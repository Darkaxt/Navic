package paige.navic.shared

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource

/**
 * Adds the user's private server headers only to requests for the configured music server. Radio
 * stations and other addresses share the player's HTTP source and must not receive them.
 */
@OptIn(UnstableApi::class)
internal class ServerScopedHttpDataSourceFactory(
	private val serverUrl: () -> String,
	private val serverHeaders: Map<String, String>,
	private val upstreamFactory: HttpDataSource.Factory = DefaultHttpDataSource.Factory()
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

internal fun isSameHttpOrigin(first: Uri, second: Uri): Boolean =
	first.host != null &&
		first.host.equals(second.host, ignoreCase = true) &&
		first.scheme.equals(second.scheme, ignoreCase = true) &&
		first.effectivePort() == second.effectivePort()

private fun Uri.effectivePort(): Int =
	if (port != -1) port else if (scheme.equals("https", ignoreCase = true)) 443 else 80
