package paige.navic.ui.screens.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.webkit.WebView
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The Frosted backdrop is copied at this fraction of the page view's size, then blurred. */
internal const val ReaderPageBackdropDownscale = 8

/** Three box passes approximate a Gaussian; the radius that gives [sigma] (in the copy's px). */
internal fun readerBackdropBoxRadius(sigma: Float): Int =
	((sqrt(4f * sigma * sigma + 1f) - 1f) / 2f).roundToInt().coerceAtLeast(1)

/**
 * What is on screen under the menu, scaled down and blurred by the Frosted look's
 * [ReaderFrostedMenuLook.BlurPx], on the main thread. While the curl [surface] shows the page
 * its pixels are copied; otherwise the page views in [pageView] (the WebView, raster shield and
 * plate overlays) are drawn in software at full size. The surface's buffer keeps its last curl frame after it
 * hides, so copying it after a jump gave an old page or nothing. Null when nothing can be read:
 * the bars then stay solid.
 */
internal fun readerCapturePageBackdrop(
	pageView: View,
	surface: SurfaceView,
	onResult: (ReaderPageBackdropImage?) -> Unit
) {
	if (surface.isShown && surface.alpha > 0f) {
		readerCopySurfaceBackdrop(surface, onResult)
	} else {
		onResult(readerDrawViewBackdrop(pageView))
	}
}

/**
 * Runs [action] once [webView] draws what its page holds now. A busy WebView shows the old layout for
 * a while after the screen turned; a copy taken then would stay behind the menu.
 */
internal fun readerAfterWebViewDraws(webView: WebView, action: () -> Unit) {
	if (!webView.isAttachedToWindow) return
	webView.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
		override fun onComplete(requestId: Long) {
			// The page is ready for the next frame; the frame after it shows it.
			webView.postOnAnimation { webView.postOnAnimation(action) }
		}
	})
}

private fun readerBackdropRadius(): Int =
	readerBackdropBoxRadius(ReaderFrostedMenuLook.BlurPx.toFloat() / ReaderPageBackdropDownscale)

private fun readerBackdropBitmap(width: Int, height: Int): Bitmap = Bitmap.createBitmap(
	(width / ReaderPageBackdropDownscale).coerceAtLeast(1),
	(height / ReaderPageBackdropDownscale).coerceAtLeast(1),
	Bitmap.Config.ARGB_8888
)

private fun readerBlurredBackdrop(copy: Bitmap, view: View, location: IntArray): ReaderPageBackdropImage {
	val pixels = IntArray(copy.width * copy.height)
	copy.getPixels(pixels, 0, copy.width, 0, 0, copy.width, copy.height)
	readerBoxBlurPixels(pixels, copy.width, copy.height, readerBackdropRadius(), passes = 3)
	copy.setPixels(pixels, 0, copy.width, 0, 0, copy.width, copy.height)
	return ReaderPageBackdropImage(
		image = copy.asImageBitmap(),
		leftOnScreen = location[0].toFloat(),
		topOnScreen = location[1].toFloat(),
		width = view.width.toFloat(),
		height = view.height.toFloat()
	)
}

/**
 * The page views, drawn at full size and then shrunk. A WebView drawn at an eighth keeps that coarse
 * text on screen, sometimes until the next scroll.
 */
internal fun readerDrawViewBackdrop(view: View): ReaderPageBackdropImage? {
	if (!view.isShown || view.width <= 0 || view.height <= 0) return null
	var page: Bitmap? = null
	val copy = runCatching {
		val full = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { page = it }
		val canvas = Canvas(full)
		// Whatever the views leave uncovered shows the window behind them. Its background is the
		// window's own: changing its bounds clipped the whole app to them after Home and back.
		view.rootView.background?.draw(canvas)
		view.draw(canvas)
		readerShrinkBackdrop(full)
	}.getOrNull()
	if (copy == null) {
		page?.recycle()
		return null
	}
	val location = IntArray(2).also(view::getLocationOnScreen)
	return readerBlurredBackdrop(copy, view, location)
}

/** Halves [page] down to the backdrop's scale, so every pixel of it counts; recycles what it leaves. */
private fun readerShrinkBackdrop(page: Bitmap): Bitmap {
	var copy = page
	var scale = ReaderPageBackdropDownscale
	while (scale > 1) {
		val half = Bitmap.createScaledBitmap(
			copy, (copy.width / 2).coerceAtLeast(1), (copy.height / 2).coerceAtLeast(1), true
		)
		if (half !== copy) copy.recycle()
		copy = half
		scale /= 2
	}
	return copy
}

private fun readerCopySurfaceBackdrop(view: SurfaceView, onResult: (ReaderPageBackdropImage?) -> Unit) {
	if (view.width <= 0 || view.height <= 0 || !view.holder.surface.isValid) {
		onResult(null)
		return
	}
	val copy = readerBackdropBitmap(view.width, view.height)
	val location = IntArray(2).also(view::getLocationOnScreen)
	try {
		PixelCopy.request(view, copy, { result ->
			if (result != PixelCopy.SUCCESS) {
				copy.recycle()
				onResult(null)
			} else {
				onResult(readerBlurredBackdrop(copy, view, location))
			}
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
