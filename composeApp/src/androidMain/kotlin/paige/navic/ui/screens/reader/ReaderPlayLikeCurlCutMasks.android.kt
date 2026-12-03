package paige.navic.ui.screens.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.webkit.WebView
import karacken.curl.PageRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import paige.navic.util.core.Logger
import kotlin.coroutines.resume

private const val ReaderPlayLikeCurlCutMaskTag = "ReaderCurlCutMask"

/** How long a leaf load waits for the reader to paint a page's cut mask. */
internal const val ReaderPlayLikeCurlCutMaskDeadlineMillis = 3_000L
private const val ReaderPlayLikeCurlCutMaskPollMillis = 40L

/**
 * Owner: a worn page's cut regions are transparent while the leaf curls, so the page underneath
 * shows through them. The reader paints the page's surviving sheet (navic-reader-paper-plan-paint.js
 * requestReaderPaperCutMask); the leaf's cut pixels get PageRenderer.CUT_MARK_ALPHA, which the
 * turning leaf discards and every resting draw restores to the opaque page colour.
 */
internal object ReaderPlayLikeCurlCutMasks {
	/**
	 * The cut mask (opaque where the sheet survives) of leaf `leaf` of visual ordinal `ordinal`, at
	 * width x height, or null when the page has no cuts, the reader has no plan or it times out.
	 */
	suspend fun fetch(
		webView: WebView?,
		ordinal: Int,
		leaf: ReaderPlayLikeCurlFoliateLeaf,
		width: Int,
		height: Int
	): Bitmap? {
		val view = webView ?: return null
		val role = when (leaf) {
			ReaderPlayLikeCurlFoliateLeaf.Full -> "full"
			ReaderPlayLikeCurlFoliateLeaf.Left -> "left"
			ReaderPlayLikeCurlFoliateLeaf.Right -> "right"
		}
		val script = "window.NavicReaderBridge?.paperCutMask?.($ordinal, '$role', $width, $height) ?? null"
		val png = withTimeoutOrNull(ReaderPlayLikeCurlCutMaskDeadlineMillis) {
			var answer: String? = null
			var polling = true
			while (polling) {
				val reply = evaluate(view, script)
				when (reply?.get("state")?.jsonPrimitive?.contentOrNull) {
					"pending" -> delay(ReaderPlayLikeCurlCutMaskPollMillis)
					"ready" -> {
						answer = reply["png"]?.jsonPrimitive?.contentOrNull
						polling = false
					}
					else -> polling = false
				}
			}
			answer
		} ?: return null
		val bytes = runCatching { Base64.decode(png.substringAfter("base64,"), Base64.DEFAULT) }.getOrNull()
			?: return null
		return BitmapFactory.decodeByteArray(bytes, 0, bytes.size).also {
			if (it == null) Logger.w(ReaderPlayLikeCurlCutMaskTag, "undecodable mask ordinal=$ordinal leaf=$role")
		}
	}

	private suspend fun evaluate(view: WebView, script: String): JsonObject? =
		withContext(Dispatchers.Main.immediate) {
			if (!view.isAttachedToWindow) return@withContext null
			suspendCancellableCoroutine { continuation ->
				view.evaluateJavascript(script) { result ->
					val parsed = runCatching { Json.parseToJsonElement(result ?: "null") as? JsonObject }.getOrNull()
					if (continuation.isActive) continuation.resume(parsed)
				}
			}
		}
}

/**
 * A copy of `leaf` whose cut pixels (mask alpha below half) carry PageRenderer.CUT_MARK_ALPHA;
 * `leaf` is recycled. The colours are unchanged: the renderer restores them on resting draws.
 */
internal fun readerPlayLikeCurlMarkCuts(leaf: Bitmap, mask: Bitmap): Bitmap {
	val width = leaf.width
	val height = leaf.height
	val scaled = if (mask.width == width && mask.height == height) mask
	else Bitmap.createScaledBitmap(mask, width, height, true)
	val alphas = IntArray(width * height)
	scaled.getPixels(alphas, 0, width, 0, 0, width, height)
	if (scaled !== mask) scaled.recycle()
	val pixels = IntArray(width * height)
	leaf.getPixels(pixels, 0, width, 0, 0, width, height)
	val mark = PageRenderer.CUT_MARK_ALPHA shl 24
	var cut = 0
	for (index in pixels.indices) {
		if ((alphas[index] ushr 24) < 0x80) {
			pixels[index] = mark or (pixels[index] and 0xFFFFFF)
			cut++
		}
	}
	if (cut == 0) return leaf
	return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { target ->
		target.setPremultiplied(true)
		target.setHasAlpha(true)
		target.setPixels(pixels, 0, width, 0, 0, width, height)
		// The renderer only accepts opaque page bitmaps unless they are declared cut-marked.
		PageRenderer.declareCutMarked(target)
		leaf.recycle()
	}
}
