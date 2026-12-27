package paige.navic.ui.screens.reader

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Presentation
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.WebViewAssetLoader
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject
import org.json.JSONTokener
import paige.navic.reader.ReaderPublicationCachePathPrefix
import paige.navic.reader.readerManagedStorageRoot
import paige.navic.util.core.Logger

private const val ReaderPassiveRasterAssetDomain = "appassets.androidplatform.net"
private const val ReaderPassiveRasterAssetsPathPrefix = "/assets/"
private const val ReaderPassiveRasterAssetPath =
	"reader/passive-raster-prototype/index.html"
private const val ReaderPassiveRasterAssetUrl =
	"https://$ReaderPassiveRasterAssetDomain$ReaderPassiveRasterAssetsPathPrefix$ReaderPassiveRasterAssetPath"
private const val ReaderPassiveRasterMaximumResultPolls = 480

internal enum class ReaderPassiveRasterWebViewPreconditionFailure {
	NotReady,
	GeometryMismatch,
	UnsupportedPlatform,
	StaleVisualState,
	ViewSizeMismatch,
	WindowBounds,
	BitmapAllocation
}

internal class ReaderPassiveRasterUncertainCommitRetirement {
	private var retired = false

	fun retireBeforeCompletion(
		retireRuntime: () -> Unit,
		reportCompletion: () -> Unit
	) {
		if (retired) return
		retired = true
		retireRuntime()
		reportCompletion()
	}
}

internal data class ReaderPassiveRasterWebViewCaptureMetrics(
	val captureRequests: Int,
	val preconditionFailures: Int,
	val pixelCopyAttempts: Int,
	val pixelCopySuccesses: Int,
	val pixelCopyFailures: Int,
	val lastPixelCopyResult: Int?,
	val lastCaptureLatencyMillis: Long?,
	val maximumCaptureLatencyMillis: Long,
	val lastPreconditionFailure: ReaderPassiveRasterWebViewPreconditionFailure?,
	val lastGeometryWidthDelta: Int,
	val lastGeometryHeightDelta: Int
)

internal fun readerPassiveRasterPhysicalGeometry(
	configuredGeometry: ReaderPassiveRasterGeometry,
	measuredWidth: Int,
	measuredHeight: Int
): ReaderPassiveRasterGeometry? = if (
	measuredWidth == configuredGeometry.viewportWidth &&
	measuredHeight == configuredGeometry.viewportHeight
) {
	ReaderPassiveRasterGeometry(
		viewportWidth = measuredWidth,
		viewportHeight = measuredHeight,
		captureLeft = configuredGeometry.captureLeft,
		captureTop = configuredGeometry.captureTop,
		captureRight = configuredGeometry.captureRight,
		captureBottom = configuredGeometry.captureBottom
	)
} else {
	null
}

internal fun readerPassiveRasterCanonicalFullFrameGeometry(
	observedGeometry: ReaderPassiveRasterGeometry,
	measuredWidth: Int,
	measuredHeight: Int
): ReaderPassiveRasterGeometry? {
	if (measuredWidth <= 0 || measuredHeight <= 0) return null
	val observedIsFullFrame =
		observedGeometry.captureLeft == 0 &&
			observedGeometry.captureTop == 0 &&
			observedGeometry.captureRight == observedGeometry.viewportWidth &&
			observedGeometry.captureBottom == observedGeometry.viewportHeight
	val widthDelta = kotlin.math.abs(
		observedGeometry.viewportWidth.toLong() - measuredWidth.toLong()
	)
	val heightDelta = kotlin.math.abs(
		observedGeometry.viewportHeight.toLong() - measuredHeight.toLong()
	)
	if (!observedIsFullFrame || widthDelta > 1L || heightDelta > 1L) return null
	return ReaderPassiveRasterGeometry(
		viewportWidth = measuredWidth,
		viewportHeight = measuredHeight,
		captureLeft = 0,
		captureTop = 0,
		captureRight = measuredWidth,
		captureBottom = measuredHeight
	)
}

internal fun readerPassiveRasterCanonicalCaptureGeometry(
	configuredGeometry: ReaderPassiveRasterGeometry,
	measuredWidth: Int,
	measuredHeight: Int,
	runtimeObservedGeometry: ReaderPassiveRasterGeometry
): ReaderPassiveRasterGeometry? {
	val physicalGeometry = readerPassiveRasterPhysicalGeometry(
		configuredGeometry = configuredGeometry,
		measuredWidth = measuredWidth,
		measuredHeight = measuredHeight
	) ?: return null
	if (runtimeObservedGeometry == physicalGeometry) return runtimeObservedGeometry
	val configuredIsFullFrame =
		physicalGeometry.captureLeft == 0 &&
			physicalGeometry.captureTop == 0 &&
			physicalGeometry.captureRight == physicalGeometry.viewportWidth &&
			physicalGeometry.captureBottom == physicalGeometry.viewportHeight
	if (!configuredIsFullFrame) return null
	return readerPassiveRasterCanonicalFullFrameGeometry(
		observedGeometry = runtimeObservedGeometry,
		measuredWidth = measuredWidth,
		measuredHeight = measuredHeight
	)?.takeIf { it == physicalGeometry }
}

internal fun readerPassiveRasterCreateBitmap(
	geometry: ReaderPassiveRasterGeometry
): Bitmap? = try {
	Bitmap.createBitmap(
		geometry.captureWidth,
		geometry.captureHeight,
		Bitmap.Config.ARGB_8888
	)
} catch (_: Throwable) {
	null
}

// Leak diagnostics: each window owns a host-backed VirtualDisplay, ImageReader and Presentation.
private val passiveOffscreenWindowsLive = AtomicInteger()
private val passiveOffscreenWindowsTotal = AtomicInteger()

private class ReaderPassiveRasterOffscreenWindow(
	activity: Activity,
	geometry: ReaderPassiveRasterGeometry,
	mainHandler: Handler
) : AutoCloseable {
	private val imageReader = ImageReader.newInstance(
		geometry.viewportWidth,
		geometry.viewportHeight,
		PixelFormat.RGBA_8888,
		2
	)
	private val virtualDisplay: VirtualDisplay
	private val presentation: Presentation
	val container: FrameLayout
	val captureWindow: Window
	private var closed = false

	init {
		var openedDisplay: VirtualDisplay? = null
		var openedPresentation: Presentation? = null
		try {
			virtualDisplay = checkNotNull(activity.getSystemService(DisplayManager::class.java)?.createVirtualDisplay(
				"Navic passive raster",
				geometry.viewportWidth,
				geometry.viewportHeight,
				activity.resources.displayMetrics.densityDpi,
				imageReader.surface,
				DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
					DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
			)) { "Passive raster virtual display unavailable" }
			openedDisplay = virtualDisplay
			presentation = Presentation(activity, virtualDisplay.display)
			openedPresentation = presentation
			imageReader.setOnImageAvailableListener({ reader ->
				runCatching { reader.acquireLatestImage()?.close() }
			}, mainHandler)
			presentation.requestWindowFeature(Window.FEATURE_NO_TITLE)
			presentation.setCancelable(false)
			container = FrameLayout(presentation.context).apply {
				setBackgroundColor(Color.BLACK)
				importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
			}
			presentation.setContentView(container, ViewGroup.LayoutParams(geometry.viewportWidth, geometry.viewportHeight))
			captureWindow = checkNotNull(presentation.window).apply {
				setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
				clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
				addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
				attributes = attributes.apply { windowAnimations = 0 }
			}
			presentation.show()
			captureWindow.setLayout(geometry.viewportWidth, geometry.viewportHeight)
		} catch (error: Throwable) {
			runCatching { openedPresentation?.dismiss() }
			runCatching { openedDisplay?.release() }
			runCatching { imageReader.close() }
			throw error
		}
		Logger.i(
			"ReaderPassiveRaster",
			"Passive offscreen window created live=${passiveOffscreenWindowsLive.incrementAndGet()} " +
				"total=${passiveOffscreenWindowsTotal.incrementAndGet()}"
		)
	}

	override fun close() {
		if (closed) return
		closed = true
		container.removeAllViews()
		imageReader.setOnImageAvailableListener(null, null)
		if (presentation.isShowing) presentation.dismiss()
		virtualDisplay.release()
		imageReader.close()
		Logger.i(
			"ReaderPassiveRaster",
			"Passive offscreen window closed live=${passiveOffscreenWindowsLive.decrementAndGet()} " +
				"total=${passiveOffscreenWindowsTotal.get()}"
		)
	}
}

@SuppressLint("SetJavaScriptEnabled")
internal class ReaderPassiveRasterWebViewHost private constructor(
	private val activity: Activity,
	override val passiveSessionId: String,
	private val viewportGeometry: ReaderPassiveRasterGeometry,
	private val mainHandler: Handler,
	private val offscreenWindow: ReaderPassiveRasterOffscreenWindow,
	private val onRendererGone: () -> Unit,
	private val onReady: () -> Unit
) : ReaderPassiveRasterRuntimePort<Bitmap> {
	companion object {
		/** Platform allocation can fail while the foreground reader is still usable. */
		fun openOrNull(
			activity: Activity,
			passiveSessionId: String,
			viewportGeometry: ReaderPassiveRasterGeometry,
			onRendererGone: () -> Unit = {},
			onReady: () -> Unit = {}
		): ReaderPassiveRasterWebViewHost? {
			require(passiveSessionId.isNotBlank())
			check(Looper.myLooper() == Looper.getMainLooper()) { "Passive raster WebView creation requires the main thread" }
			val handler = Handler(Looper.getMainLooper())
			var window: ReaderPassiveRasterOffscreenWindow? = null
			try {
				val opened = ReaderPassiveRasterOffscreenWindow(activity, viewportGeometry, handler)
				window = opened
				return ReaderPassiveRasterWebViewHost(activity, passiveSessionId, viewportGeometry, handler, opened, onRendererGone, onReady)
			} catch (error: Throwable) {
				runCatching { window?.close() }
				if (error !is RuntimeException && error !is OutOfMemoryError) throw error
				Logger.w("ReaderPassiveRaster", "Passive offscreen host is unavailable", error)
				return null
			}
		}
	}
	private class ActiveCommit(
		val generation: Long,
		val onCommitted: (ReaderPassiveRasterCaptureReceipt?) -> Unit,
		var operationId: String? = null,
		var cancellationRequested: Boolean = false,
		val onDrained: MutableList<() -> Unit> = mutableListOf()
	)

	private val callbackSequence = AtomicLong()
	private val container = offscreenWindow.container
	private val assetLoader = WebViewAssetLoader.Builder()
		.setDomain(ReaderPassiveRasterAssetDomain)
		.addPathHandler(
			ReaderPassiveRasterAssetsPathPrefix,
			WebViewAssetLoader.AssetsPathHandler(activity)
		)
		.addPathHandler(
			ReaderPublicationCachePathPrefix,
			WebViewAssetLoader.InternalStoragePathHandler(
				activity,
				readerManagedStorageRoot(activity)
			)
		)
		.build()
	private var callbackGeneration = 1L
	private var activeCommit: ActiveCommit? = null
	private val uncertainCommitRetirement =
		ReaderPassiveRasterUncertainCommitRetirement()
	private var destroyed = false
	@Volatile
	private var runtimeReady = false
	private var captureRequests = 0
	private var preconditionFailures = 0
	private var pixelCopyAttempts = 0
	private var pixelCopySuccesses = 0
	private var pixelCopyFailures = 0
	private var lastPixelCopyResult: Int? = null
	private var lastCaptureLatencyMillis: Long? = null
	private var maximumCaptureLatencyMillis = 0L
	private var lastPreconditionFailure: ReaderPassiveRasterWebViewPreconditionFailure? = null
	private var lastGeometryWidthDelta = 0
	private var lastGeometryHeightDelta = 0
	private val createdAtMillis = SystemClock.elapsedRealtime()
	private val webView: WebView

	override val isReady: Boolean
		get() = runtimeReady && !destroyed && webView.isAttachedToWindow

	override val isRetired: Boolean
		get() = destroyed

	init {
		webView = WebView(container.context)
		try {
			configureWebView()
			container.addView(webView, ViewGroup.LayoutParams(viewportGeometry.viewportWidth, viewportGeometry.viewportHeight))
			webView.loadUrl(ReaderPassiveRasterAssetUrl)
		} catch (error: Throwable) {
			runCatching { container.removeView(webView) }
			runCatching { webView.destroy() }
			throw error
		}
	}

	private fun configureWebView() {
		webView.apply {
			isFocusable = false
			isFocusableInTouchMode = false
			isClickable = false
			importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
			settings.javaScriptEnabled = true
			settings.domStorageEnabled = false
			settings.cacheMode = WebSettings.LOAD_NO_CACHE
			settings.useWideViewPort = false
			settings.loadWithOverviewMode = false
			settings.textZoom = 100
			settings.allowFileAccess = false
			settings.allowContentAccess = false
			settings.blockNetworkLoads = true
			webViewClient = object : WebViewClient() {
				override fun shouldInterceptRequest(
					view: WebView,
					request: WebResourceRequest
				): WebResourceResponse? = assetLoader.shouldInterceptRequest(request.url)
					?: super.shouldInterceptRequest(view, request)

				override fun onPageFinished(view: WebView, url: String?) {
					if (url != ReaderPassiveRasterAssetUrl || destroyed) return
					pollRuntimeReady(callbackGeneration, 0)
				}

				override fun onRenderProcessGone(
					view: WebView,
					detail: RenderProcessGoneDetail
				): Boolean {
					retireAfterRendererLoss()
					return true
				}
			}
		}
	}

	override fun commit(
		manifest: ReaderPassiveRasterCaptureManifest,
		captureTarget: String,
		passiveCommitSequence: Long,
		onCommitted: (ReaderPassiveRasterCaptureReceipt?) -> Unit
	) {
		if (!isReady || activeCommit != null) {
			Logger.i("ReaderPassiveRaster", "Passive commit refused ready=$isReady active=${activeCommit != null}")
			onCommitted(null)
			return
		}
		val commit = ActiveCommit(
			generation = callbackGeneration,
			onCommitted = onCommitted
		)
		activeCommit = commit
		val payload = readerPassiveRasterCommitJson(
			manifest = manifest,
			captureTarget = captureTarget,
			passiveSessionId = passiveSessionId,
			passiveCommitSequence = passiveCommitSequence
		)
		try {
			webView.evaluateJavascript(
				"JSON.stringify(window.NavicPassiveRasterPrototype?.startCapture?.($payload) ?? null)"
			) { encoded ->
				if (!commitIsCurrent(commit)) return@evaluateJavascript
				val operationId = readerPassiveRasterOperationId(encoded)
				if (operationId == null) {
					Logger.i("ReaderPassiveRaster", "Passive commit not started result=${encoded?.take(200)}")
					finishCommit(commit, null)
					return@evaluateJavascript
				}
				commit.operationId = operationId
				if (commit.cancellationRequested) dispatchCommitCancellation(commit)
				pollCommitResult(commit, pollCount = 0)
			}
		} catch (_: Throwable) {
			finishCommit(commit, null)
		}
	}

	override fun cancelActiveCommit(onDrained: () -> Unit) {
		val commit = activeCommit
		if (commit == null) {
			onDrained()
			return
		}
		commit.onDrained += onDrained
		if (commit.cancellationRequested) return
		commit.cancellationRequested = true
		if (commit.operationId != null) dispatchCommitCancellation(commit)
	}

	private fun dispatchCommitCancellation(commit: ActiveCommit) {
		if (!commitIsCurrent(commit)) return
		val operationId = commit.operationId ?: return
		val quotedOperationId = JSONObject.quote(operationId)
		try {
			webView.evaluateJavascript(
				"window.NavicPassiveRasterPrototype?.cancelOperation?.($quotedOperationId) === true"
			) { }
		} catch (_: Throwable) {
			retireAfterRendererLoss()
		}
	}

	private fun pollRuntimeReady(generation: Long, pollCount: Int) {
		if (!callbackIsCurrent(generation)) return
		if (pollCount >= ReaderPassiveRasterMaximumResultPolls) {
			retireAfterRendererLoss()
			return
		}
		webView.evaluateJavascript(
			"window.NavicPassiveRasterPrototype?.ready === true"
		) { encoded ->
			if (!callbackIsCurrent(generation)) return@evaluateJavascript
			if (encoded == "true") {
				runtimeReady = true
				mainHandler.post { if (isReady) onReady() }
				Logger.i(
					"ReaderPassiveRaster",
					"Passive runtime ready elapsedMs=${SystemClock.elapsedRealtime() - createdAtMillis} " +
						"polls=$pollCount"
				)
			} else {
				webView.postOnAnimation {
					pollRuntimeReady(generation, pollCount + 1)
				}
			}
		}
	}

	private fun pollCommitResult(commit: ActiveCommit, pollCount: Int) {
		if (!commitIsCurrent(commit)) return
		if (pollCount >= ReaderPassiveRasterMaximumResultPolls) {
			retireAfterRendererLoss()
			return
		}
		val operationId = commit.operationId ?: return
		val quotedOperationId = JSONObject.quote(operationId)
		webView.evaluateJavascript(
			"JSON.stringify(window.NavicPassiveRasterPrototype?.readOperationResult?.(" +
				"$quotedOperationId, true) ?? null)"
		) { encoded ->
			if (!commitIsCurrent(commit)) return@evaluateJavascript
			when (val result = readerPassiveRasterOperationResult(encoded)) {
				ReaderPassiveRasterOperationResult.Pending -> webView.postOnAnimation {
					pollCommitResult(commit, pollCount + 1)
				}
				is ReaderPassiveRasterOperationResult.Complete -> {
					val runtimeObservedGeometry =
						readerPassiveRasterObservedGeometry(result.value)
					val captureGeometry = runtimeObservedGeometry?.let { observedGeometry ->
						readerPassiveRasterCanonicalCaptureGeometry(
							configuredGeometry = viewportGeometry,
							measuredWidth = webView.width,
							measuredHeight = webView.height,
							runtimeObservedGeometry = observedGeometry
						)
					}
					val receipt = captureGeometry?.let { geometry ->
						readerPassiveRasterReceipt(result.value, geometry)
					}
					if (receipt == null) {
						Logger.i(
							"ReaderPassiveRaster",
							"Passive commit receipt rejected observed=$runtimeObservedGeometry " +
								"configured=$viewportGeometry measured=${webView.width}x${webView.height}"
						)
					}
					finishCommit(commit, receipt)
				}
				ReaderPassiveRasterOperationResult.Failed -> {
					Logger.i("ReaderPassiveRaster", "Passive commit failed result=${encoded?.take(300)}")
					finishCommit(commit, null)
				}
			}
		}
	}

	private fun commitIsCurrent(commit: ActiveCommit): Boolean =
		activeCommit === commit && callbackIsCurrent(commit.generation)

	private fun finishCommit(
		commit: ActiveCommit,
		receipt: ReaderPassiveRasterCaptureReceipt?
	) {
		if (activeCommit !== commit) return
		activeCommit = null
		if (commit.cancellationRequested) {
			val callbacks = commit.onDrained.toList()
			commit.onDrained.clear()
			callbacks.forEach { callback -> callback() }
		} else {
			commit.onCommitted(receipt)
		}
	}

	private fun retireActiveCommit() {
		val commit = activeCommit ?: return
		finishCommit(commit, null)
	}

	fun captureMetrics(): ReaderPassiveRasterWebViewCaptureMetrics =
		ReaderPassiveRasterWebViewCaptureMetrics(
			captureRequests = captureRequests,
			preconditionFailures = preconditionFailures,
			pixelCopyAttempts = pixelCopyAttempts,
			pixelCopySuccesses = pixelCopySuccesses,
			pixelCopyFailures = pixelCopyFailures,
			lastPixelCopyResult = lastPixelCopyResult,
			lastCaptureLatencyMillis = lastCaptureLatencyMillis,
			maximumCaptureLatencyMillis = maximumCaptureLatencyMillis,
			lastPreconditionFailure = lastPreconditionFailure,
			lastGeometryWidthDelta = lastGeometryWidthDelta,
			lastGeometryHeightDelta = lastGeometryHeightDelta
		)

	override fun capture(
		geometry: ReaderPassiveRasterGeometry,
		onCaptured: (Bitmap?) -> Unit
	) {
		captureRequests = captureRequests.incrementPassiveRasterCounter()
		lastGeometryWidthDelta = geometry.viewportWidth - viewportGeometry.viewportWidth
		lastGeometryHeightDelta = geometry.viewportHeight - viewportGeometry.viewportHeight
		val preconditionFailure = when {
			!isReady -> ReaderPassiveRasterWebViewPreconditionFailure.NotReady
			geometry != viewportGeometry ->
				ReaderPassiveRasterWebViewPreconditionFailure.GeometryMismatch
			Build.VERSION.SDK_INT < Build.VERSION_CODES.O ->
				ReaderPassiveRasterWebViewPreconditionFailure.UnsupportedPlatform
			else -> null
		}
		if (preconditionFailure != null) {
			recordPreconditionFailure(preconditionFailure)
			onCaptured(null)
			return
		}
		val generation = callbackGeneration
		captureAfterVisualState(generation, geometry) { bitmap ->
			if (bitmap == null) onCaptured(null)
			else attachPaperReference(generation, geometry, bitmap, onCaptured)
		}
	}

	private fun captureAfterVisualState(
		generation: Long,
		geometry: ReaderPassiveRasterGeometry,
		onCaptured: (Bitmap?) -> Unit
	) {
		val requestId = callbackSequence.incrementAndGet()
		webView.postVisualStateCallback(
			requestId,
			object : WebView.VisualStateCallback() {
				override fun onComplete(requestId: Long) {
					if (!callbackIsCurrent(generation)) {
						recordPreconditionFailure(
							ReaderPassiveRasterWebViewPreconditionFailure.StaleVisualState
						)
						onCaptured(null)
						return
					}
					webView.postOnAnimation {
						webView.postOnAnimation {
							requestPixelCopy(generation, geometry, onCaptured)
						}
					}
				}
			}
		)
	}

	// #58: identify this page's shared paper. A paper seen for the first time is captured once with
	// the page text hidden; the text is restored before the page capture is delivered. The cache
	// codec stores pages with a known paper as text coverage (or a PNG if the split does not fit).
	private fun attachPaperReference(
		generation: Long,
		geometry: ReaderPassiveRasterGeometry,
		composite: Bitmap,
		onCaptured: (Bitmap?) -> Unit
	) {
		val api = "window.NavicPassiveRasterPrototype"
		webView.evaluateJavascript("JSON.stringify($api?.paperSplitDescribe?.() ?? null)") { encoded ->
			val description = readerPaperSplitDescription(encoded)
			val key = description?.let {
				readerPaperSplitKey(
					it.fingerprint,
					geometry.captureLeft,
					geometry.captureTop,
					composite.width,
					composite.height
				)
			}
			if (description == null || key == null || !callbackIsCurrent(generation)) {
				onCaptured(composite)
				return@evaluateJavascript
			}
			val reference = ReaderPagePaperReference(key, description.foreground, description.background)
			val papers = ReaderPagePaperStore.of(activity)
			if (papers.contains(key)) {
				ReaderPagePaperRegistry.attach(composite, reference)
				onCaptured(composite)
				return@evaluateJavascript
			}
			webView.evaluateJavascript("$api?.paperSplitHideText?.(true) ?? 0") { hidden ->
				if ((hidden?.toIntOrNull() ?: 0) <= 0 || !callbackIsCurrent(generation)) {
					webView.evaluateJavascript("$api?.paperSplitHideText?.(false)") { onCaptured(composite) }
					return@evaluateJavascript
				}
				captureAfterVisualState(generation, geometry) { paper ->
					webView.evaluateJavascript("$api?.paperSplitHideText?.(false)") {
						if (paper != null && paper.width == composite.width && paper.height == composite.height) {
							papers.adopt(key, paper)
							ReaderPagePaperRegistry.attach(composite, reference)
						} else {
							paper?.recycle()
						}
						onCaptured(composite)
					}
				}
			}
		}
	}

	override fun pause() {
		if (destroyed) return
		retireActiveCommit()
		callbackGeneration += 1L
		runtimeReady = false
		webView.onPause()
	}

	override fun resume() {
		if (destroyed) return
		callbackGeneration += 1L
		webView.onResume()
		val generation = callbackGeneration
		pollRuntimeReady(generation, 0)
	}

	override fun destroy() {
		if (destroyed) return
		retireActiveCommit()
		destroyed = true
		callbackGeneration += 1L
		runtimeReady = false
		container.removeView(webView)
		webView.stopLoading()
		webView.onPause()
		webView.removeAllViews()
		webView.destroy()
		offscreenWindow.close()
	}

	private fun retireAfterRendererLoss() {
		if (destroyed) return
		uncertainCommitRetirement.retireBeforeCompletion(
			retireRuntime = {
				destroyed = true
				callbackGeneration += 1L
				runtimeReady = false
				runCatching { container.removeView(webView) }
				runCatching { webView.destroy() }
				runCatching { offscreenWindow.close() }
			},
			reportCompletion = {
				retireActiveCommit()
				onRendererGone()
			}
		)
	}

	private fun requestPixelCopy(
		generation: Long,
		geometry: ReaderPassiveRasterGeometry,
		onCaptured: (Bitmap?) -> Unit
	) {
		if (!callbackIsCurrent(generation)) {
			recordPreconditionFailure(
				ReaderPassiveRasterWebViewPreconditionFailure.StaleVisualState
			)
			onCaptured(null)
			return
		}
		if (
			webView.width != geometry.viewportWidth ||
			webView.height != geometry.viewportHeight
		) {
			recordPreconditionFailure(
				ReaderPassiveRasterWebViewPreconditionFailure.ViewSizeMismatch
			)
			onCaptured(null)
			return
		}
		val location = IntArray(2)
		webView.getLocationInWindow(location)
		val source = Rect(
			location[0] + geometry.captureLeft,
			location[1] + geometry.captureTop,
			location[0] + geometry.captureRight,
			location[1] + geometry.captureBottom
		)
		val captureWindow = offscreenWindow.captureWindow
		val windowBounds = captureWindow.decorView.run { Rect(0, 0, width, height) }
		if (!windowBounds.contains(source)) {
			recordPreconditionFailure(
				ReaderPassiveRasterWebViewPreconditionFailure.WindowBounds
			)
			onCaptured(null)
			return
		}
		val startedAtMillis = SystemClock.elapsedRealtime()
		val bitmap = readerPassiveRasterCreateBitmap(geometry)
		if (bitmap == null) {
			recordPreconditionFailure(
				ReaderPassiveRasterWebViewPreconditionFailure.BitmapAllocation
			)
			recordCaptureLatency(startedAtMillis)
			onCaptured(null)
			return
		}
		pixelCopyAttempts = pixelCopyAttempts.incrementPassiveRasterCounter()
		try {
			PixelCopy.request(
				captureWindow,
				source,
				bitmap,
				{ result ->
					recordCaptureLatency(startedAtMillis)
					lastPixelCopyResult = result
					if (result == PixelCopy.SUCCESS) {
						pixelCopySuccesses = pixelCopySuccesses.incrementPassiveRasterCounter()
						if (callbackIsCurrent(generation)) {
							onCaptured(bitmap)
						} else {
							recordPreconditionFailure(
								ReaderPassiveRasterWebViewPreconditionFailure.StaleVisualState
							)
							bitmap.recycle()
							onCaptured(null)
						}
					} else {
						pixelCopyFailures = pixelCopyFailures.incrementPassiveRasterCounter()
						bitmap.recycle()
						Logger.i("ReaderPassiveRaster", "Passive PixelCopy failed result=$result")
						onCaptured(null)
					}
				},
				mainHandler
			)
		} catch (_: Throwable) {
			recordCaptureLatency(startedAtMillis)
			lastPixelCopyResult = null
			pixelCopyFailures = pixelCopyFailures.incrementPassiveRasterCounter()
			bitmap.recycle()
			onCaptured(null)
		}
	}

	private fun recordCaptureLatency(startedAtMillis: Long) {
		val latency = (SystemClock.elapsedRealtime() - startedAtMillis).coerceAtLeast(0L)
		lastCaptureLatencyMillis = latency
		maximumCaptureLatencyMillis = maxOf(maximumCaptureLatencyMillis, latency)
	}

	private fun recordPreconditionFailure(
		failure: ReaderPassiveRasterWebViewPreconditionFailure
	) {
		preconditionFailures = preconditionFailures.incrementPassiveRasterCounter()
		lastPreconditionFailure = failure
		Logger.i("ReaderPassiveRaster", "Passive capture precondition failed reason=$failure")
	}

	private fun callbackIsCurrent(generation: Long): Boolean =
		!destroyed && callbackGeneration == generation
}

private fun readerPassiveRasterCommitJson(
	manifest: ReaderPassiveRasterCaptureManifest,
	captureTarget: String,
	passiveSessionId: String,
	passiveCommitSequence: Long
): String = JSONObject().apply {
	put("manifest", manifest.toJson())
	put("captureTarget", captureTarget)
	put("passiveSessionId", passiveSessionId)
	put("passiveCommitSequence", passiveCommitSequence)
}.toString()

private fun ReaderPassiveRasterCaptureManifest.toJson(): JSONObject = JSONObject().apply {
	put("manifestSequence", manifestSequence)
	put("captureEpoch", captureEpoch)
	put("liveFoliateSessionId", liveFoliateSessionId)
	put("publicationSessionGeneration", publicationSessionGeneration)
	put("destinationCommitToken", destinationCommitToken)
	put("opaqueCaptureTarget", opaqueCaptureTarget)
	put("visualPageOrdinal", visualPageOrdinal)
	put("profileAuthority", profileAuthority.serializedValue)
	put("rasterProfileKey", rasterProfileKey)
	put("paginationFingerprint", paginationFingerprint)
	put("layoutFingerprint", layoutFingerprint)
	put("decorationFingerprint", decorationFingerprint)
	put("viewportAndCaptureGeometry", viewportAndCaptureGeometry.toJson())
	put("rasterGeneration", rasterGeneration)
}

private fun ReaderPassiveRasterGeometry.toJson(): JSONObject = JSONObject().apply {
	put("viewportWidth", viewportWidth)
	put("viewportHeight", viewportHeight)
	put("captureLeft", captureLeft)
	put("captureTop", captureTop)
	put("captureRight", captureRight)
	put("captureBottom", captureBottom)
}

private sealed interface ReaderPassiveRasterOperationResult {
	data object Pending : ReaderPassiveRasterOperationResult
	data class Complete(val value: JSONObject) : ReaderPassiveRasterOperationResult
	data object Failed : ReaderPassiveRasterOperationResult
}

private fun readerPassiveRasterOperationId(encoded: String?): String? =
	readerPassiveRasterJsonObject(encoded)
		?.optString("operationId")
		?.takeIf(String::isNotBlank)

private fun readerPassiveRasterOperationResult(
	encoded: String?
): ReaderPassiveRasterOperationResult {
	val result = readerPassiveRasterJsonObject(encoded)
		?: return ReaderPassiveRasterOperationResult.Failed
	return when (result.optString("state")) {
		"pending", "cancelling" -> ReaderPassiveRasterOperationResult.Pending
		"complete" -> result.optJSONObject("value")
			?.let(ReaderPassiveRasterOperationResult::Complete)
			?: ReaderPassiveRasterOperationResult.Failed
		else -> ReaderPassiveRasterOperationResult.Failed
	}
}

private fun readerPassiveRasterJsonObject(encoded: String?): JSONObject? = runCatching {
	val jsonText = JSONTokener(encoded).nextValue() as? String ?: return null
	JSONObject(jsonText)
}.getOrNull()

private fun readerPassiveRasterObservedGeometry(
	json: JSONObject
): ReaderPassiveRasterGeometry? = runCatching {
	val geometry = json.getJSONObject("observedViewportAndCaptureGeometry")
	ReaderPassiveRasterGeometry(
		viewportWidth = geometry.getInt("viewportWidth"),
		viewportHeight = geometry.getInt("viewportHeight"),
		captureLeft = geometry.getInt("captureLeft"),
		captureTop = geometry.getInt("captureTop"),
		captureRight = geometry.getInt("captureRight"),
		captureBottom = geometry.getInt("captureBottom")
	)
}.getOrNull()

private fun readerPassiveRasterReceipt(
	json: JSONObject,
	observedCaptureGeometry: ReaderPassiveRasterGeometry
): ReaderPassiveRasterCaptureReceipt? = runCatching {
	ReaderPassiveRasterCaptureReceipt(
		passiveSessionId = json.getString("passiveSessionId"),
		echoedManifestSequence = json.getLong("echoedManifestSequence"),
		echoedCaptureEpoch = json.getLong("echoedCaptureEpoch"),
		echoedLiveFoliateSessionId = json.getString("echoedLiveFoliateSessionId"),
		echoedPublicationSessionGeneration =
			json.getLong("echoedPublicationSessionGeneration"),
		echoedDestinationCommitToken = json.getString("echoedDestinationCommitToken"),
		observedCaptureTarget = json.getString("observedCaptureTarget"),
		observedVisualPageOrdinal = json.getInt("observedVisualPageOrdinal"),
		observedRasterProfileKey = json.getString("observedRasterProfileKey"),
		observedPaginationFingerprint = json.getString("observedPaginationFingerprint"),
		observedLayoutFingerprint = json.getString("observedLayoutFingerprint"),
		observedDecorationFingerprint = json.getString("observedDecorationFingerprint"),
		observedViewportAndCaptureGeometry = observedCaptureGeometry,
		echoedRasterGeneration = json.getLong("echoedRasterGeneration"),
		passiveCommitSequence = json.getLong("passiveCommitSequence")
	)
}.getOrNull()

private fun Int.incrementPassiveRasterCounter(): Int =
	if (this == Int.MAX_VALUE) this else this + 1
