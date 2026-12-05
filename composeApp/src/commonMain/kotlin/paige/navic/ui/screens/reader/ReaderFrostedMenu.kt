package paige.navic.ui.screens.reader

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/**
 * The page as it is on screen, already blurred, for the Frosted menu: [image] covers the page
 * view's rectangle in window pixels.
 */
internal class ReaderPageBackdropImage(
	val image: ImageBitmap,
	val leftInWindow: Float,
	val topInWindow: Float,
	val width: Float,
	val height: Float
)

/**
 * Set by the page view while it is on screen. The bars ask it once each time the menu opens:
 * the page cannot change under an open menu, and a turn closes it.
 */
internal object ReaderPageBackdropSource {
	var capture: (((ReaderPageBackdropImage?) -> Unit) -> Unit)? = null
}

/** The glass-menu lab's agreed Frosted values (the blur itself is applied by the capture). */
internal object ReaderFrostedMenuLook {
	const val TintAlpha = 0.45f
	const val Saturation = 1.2f
	const val EdgeHighlightAlpha = 0.4f
	const val ShadowAlpha = 0.2f
	/** The page blur's standard deviation in device px (36 px at tablet scale). */
	const val BlurPx = 36
}

internal enum class ReaderFrostedBarEdge { Bottom, Top }

private val saturationFilter = ColorFilter.colorMatrix(
	ColorMatrix().apply { setToSaturation(ReaderFrostedMenuLook.Saturation) }
)

/**
 * A reader bar's background: the blurred page behind it under the Frosted tint, a light line on
 * its [edge] facing the page and a soft shadow beyond it. Without a [backdrop] it is the solid
 * [fallback] colour of the plain menu.
 */
@Composable
internal fun Modifier.readerMenuBarBackground(
	backdrop: ReaderPageBackdropImage?,
	tint: Color,
	fallback: Color,
	edge: ReaderFrostedBarEdge
): Modifier {
	if (backdrop == null) return background(fallback)
	var origin by remember { mutableStateOf(Offset.Zero) }
	return this
		.onGloballyPositioned { origin = it.positionInWindow() }
		.drawBehind {
			val shadow = 8.dp.toPx()
			val shadowTop = if (edge == ReaderFrostedBarEdge.Bottom) size.height else -shadow
			drawRect(
				brush = Brush.verticalGradient(
					colors = if (edge == ReaderFrostedBarEdge.Bottom) {
						listOf(Color.Black.copy(alpha = ReaderFrostedMenuLook.ShadowAlpha), Color.Transparent)
					} else {
						listOf(Color.Transparent, Color.Black.copy(alpha = ReaderFrostedMenuLook.ShadowAlpha))
					},
					startY = shadowTop,
					endY = shadowTop + shadow
				),
				topLeft = Offset(0f, shadowTop),
				size = Size(size.width, shadow)
			)
			clipRect {
				drawImage(
					image = backdrop.image,
					srcOffset = IntOffset.Zero,
					srcSize = IntSize(backdrop.image.width, backdrop.image.height),
					dstOffset = IntOffset(
						(backdrop.leftInWindow - origin.x).toInt(),
						(backdrop.topInWindow - origin.y).toInt()
					),
					dstSize = IntSize(backdrop.width.toInt(), backdrop.height.toInt()),
					colorFilter = saturationFilter,
					filterQuality = FilterQuality.Low
				)
				drawRect(tint.copy(alpha = ReaderFrostedMenuLook.TintAlpha))
				val line = 1.dp.toPx()
				drawRect(
					color = Color.White.copy(alpha = ReaderFrostedMenuLook.EdgeHighlightAlpha),
					topLeft = Offset(0f, if (edge == ReaderFrostedBarEdge.Bottom) size.height - line else 0f),
					size = Size(size.width, line)
				)
			}
		}
}
