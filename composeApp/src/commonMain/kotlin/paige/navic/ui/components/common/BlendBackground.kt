package paige.navic.ui.components.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import org.koin.compose.koinInject
import paige.navic.di.getStaticImageLoader
import paige.navic.domain.manager.PreferenceManager
import paige.navic.domain.manager.SessionManager
import paige.navic.domain.models.nowPlayingBackgroundBlurDp
import paige.navic.domain.models.nowPlayingBackgroundDimAlpha
import paige.navic.domain.models.resolveStaticArtwork
import paige.navic.util.core.toNetworkHeaders
import kotlin.time.TimeSource
import coil3.compose.LocalPlatformContext as LocalCoilPlatformContext

@Composable
fun BlendBackground(
	coverArtId: String?,
	imageUrl: String? = null,
	imageCacheKey: String? = null,
	imageRequestHeaders: Map<String, String> = emptyMap(),
	modifier: Modifier = Modifier,
	isPaused: Boolean = false,
	showBottomGradient: Boolean = false
) {
	var frameRotation by remember { mutableFloatStateOf(0f) }
	var topLeftRotation by remember { mutableFloatStateOf(0f) }
	var botRightRotation by remember { mutableFloatStateOf(0f) }

	val colorMatrix = remember {
		ColorMatrix().apply { setToSaturation(1.5f) }
	}

	val coilPlatformContext = LocalCoilPlatformContext.current

	val staticImageLoader = remember(coilPlatformContext) {
		getStaticImageLoader(coilPlatformContext)
	}

	val sessionManager = koinInject<SessionManager>()
	val preferenceManager = koinInject<PreferenceManager>()
	val blurDp = nowPlayingBackgroundBlurDp(preferenceManager.nowPlayingBackgroundBlurDp)
	val dimAlpha = nowPlayingBackgroundDimAlpha(preferenceManager.nowPlayingBackgroundDimPercent)
	val dimColor = if (MaterialTheme.colorScheme.background.luminance() > 0.5f) {
		Color.White
	} else {
		Color.Black
	}
	val serverRequestHeaders = preferenceManager.serverRequestHeadersMap()
	val staticArtwork = resolveStaticArtwork(
		serverCoverArtId = coverArtId,
		externalArtworkUrl = imageUrl,
		externalArtworkCacheKey = imageCacheKey,
		aurralEnabled = preferenceManager.aurralEnabled
	)
	val resolvedImageUrl = staticArtwork.imageUrl
	val visibleCoverArtId = staticArtwork.coverArtId
	val resolvedImageCacheKey = imageCacheKey ?: resolvedImageUrl ?: visibleCoverArtId
	val model = remember(visibleCoverArtId, resolvedImageUrl, resolvedImageCacheKey, imageRequestHeaders, serverRequestHeaders) {
		val usesServerCoverArt = resolvedImageUrl == null && visibleCoverArtId != null
		val requestHeaders = if (usesServerCoverArt) serverRequestHeaders else imageRequestHeaders
		ImageRequest.Builder(coilPlatformContext)
			.data(resolvedImageUrl ?: visibleCoverArtId?.let { sessionManager.getCoverArtUrl(it) })
			.memoryCacheKey(resolvedImageCacheKey?.let { "${it}_static" })
			.diskCacheKey(resolvedImageCacheKey)
			.diskCachePolicy(CachePolicy.ENABLED)
			.memoryCachePolicy(CachePolicy.ENABLED)
			.apply {
				if (requestHeaders.isNotEmpty()) {
					httpHeaders(requestHeaders.toNetworkHeaders())
				}
			}
			.build()
	}

	LaunchedEffect(isPaused) {
		if (!isPaused) {
			val timeSource = TimeSource.Monotonic
			var lastFrameMark = timeSource.markNow()

			while (true) {
				withFrameNanos { _ ->
					val now = timeSource.markNow()
					val elapsed = now - lastFrameMark
					val elapsedMillis =
						elapsed.toDouble(kotlin.time.DurationUnit.MILLISECONDS).toFloat()
					lastFrameMark = now

					frameRotation -= (360f / 24000f) * elapsedMillis
					topLeftRotation += (360f / 12000f) * elapsedMillis
					botRightRotation += (360f / 20000f) * elapsedMillis
				}
			}
		}
	}

	Box(
		modifier = modifier
			.fillMaxSize()
			.background(MaterialTheme.colorScheme.background)
			.blur(blurDp.dp)
	) {
		AsyncImage(
			model = model,
			imageLoader = staticImageLoader,
			contentDescription = null,
			contentScale = ContentScale.Crop,
			colorFilter = ColorFilter.colorMatrix(colorMatrix),
			modifier = Modifier.fillMaxSize()
		)
		Box(
			modifier = Modifier
				.fillMaxSize()
				.graphicsLayer { rotationZ = frameRotation }
		) {
			Box(
				modifier = Modifier
					.fillMaxWidth(0.5f)
					.fillMaxHeight(0.5f)
					.align(Alignment.TopStart)
			) {
				AsyncImage(
					model = model,
					imageLoader = staticImageLoader,
					contentDescription = null,
					contentScale = ContentScale.Crop,
					alignment = Alignment.TopStart,
					colorFilter = ColorFilter.colorMatrix(colorMatrix),
					modifier = Modifier
						.fillMaxSize()
						.graphicsLayer { rotationZ = topLeftRotation }
				)
			}
			Box(
				modifier = Modifier
					.fillMaxWidth(0.5f)
					.fillMaxHeight(0.5f)
					.align(Alignment.BottomEnd)
			) {
				AsyncImage(
					model = model,
					imageLoader = staticImageLoader,
					contentDescription = null,
					contentScale = ContentScale.Crop,
					alignment = Alignment.BottomEnd,
					colorFilter = ColorFilter.colorMatrix(colorMatrix),
					modifier = Modifier
						.fillMaxSize()
						.graphicsLayer { rotationZ = botRightRotation }
				)
			}
		}
		Spacer(
			modifier = Modifier
				.fillMaxSize()
				.drawWithContent {
					drawContent()
					drawRect(color = dimColor.copy(alpha = dimAlpha))
				}
		)
		if (showBottomGradient) {
			Spacer(
				modifier = Modifier
					.fillMaxSize()
					.background(
						Brush.verticalGradient(
							0f to Color.Transparent,
							0.52f to Color.Transparent,
							1f to MaterialTheme.colorScheme.background.copy(alpha = 0.82f)
						)
					)
			)
		}
	}
}
