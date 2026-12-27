package paige.navic.di

import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.crossfade
import coil3.serviceLoaderEnabled
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.api.SendingRequest
import io.ktor.client.plugins.api.createClientPlugin
import okio.FileSystem
import org.koin.mp.KoinPlatform
import paige.navic.data.remote.NetworkClientFactory
import paige.navic.data.remote.bindery.binderyRequestHeadersForUrl
import paige.navic.domain.manager.PreferenceManager
import paige.navic.domain.manager.SessionManager
import paige.navic.domain.models.DefaultImageCacheSizeMb
import paige.navic.domain.models.cacheSizeMbToBytes
import coil3.PlatformContext as CoilPlatformContext

private var sharedMemoryCache: MemoryCache? = null
private var sharedDiskCache: DiskCache? = null
private const val SHARED_IMAGE_MEMORY_CACHE_PERCENT = 0.08
private const val IMAGE_API_KEY = "X-Api-Key"

internal fun HttpClientConfig<*>.scopeArtworkApiKeys(
	binderyApiKeyScope: () -> Pair<String, String>?,
	musicApiKeyScope: () -> Pair<String, String>? = { null }
) {
	install(createClientPlugin("ArtworkApiKeyScope") {
		// SendingRequest also runs for redirects, after the next destination is known.
		on(SendingRequest) { request, _ ->
			val key = request.headers[IMAGE_API_KEY] ?: return@on
			val url = request.url.buildString()
			val headers = mapOf(IMAGE_API_KEY to key)
			fun matches(scope: Pair<String, String>?) = scope != null && scope.second == key &&
				binderyRequestHeadersForUrl(scope.first, url, headers).isNotEmpty()
			if (!matches(binderyApiKeyScope()) && !matches(musicApiKeyScope())) {
				request.headers.remove(IMAGE_API_KEY)
			}
		}
	})
}

private fun artworkNetworkClient(): HttpClient = NetworkClientFactory().create {
	scopeArtworkApiKeys(
		binderyApiKeyScope = {
			KoinPlatform.getKoinOrNull()?.getOrNull<PreferenceManager>()?.let {
				it.binderyOpdsBaseUrl to it.binderyApiKey.trim()
			}
		},
		musicApiKeyScope = {
			val koin = KoinPlatform.getKoinOrNull()
			val key = koin?.getOrNull<PreferenceManager>()?.customHeadersMap()
				?.entries?.firstOrNull { it.key.equals(IMAGE_API_KEY, ignoreCase = true) }?.value
			val base = koin?.getOrNull<SessionManager>()?.serverUrl()
			if (base != null && key != null) base to key else null
		}
	)
}

private fun getMemoryCache(context: CoilPlatformContext): MemoryCache {
	return sharedMemoryCache ?: MemoryCache.Builder()
		.maxSizePercent(context, SHARED_IMAGE_MEMORY_CACHE_PERCENT)
		.build().also { sharedMemoryCache = it }
}

private fun getDiskCache(): DiskCache {
	return sharedDiskCache ?: DiskCache.Builder()
		.directory(FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "image_cache")
		.maxSizeBytes(configuredImageDiskCacheMaxBytes())
		.build().also { sharedDiskCache = it }
}

fun initializeSingletonImageLoader(context: CoilPlatformContext): ImageLoader {
	return ImageLoader.Builder(context)
		.components {
			add(KtorNetworkFetcherFactory(httpClient = ::artworkNetworkClient))
		}
		.memoryCache { getMemoryCache(context) }
		.diskCache { getDiskCache() }
		.crossfade(true)
		.build()
}

// #92 item 12: callers used to build a loader per composition entry, each creating its own Ktor
// client through KtorNetworkFetcherFactory that was never closed. One process-wide static loader
// shares the client; Coil keeps only the application context, so no activity is retained.
private var sharedStaticImageLoader: ImageLoader? = null

fun getStaticImageLoader(context: CoilPlatformContext): ImageLoader {
	return sharedStaticImageLoader ?: buildStaticImageLoader(context).also { sharedStaticImageLoader = it }
}

private fun buildStaticImageLoader(context: CoilPlatformContext): ImageLoader {
	return ImageLoader.Builder(context)
		.serviceLoaderEnabled(false)
		.components {
			add(KtorNetworkFetcherFactory(httpClient = ::artworkNetworkClient))
		}
		.memoryCache { getMemoryCache(context) }
		.diskCache { getDiskCache() }
		.crossfade(true)
		.build()
}

/** Coil fixes the disk cache size at construction, so a changed limit applies after an app restart. */
private fun configuredImageDiskCacheMaxBytes(): Long = cacheSizeMbToBytes(
	KoinPlatform.getKoinOrNull()?.getOrNull<PreferenceManager>()?.imageCacheSizeMb
		?: DefaultImageCacheSizeMb
)
