package paige.navic.reader

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import paige.navic.util.core.Logger

private const val ReaderWebRuntimeTag = "ReaderWebRuntime"

object ReaderWebRuntime {
	const val AssetEntrypointPath = "reader/index.html"
	const val AssetLoaderDomain = "appassets.androidplatform.net"
	const val AssetLoaderOrigin = "https://appassets.androidplatform.net"
	const val AssetLoaderAssetsPathPrefix = "/assets/"
	const val AndroidBridgeName = "NavicAndroidBridge"
	const val LocalPublicationFileAccessEnabled = false
	const val WebContentsDebuggingDefaultEnabled = false

	val entrypointUrl: String = "$AssetLoaderOrigin$AssetLoaderAssetsPathPrefix$AssetEntrypointPath"

	private var currentWebContentsDebuggingEnabled: Boolean? = null
	private val webContentsDebuggingForceRegistry = ReaderWebDebuggingForceRegistry {
		currentWebContentsDebuggingEnabled = null
		setWebContentsDebuggingEnabled(WebContentsDebuggingDefaultEnabled)
	}

	@SuppressLint("SetJavaScriptEnabled")
	fun configure(
		webView: WebView,
		bridge: ReaderJavascriptBridge,
		enableDebugging: Boolean = WebContentsDebuggingDefaultEnabled
	) {
		setWebContentsDebuggingEnabled(enableDebugging)
		webView.settings.javaScriptEnabled = true
		webView.settings.domStorageEnabled = true
		webView.settings.cacheMode = WebSettings.LOAD_DEFAULT
		webView.settings.useWideViewPort = true
		webView.settings.loadWithOverviewMode = false
		webView.settings.textZoom = 100
		webView.settings.allowFileAccess = LocalPublicationFileAccessEnabled
		webView.settings.allowContentAccess = false
		webView.addJavascriptInterface(bridge, AndroidBridgeName)
		webView.loadUrl(entrypointUrl)
	}

	fun setWebContentsDebuggingEnabled(enableDebugging: Boolean) {
		val effectiveDebugging = webContentsDebuggingForceRegistry.isForced() || enableDebugging
		if (currentWebContentsDebuggingEnabled == effectiveDebugging) {
			return
		}
		currentWebContentsDebuggingEnabled = effectiveDebugging
		Logger.i(ReaderWebRuntimeTag, "WebView debugging enabled=$effectiveDebugging")
		WebView.setWebContentsDebuggingEnabled(effectiveDebugging)
	}

	fun acquireForcedWebContentsDebugging(enabled: Boolean): AutoCloseable =
		webContentsDebuggingForceRegistry.acquire(enabled)

	fun isWebContentsDebuggingEnabled(): Boolean =
		currentWebContentsDebuggingEnabled == true || webContentsDebuggingForceRegistry.isForced()

	fun commandScript(command: ReaderBridgeDispatchCommand): String =
		command.toJavaScript()

	/** Expose the settlement lifetime without delaying successive ordinary raster turns. */
	internal fun exactCatchUpScript(commandJson: String): String = """
		(() => {
			const bridge = window.NavicReaderBridge;
			if (!bridge) return;
			const previous = bridge.pendingNativeCatchUp;
			const current = Promise.resolve(bridge.dispatch($commandJson)).then(() => {}, () => {});
			const pending = Promise.all([previous, current]);
			bridge.pendingNativeCatchUp = pending;
			pending.then(() => {
				if (bridge.pendingNativeCatchUp === pending) delete bridge.pendingNativeCatchUp;
			});
		})()
	""".trimIndent()

	/** An explicit jump must not navigate while an older exact turn holds the paginator lock. */
	internal fun explicitJumpScript(command: ReaderBridgeDispatchCommand): String {
		val failure = org.json.JSONObject.quote("""{"type":"commandFailed","commandId":${org.json.JSONObject.quote(command.id)}}""")
		return """
			(() => {
				const bridge = window.NavicReaderBridge;
				if (!bridge) return;
				const jump = () => bridge.dispatch(${command.toJsonObject()});
				const pending = bridge.pendingNativeCatchUp;
				if (!pending) return jump();
				bridge.armNativePageTurnSettle(null);
				let expired = false;
				const deadline = setTimeout(() => {
					expired = true;
					window.$AndroidBridgeName?.postMessage($failure);
				}, 5000);
				return pending.then(() => {
					clearTimeout(deadline);
					if (!expired) return jump();
				});
			})()
		""".trimIndent()
	}
}

class ReaderJavascriptBridge(
	private val onEvent: (ReaderBridgeEvent) -> Unit,
	private val onRejected: (ReaderBridgeDecodeResult.Rejected) -> Unit = { rejection ->
		Logger.w(
			ReaderWebRuntimeTag,
			"Reader bridge message rejected: failure=${rejection.failure} raw=${rejection.rawMessage}" +
				rejection.rejectedType?.let { type -> " type=$type" }.orEmpty()
		)
	}
) {
	@Volatile
	private var active = true

	private val messageProcessor = ReaderBridgeMessageProcessor(
		onEvent = onEvent,
		onRejected = onRejected
	)

	fun deactivate() {
		active = false
	}

	@JavascriptInterface
	fun postMessage(message: String) {
		if (!active) return
		messageProcessor.process(message)
	}
}
