package paige.navic.ui.screens.reader

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The Frosted backdrop is copied at this fraction of the page view's size, then blurred. */
internal const val ReaderPageBackdropDownscale = 8

/** Three box passes approximate a Gaussian; the radius that gives [sigma] (in the copy's px). */
internal fun readerBackdropBoxRadius(sigma: Float): Int =
	((sqrt(4f * sigma * sigma + 1f) - 1f) / 2f).roundToInt().coerceAtLeast(1)

/**
 * The page surface's current pixels (what is on screen under the menu), scaled down, blurred by
 * the Frosted look's [ReaderFrostedMenuLook.BlurPx], on the main thread. Null when the surface
 * shows nothing or cannot be copied: the bars then stay solid.
 */
internal fun readerCapturePageBackdrop(
	view: SurfaceView,
	onResult: (ReaderPageBackdropImage?) -> Unit
) {
	val width = view.width
	val height = view.height
	if (!view.isShown || width <= 0 || height <= 0 || !view.holder.surface.isValid) {
		onResult(null)
		return
	}
	val copy = Bitmap.createBitmap(
		(width / ReaderPageBackdropDownscale).coerceAtLeast(1),
		(height / ReaderPageBackdropDownscale).coerceAtLeast(1),
		Bitmap.Config.ARGB_8888
	)
	val location = IntArray(2).also(view::getLocationOnScreen)
	val radius = readerBackdropBoxRadius(ReaderFrostedMenuLook.BlurPx.toFloat() / ReaderPageBackdropDownscale)
	try {
		PixelCopy.request(view, copy, { result ->
			if (result != PixelCopy.SUCCESS) {
				copy.recycle()
				onResult(null)
				return@request
			}
			val pixels = IntArray(copy.width * copy.height)
			copy.getPixels(pixels, 0, copy.width, 0, 0, copy.width, copy.height)
			readerBoxBlurPixels(pixels, copy.width, copy.height, radius, passes = 3)
			copy.setPixels(pixels, 0, copy.width, 0, 0, copy.width, copy.height)
			onResult(
				ReaderPageBackdropImage(
					image = copy.asImageBitmap(),
					leftOnScreen = location[0].toFloat(),
					topOnScreen = location[1].toFloat(),
					width = width.toFloat(),
					height = height.toFloat()
				)
			)
		}, Handler(Looper.getMainLooper()))
	} catch (_: IllegalArgumentException) {
		// The surface went away between the check and the copy.
		copy.recycle()
		onResult(null)
	}
}

/** In-place separable box blur of opaque ARGB [pixels], edges clamped, [passes] times. */
internal fun readerBoxBlurPixels(pixels: IntArray, width: Int, height: Int, radius: Int, passes: Int) {
	if (radius <= 0 || width <= 0 || height <= 0) return
	val scratch = IntArray(pixels.size)
	repeat(passes) {
		boxPass(pixels, scratch, width, height, radius, horizontal = true)
		boxPass(scratch, pixels, width, height, radius, horizontal = false)
	}
}

private fun boxPass(
	source: IntArray,
	target: IntArray,
	width: Int,
	height: Int,
	radius: Int,
	horizontal: Boolean
) {
	val lines = if (horizontal) height else width
	val length = if (horizontal) width else height
	val window = 2 * radius + 1
	for (line in 0 until lines) {
		val index = { i: Int ->
			val at = i.coerceIn(0, length - 1)
			if (horizontal) line * width + at else at * width + line
		}
		var r = 0
		var g = 0
		var b = 0
		for (i in -radius..radius) {
			val p = source[index(i)]
			r += (p shr 16) and 0xFF
			g += (p shr 8) and 0xFF
			b += p and 0xFF
		}
		for (i in 0 until length) {
			target[index(i)] = (0xFF shl 24) or ((r / window) shl 16) or ((g / window) shl 8) or (b / window)
			val out = source[index(i - radius)]
			val inn = source[index(i + radius + 1)]
			r += ((inn shr 16) and 0xFF) - ((out shr 16) and 0xFF)
			g += ((inn shr 8) and 0xFF) - ((out shr 8) and 0xFF)
			b += (inn and 0xFF) - (out and 0xFF)
		}
	}
}
