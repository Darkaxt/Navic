package paige.navic.ui.screens.nowPlaying.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import org.koin.compose.koinInject
import paige.navic.domain.manager.PreferenceManager
import paige.navic.domain.models.DomainSong
import paige.navic.domain.models.NowPlayingDiscContentScale
import paige.navic.domain.models.NowPlayingDiscFitMode
import paige.navic.domain.models.NowPlayingArtworkRequestIdentity
import paige.navic.domain.models.NowPlayingArtworkRevealDurationMs
import paige.navic.domain.models.nowPlayingDiscContentScale
import paige.navic.domain.models.nowPlayingDiscFitMode
import paige.navic.domain.models.nowPlayingFallbackLabelStyle
import paige.navic.domain.models.nowPlayingArtworkPaddingDp
import paige.navic.domain.models.nowPlayingArtworkRotationDegreesForElapsedMillis
import paige.navic.domain.models.nowPlayingArtworkShapeForPlayback
import paige.navic.domain.models.nowPlayingVinylOverlayRotationDegrees
import paige.navic.domain.models.isNowPlayingVinylArtworkReady
import paige.navic.domain.models.shouldRotateNowPlayingArtwork
import paige.navic.domain.models.shouldShowNowPlayingVinylOverlay
import paige.navic.domain.models.shouldUseNowPlayingVinylPresentation
import paige.navic.domain.repositories.MusicBrainzArtworkRepository
import paige.navic.icons.Icons
import paige.navic.icons.filled.Note
import paige.navic.icons.outlined.Radio
import paige.navic.shared.MediaPlayerViewModel
import paige.navic.ui.components.common.CoverArt
import paige.navic.ui.components.common.CoverArtEdgeCompression
import paige.navic.ui.components.common.CoverArtNormalization
import paige.navic.ui.components.common.GeneratedArtworkVariant
import paige.navic.ui.components.common.generatedArtworkSpec
import paige.navic.ui.components.common.rememberPlaybackArtworkUiState
import paige.navic.ui.components.common.VinylRecordOverlay

@Composable
fun NowPlayingArtwork(
	modifier: Modifier = Modifier,
	isLandscape: Boolean,
	isWideLandscape: Boolean = false,
	song: DomainSong,
	onClick: (() -> Unit)? = null
) {
	val preferenceManager = koinInject<PreferenceManager>()
	val player = koinInject<MediaPlayerViewModel>()
	val musicBrainzArtworkRepository = koinInject<MusicBrainzArtworkRepository>()
	val playerState by player.uiState.collectAsState()
	val musicBrainzArtworkBySongId by musicBrainzArtworkRepository.artworkBySongId.collectAsState()
	val serverCoverLoadFailedSongIds by musicBrainzArtworkRepository.serverCoverLoadFailedSongIds.collectAsState()
	val musicBrainzArtwork = musicBrainzArtworkBySongId[song.id]
	val serverCoverLoadFailed = song.id in serverCoverLoadFailedSongIds
	val playbackArtwork = rememberPlaybackArtworkUiState(
		song = song,
		musicBrainzArtworkUrl = musicBrainzArtwork?.imageUrl,
		musicBrainzArtworkCacheKey = musicBrainzArtwork?.sourceMbid?.let { "musicbrainz:$it" },
		serverCoverLoadFailed = serverCoverLoadFailed
	)
	val generatedArtwork = generatedArtworkSpec(
		kindLabel = "Track",
		primaryLabel = song.title,
		seed = song.id,
		variant = GeneratedArtworkVariant.NowPlayingDisc
	)
	val hasArtwork = playbackArtwork.hasArtwork
	val hasGeneratedArtwork = true
	val artworkRequestIdentity = remember(
		song.id,
		playbackArtwork.coverArtId,
		playbackArtwork.imageUrl,
		playbackArtwork.imageCacheKey
	) {
		NowPlayingArtworkRequestIdentity(
			songId = song.id,
			coverArtId = playbackArtwork.coverArtId,
			imageUrl = playbackArtwork.imageUrl,
			imageCacheKey = playbackArtwork.imageCacheKey
		)
	}
	var resolvedVinylArtworkRequest by remember {
		mutableStateOf<NowPlayingArtworkRequestIdentity?>(null)
	}
	val isVinylArtworkReady = isNowPlayingVinylArtworkReady(
		hasCoverArt = hasArtwork,
		hasGeneratedArtwork = hasGeneratedArtwork,
		requestedArtwork = artworkRequestIdentity,
		resolvedArtwork = resolvedVinylArtworkRequest
	)
	val vinylHasCoverArt = hasArtwork && isVinylArtworkReady
	val vinylHasGeneratedArtwork = !hasArtwork && hasGeneratedArtwork
	val artworkSurfaceAlpha = remember(artworkRequestIdentity) { Animatable(0f) }
	LaunchedEffect(artworkRequestIdentity, isVinylArtworkReady) {
		if (!isVinylArtworkReady) {
			artworkSurfaceAlpha.snapTo(0f)
			return@LaunchedEffect
		}
		artworkSurfaceAlpha.animateTo(
			targetValue = 1f,
			animationSpec = tween(durationMillis = NowPlayingArtworkRevealDurationMs)
		)
	}

	val isRadio = song.id.startsWith("radio_")
	val isActiveArtwork = playerState.currentSong?.id == song.id
	val isRotatingArtwork = shouldRotateNowPlayingArtwork(
		enabled = preferenceManager.nowPlayingRotatingArtwork,
		isPaused = playerState.isPaused,
		isActiveArtwork = isActiveArtwork,
		hasCoverArt = vinylHasCoverArt,
		hasGeneratedArtwork = vinylHasGeneratedArtwork
	)
	val isVinylPresentation = shouldUseNowPlayingVinylPresentation(
		isWideLandscape = isWideLandscape,
		isRotatingArtwork = isRotatingArtwork,
		hasCoverArt = vinylHasCoverArt,
		hasGeneratedArtwork = vinylHasGeneratedArtwork
	)
	// Read only in the draw phase (graphicsLayer below), so the spin doesn't recompose every frame.
	val rotationDegrees = rememberNowPlayingArtworkRotationDegrees(
		enabled = isRotatingArtwork
	)
	val artworkShape = nowPlayingArtworkShapeForPlayback(
		configuredShape = preferenceManager.coverArtShape,
		isRotating = isVinylPresentation
	)
	var resolvedImageSize by remember(
		song.id,
		playbackArtwork.coverArtId,
		playbackArtwork.imageUrl,
		playbackArtwork.imageCacheKey
	) {
		mutableStateOf<Pair<Int, Int>?>(null)
	}
	val discFitMode = nowPlayingDiscFitMode(
		isWideLandscape = isWideLandscape,
		isVinylArtwork = isVinylPresentation,
		hasRealArtwork = vinylHasCoverArt
	)
	val coverArtContentScale = when (
		nowPlayingDiscContentScale(
			fitMode = discFitMode,
			imageWidth = resolvedImageSize?.first,
			imageHeight = resolvedImageSize?.second
		)
	) {
		NowPlayingDiscContentScale.Crop -> ContentScale.Crop
		NowPlayingDiscContentScale.Fit -> ContentScale.Fit
	}
	val edgeCompression = if (discFitMode == NowPlayingDiscFitMode.SoftEdgeCompress) {
		CoverArtEdgeCompression.Soft
	} else {
		CoverArtEdgeCompression.None
	}

	val padding by animateDpAsState(
		targetValue = nowPlayingArtworkPaddingDp(
			size = preferenceManager.nowPlayingArtworkSize,
			isPausedOrInactive = playerState.isPaused || !isActiveArtwork,
			shrinkWhenPausedOrInactive = preferenceManager.shrinkNowPlayingArtworkOnPause
		).dp
	)
	val artworkModifier = Modifier
		.aspectRatio(1f)
		.then(if (isLandscape) Modifier.fillMaxHeight() else Modifier.fillMaxSize())
		.padding(padding)
	val discModifier = artworkModifier
		.alpha(if (isVinylArtworkReady) artworkSurfaceAlpha.value else 0f)
		.then(
			if (!isRotatingArtwork) Modifier else Modifier.graphicsLayer {
				rotationZ = nowPlayingVinylOverlayRotationDegrees(
					isRotatingArtwork = true,
					artworkRotationDegrees = rotationDegrees.floatValue
				)
			}
		)
	Box(
		contentAlignment = Alignment.Center,
		modifier = modifier.then(
			if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)
		)
	) {
		Box(modifier = discModifier) {
			CoverArt(
				coverArtId = playbackArtwork.coverArtId,
				imageUrl = playbackArtwork.imageUrl,
				imageCacheKey = playbackArtwork.imageCacheKey,
				imageRequestHeaders = playbackArtwork.imageRequestHeaders,
				contentDescription = song.title,
				generatedArtwork = generatedArtwork,
				fallbackLabelStyle = nowPlayingFallbackLabelStyle(isRotatingArtwork),
				onServerCoverLoadFailed = {
					musicBrainzArtworkRepository.reportServerCoverLoadFailed(song.id)
					musicBrainzArtworkRepository.prefetchArtworkForPlayingSong(song)
				},
				crossfadeMs = 0,
				useCachedLoadingPlaceholder = true,
				normalization = CoverArtNormalization.TrimWhitespace,
				contentScale = coverArtContentScale,
				edgeCompression = edgeCompression,
				onImageSizeResolved = { width, height ->
					resolvedImageSize = width to height
					resolvedVinylArtworkRequest = artworkRequestIdentity
				},
				modifier = Modifier.fillMaxSize(),
				shadowElevation = 8.dp,
				shape = artworkShape.shape
			)
			if (
				shouldShowNowPlayingVinylOverlay(
					isVinylPresentation = isVinylPresentation,
					hasCoverArt = vinylHasCoverArt,
					hasGeneratedArtwork = vinylHasGeneratedArtwork
				)
			) {
				VinylRecordOverlay(
					modifier = Modifier.fillMaxSize()
				)
			}
		}
		if (!hasArtwork && !hasGeneratedArtwork) {
			Icon(
				imageVector = if (isRadio) Icons.Outlined.Radio else Icons.Filled.Note,
				contentDescription = null,
				tint = MaterialTheme.colorScheme.onSurface.copy(alpha = .38f),
				modifier = Modifier.size(96.dp)
			)
		}
	}
}

@Composable
private fun rememberNowPlayingArtworkRotationDegrees(enabled: Boolean): MutableFloatState {
	val rotationDegrees = remember { mutableFloatStateOf(0f) }
	LaunchedEffect(enabled) {
		if (!enabled) {
			rotationDegrees.floatValue = 0f
			return@LaunchedEffect
		}

		val startFrameNanos = withFrameNanos { it }
		while (true) {
			withFrameNanos { frameNanos ->
				val elapsedMillis = ((frameNanos - startFrameNanos) / 1_000_000L).coerceAtLeast(0L)
				rotationDegrees.floatValue = nowPlayingArtworkRotationDegreesForElapsedMillis(elapsedMillis)
			}
		}
	}
	return rotationDegrees
}
