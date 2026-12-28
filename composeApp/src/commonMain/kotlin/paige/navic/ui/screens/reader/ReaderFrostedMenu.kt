package paige.navic.ui.screens.reader

import androidx.compose.foundation.background
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * The page as it is on screen, already blurred, for the Frosted menu: [image] covers the page
 * view's rectangle in screen pixels (the settings sheet is in its own window).
 */
internal class ReaderPageBackdropImage(
	val image: ImageBitmap,
	val leftOnScreen: Float,
	val topOnScreen: Float,
	val width: Float,
	val height: Float
)

/**
 * Set by the page view while it is on screen. The menu asks it each time it opens, and again
 * whenever the page changes under the open menu (a contents jump, the chapter buttons, the
 * slider): the page view counts those changes in [pageChanges] once each new page has settled.
 */
internal object ReaderPageBackdropSource {
	var capture: (((ReaderPageBackdropImage?) -> Unit) -> Unit)? = null

	/** The open menu's capture, shared with the settings sheet opened from it. */
	var current by mutableStateOf<ReaderPageBackdropImage?>(null)

	/** Bumped when a new page has settled on screen. */
	var pageChanges by mutableStateOf(0)
		private set

	fun pageChanged() {
		pageChanges++
	}
}

/**
 * The glass-menu lab's Frosted preset as the owner saw and approved it (sizes in device px, the
 * lab's tablet scale), straight from its CSS: every glass piece (top bar, page slider, chapter
 * buttons, bottom bar, settings sheet) is white at .45 over the page blurred 36 px and saturated
 * 1.2, with a white 2 px top rim at .4, a white 1 px bottom rim at .16 and a drop shadow 6 px down,
 * 24 px blur, black at .2. Text and the chapter-button glyphs are the lab's ink rgb(40,40,60); the
 * bar icons and slider thumb its blue rgb(70,80,150); the slider track the ink at .14 (soft grey).
 * The blur is applied by the capture.
 */
internal object ReaderFrostedMenuLook {
	val Tint = Color.White
	val Ink = Color(40, 40, 60)
	val Accent = Color(70, 80, 150)
	val SliderThumb = Color(70, 80, 150)
	val SliderTrack = Color(40, 40, 60).copy(alpha = 0.14f)
	const val TintAlpha = 0.45f
	const val Saturation = 1.2f
	const val BlurPx = 36
	const val EdgeHighlightAlpha = 0.4f
	const val TopEdgePx = 2f
	const val BottomEdgePx = 1f
	const val BottomEdgeShare = 0.4f
	const val ShadowAlpha = 0.2f
	const val ShadowOffsetPx = 6f
	const val ShadowBlurPx = 24f
}

/** The open menu's backdrop: null while the menu is solid (setting off, or no page copy). */
internal val LocalReaderMenuBackdrop = compositionLocalOf<ReaderPageBackdropImage?> { null }

private val saturationFilter = ColorFilter.colorMatrix(
	ColorMatrix().apply { setToSaturation(ReaderFrostedMenuLook.Saturation) }
)

/** Whether the open menu is frosted (controls then keep their own container fill transparent). */
@Composable
internal fun readerMenuIsFrosted(): Boolean = LocalReaderMenuBackdrop.current != null

/**
 * A menu piece's surface in [shape]: the lab's Frosted glass while the menu is frosted, else the
 * solid [fallback] colour of the plain menu.
 */
@Composable
internal fun Modifier.readerMenuGlass(shape: Shape, fallback: Color): Modifier {
	val backdrop = LocalReaderMenuBackdrop.current ?: return clip(shape).background(fallback)
	val density = LocalDensity.current
	val shadow = with(density) {
		Shadow(
			radius = ReaderFrostedMenuLook.ShadowBlurPx.toDp(),
			color = Color.Black,
			offset = DpOffset(0f.toDp(), ReaderFrostedMenuLook.ShadowOffsetPx.toDp()),
			alpha = ReaderFrostedMenuLook.ShadowAlpha
		)
	}
	var origin by remember { mutableStateOf(Offset.Zero) }
	return this
		.dropShadow(shape, shadow)
		.clip(shape)
		.onGloballyPositioned { origin = it.positionOnScreen() }
		.drawBehind {
			clipRect {
				drawImage(
					image = backdrop.image,
					srcOffset = IntOffset.Zero,
					srcSize = IntSize(backdrop.image.width, backdrop.image.height),
					dstOffset = IntOffset(
						(backdrop.leftOnScreen - origin.x).toInt(),
						(backdrop.topOnScreen - origin.y).toInt()
					),
					dstSize = IntSize(backdrop.width.toInt(), backdrop.height.toInt()),
					colorFilter = saturationFilter,
					filterQuality = FilterQuality.Low
				)
				drawRect(ReaderFrostedMenuLook.Tint.copy(alpha = ReaderFrostedMenuLook.TintAlpha))
				// The inset highlights follow the shape: its outline less itself moved 2 px down
				// (the top rim) and 1 px up (the fainter bottom rim).
				val outline = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawBehind)) }
				fun rim(dy: Float) = Path().apply {
					op(outline, Path().apply { addPath(outline, Offset(0f, dy)) }, PathOperation.Difference)
				}
				val edge = Color.White.copy(alpha = ReaderFrostedMenuLook.EdgeHighlightAlpha)
				drawPath(rim(ReaderFrostedMenuLook.TopEdgePx), edge)
				drawPath(
					rim(-ReaderFrostedMenuLook.BottomEdgePx),
					edge.copy(alpha = ReaderFrostedMenuLook.EdgeHighlightAlpha * ReaderFrostedMenuLook.BottomEdgeShare)
				)
			}
		}
}

/**
 * A sheet opened from the menu (settings, contents): the menu's glass and colours while the menu
 * is frosted. The page is copied again when the sheet opens, since a chapter jump may have changed
 * it under the open menu, and whenever it changes under the sheet: the filter tab hides the bars,
 * which then no longer ask. The old copy stays until the new one arrives.
 */
@Composable
internal fun ReaderFrostedMenuSheet(content: @Composable () -> Unit) {
	LaunchedEffect(ReaderPageBackdropSource.pageChanges) {
		if (ReaderPageBackdropSource.current == null) return@LaunchedEffect
		ReaderPageBackdropSource.capture?.invoke { captured ->
			if (captured != null) ReaderPageBackdropSource.current = captured
		}
	}
	CompositionLocalProvider(LocalReaderMenuBackdrop provides ReaderPageBackdropSource.current) {
		ReaderFrostedMenuTheme(content)
	}
}

/**
 * The dim behind a sheet opened from the menu. A frosted sheet is glass over the page like the
 * bars, with no dark scrim: over a scrim it showed the undimmed page and read as a plain card.
 */
@Composable
internal fun readerMenuSheetDimAmount(solidDim: Float): Float = if (readerMenuIsFrosted()) 0f else solidDim

/**
 * The lab's colours for everything drawn on the glass: text and the chapter buttons in its ink,
 * the bar icons and selected controls in its blue, and its slider. Unchanged while solid.
 */
@Composable
internal fun ReaderFrostedMenuTheme(content: @Composable () -> Unit) {
	if (!readerMenuIsFrosted()) {
		content()
		return
	}
	val look = ReaderFrostedMenuLook
	MaterialTheme(
		colorScheme = MaterialTheme.colorScheme.copy(
			onSurface = look.Ink,
			onSurfaceVariant = look.Ink,
			primary = look.Accent,
			// Selected chips and settings slider tracks: the lab's soft grey, not the theme's near-white.
			secondaryContainer = look.SliderTrack,
			onSecondaryContainer = look.Ink,
			surfaceContainerHigh = Color.Transparent
		),
		shapes = MaterialTheme.shapes,
		typography = MaterialTheme.typography
	) {
		CompositionLocalProvider(LocalContentColor provides look.Ink, content = content)
	}
}

/** The page slider: on glass, the lab's soft track the whole length (no tick marks) and its thumb. */
@Composable
internal fun readerMenuSliderColors(): SliderColors {
	if (!readerMenuIsFrosted()) return SliderDefaults.colors()
	val look = ReaderFrostedMenuLook
	return SliderDefaults.colors(
		thumbColor = look.SliderThumb,
		activeTrackColor = look.SliderTrack,
		inactiveTrackColor = look.SliderTrack,
		activeTickColor = Color.Transparent,
		inactiveTickColor = Color.Transparent
	)
}
