package paige.navic.ui.screens.reader

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader
import paige.navic.reader.ReaderBridgeCommand
import paige.navic.reader.ReaderBridgeDispatchCommand
import paige.navic.reader.ReaderBridgeEvent
import paige.navic.reader.ReaderEngineHostCommand
import paige.navic.reader.ReaderEngineHostEvent
import paige.navic.reader.ReaderEngineRecentCommand
import paige.navic.reader.ReaderJavascriptBridge
import paige.navic.reader.ReaderLocator
import paige.navic.reader.ReaderPublicationCachePathPrefix
import paige.navic.reader.ReaderPublicationKind
import paige.navic.reader.ReaderRawTextProvenanceDescriptor
import paige.navic.reader.ReaderSettings
import paige.navic.reader.ReaderUnboundFoliateSessionId
import paige.navic.reader.ReaderWebCommandDispatchState
import paige.navic.reader.ReaderWebRuntime
import paige.navic.reader.commandsForReadyReaderRuntime
import paige.navic.reader.readerManagedStorageRoot
import paige.navic.reader.readerPageLayoutKey
import paige.navic.reader.readerPageRasterSnapshotKey
import paige.navic.reader.shouldDispatchReaderCommandsToWebRuntime
import paige.navic.util.core.Logger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

private const val ReaderEngineWebViewHostTag = "ReaderEngineWebViewHost"

internal object ReaderEngineLogProjector {
	private const val RedactedConsoleDiagnostic = "[redacted-reader-console]"
	private const val NavicReaderConsolePrefix = "[NavicReader] "
	private val approvedConsoleDiagnostics = setOf(
		"module-loaded",
		"dispatch",
		"post",
		"bridge-unavailable",
		"post-failed",
		"reportError"
	)
	private val approvedLocationOutcome =
		Regex("^(location-snapshot(:missing)?|location-(start|changed|liveness):[a-z-]{1,48})$")
	private val approvedWordSyncAnchorRejection = Regex("^wordsync-anchor-reject:[a-z-]{1,40}$")
	private val approvedWordSyncAnchorGeometry = Regex("^wordsync-anchor-geometry:[0-9,;|\\-]{1,400}$")
	private val approvedWordSyncSegment = Regex("^wordsync-segment:-?[0-9]{1,9}(,-?[0-9]{1,12}){4,5}$")
	private val approvedWordSyncPaintProbe = Regex("^wordsync-paint-probe:-?[0-9]{1,9}(,-?[0-9]{1,12}){18}$")
	private val approvedWordSyncProgressDegraded =
		Regex("^wordsync-progress-degraded:progress-(outside-visible-page|paint-rejected)(,-?[0-9]{1,12}){6}$")
	private val approvedWordSyncRelayoutAnchor = Regex("^wordsync-relayout-anchor:[01](,[01]){3}$")
	private val approvedRelayoutReadingAnchor = Regex("^relayout-reading-anchor:[01],[01]$")
	private val approvedProvenanceTiming = Regex("^provenance-timing:[0-9]{1,9}(,[0-9]{1,7}){6}$")
	private val approvedViewportLayout =
		Regex("^viewport-layout:[a-z:-]{1,40}(,[0-9]{1,5}x[0-9]{1,5}){1,2}$")

	fun command(dispatch: ReaderBridgeDispatchCommand): String =
		"Dispatching reader engine command: ${dispatch.command.type}"

	fun event(event: ReaderBridgeEvent): String =
		"Reader bridge event: ${event.diagnosticName()}" +
			if (event is ReaderBridgeEvent.RawTextProvenanceStatusChanged) {
				" status=${event.status} reason=${event.reason}"
			} else {
				""
			}

	@Suppress("UNUSED_PARAMETER")
	fun console(level: String, message: String?, sourceId: String?): String {
		val diagnostic = message
			?.takeIf { it.startsWith(NavicReaderConsolePrefix) }
			?.removePrefix(NavicReaderConsolePrefix)
			?.substringBefore(' ')
			?.takeIf {
				it in approvedConsoleDiagnostics ||
					approvedLocationOutcome.matches(it) ||
					approvedWordSyncAnchorRejection.matches(it) ||
					approvedWordSyncAnchorGeometry.matches(it) ||
					approvedWordSyncSegment.matches(it) ||
					approvedWordSyncPaintProbe.matches(it) ||
					approvedWordSyncProgressDegraded.matches(it) ||
					approvedWordSyncRelayoutAnchor.matches(it) ||
					approvedRelayoutReadingAnchor.matches(it) ||
					approvedProvenanceTiming.matches(it) ||
					approvedViewportLayout.matches(it)
			}
			?: RedactedConsoleDiagnostic
		return "Reader console ${level.diagnosticName()}: $diagnostic"
	}

	private fun String.diagnosticName(): String =
		when (this) {
			"TIP", "LOG", "WARNING", "ERROR", "DEBUG" -> this
			else -> "UNKNOWN"
		}

	private fun ReaderBridgeEvent.diagnosticName(): String =
		when (this) {
			ReaderBridgeEvent.Ready -> "ready"
			is ReaderBridgeEvent.CommandAcknowledged -> "commandAck"
			is ReaderBridgeEvent.CommandFailed -> "commandFailed"
			ReaderBridgeEvent.PublicationReady -> "publicationReady"
			ReaderBridgeEvent.CenterTap -> "readerCenterTap"
			is ReaderBridgeEvent.ContentTapHandled -> "contentTapHandled"
			is ReaderBridgeEvent.InternalLinkRequested -> "internalLink"
			is ReaderBridgeEvent.ExternalLink -> "externalLink"
			is ReaderBridgeEvent.LocationChanged -> "locationChanged"
			is ReaderBridgeEvent.DuplicatePageSuspected -> "duplicatePageSuspected"
			is ReaderBridgeEvent.CfiChanged -> "cfiChanged"
			is ReaderBridgeEvent.TocItemChanged -> "tocItemChanged"
			is ReaderBridgeEvent.PaginationProfileStatusChanged -> "paginationProfileStatus"
			is ReaderBridgeEvent.SelectionChanged -> "selectionChanged"
			ReaderBridgeEvent.SelectionCleared -> "selectionCleared"
			is ReaderBridgeEvent.AnnotationClick -> "annotationClick"
			is ReaderBridgeEvent.AnnotationDrawn -> "annotationDrawn"
			is ReaderBridgeEvent.OverlayCreated -> "overlayCreated"
			is ReaderBridgeEvent.LoadDoc -> "loadDoc"
			is ReaderBridgeEvent.FootnoteOpen -> "footnoteOpen"
			ReaderBridgeEvent.FootnoteClose -> "footnoteClose"
			is ReaderBridgeEvent.PullUp -> "pullUp"
			is ReaderBridgeEvent.VisibleTextRange -> "visibleTextRange"
			is ReaderBridgeEvent.TextPoint -> "textPoint"
			is ReaderBridgeEvent.WhispersyncCueMapRendered -> "whispersyncCueMapRendered"
			is ReaderBridgeEvent.WhispersyncCueMapSeekRequested -> "whispersyncCueMapSeekRequested"
			is ReaderBridgeEvent.WhispersyncCueMapHoldOutcome -> "whispersyncCueMapHoldOutcome"
			is ReaderBridgeEvent.RawTextProvenanceStatusChanged -> "rawTextProvenanceStatus"
			is ReaderBridgeEvent.WhispersyncCanonicalPreflightResult -> "whispersyncCanonicalPreflightResult"
			is ReaderBridgeEvent.OverlayFragmentActive -> "overlayFragmentActive"
			is ReaderBridgeEvent.OverlayFragmentInactive -> "overlayFragmentInactive"
			is ReaderBridgeEvent.SearchResults -> "searchResults"
			is ReaderBridgeEvent.Toc -> "toc"
			is ReaderBridgeEvent.Error -> "error"
		}
}

private class ReaderEngineWebView(context: Context) : WebView(context) {
	var windowVisibilityListener: ((Int) -> Unit)? = null

	override fun onWindowVisibilityChanged(visibility: Int) {
		super.onWindowVisibilityChanged(visibility)
		windowVisibilityListener?.invoke(visibility)
	}

	// #75: the reader never takes text input. A dialog's keyboard reaches this edge-to-edge WebView as
	// an IME inset, which shrinks its visual viewport and repaginated the book behind the search dialog.
	override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
		val compat = WindowInsetsCompat.toWindowInsetsCompat(insets, this)
		val ime = WindowInsetsCompat.Type.ime()
		if (!compat.isVisible(ime) && compat.getInsets(ime) == Insets.NONE) {
			return super.onApplyWindowInsets(insets)
		}
		val withoutIme = WindowInsetsCompat.Builder(compat)
			.setInsets(ime, Insets.NONE)
			.setVisible(ime, false)
			.build()
			.toWindowInsets() ?: insets
		return super.onApplyWindowInsets(withoutIme)
	}
}

private class ActiveReaderSettingsWebViewMutation(
	val commandId: String,
	val runtimeGeneration: Int,
	val mutation: ReaderSettingsWebViewMutation
)

private object ReaderWebViewReleaseQueue {
	private val handler = Handler(Looper.getMainLooper())

	fun enqueue(release: () -> Unit) {
		handler.post { release() }
	}
}

@Composable
actual fun ReaderEngineWebViewHost(
	publicationUrl: String,
	title: String,
	kind: ReaderPublicationKind,
	mediaOverlayEnabled: Boolean,
	externalShellCover: Boolean,
	suppressWebShellCover: Boolean,
	nativeShellCoverTint: String?,
	settings: ReaderSettings,
	startCfi: String?,
	startHref: String?,
	startProgress: Double?,
	rawTextProvenanceDescriptors: List<ReaderRawTextProvenanceDescriptor>,
	command: ReaderEngineHostCommand?,
	commandKey: Long,
	recentCommands: List<ReaderEngineRecentCommand>,
	onEvent: (ReaderEngineHostEvent) -> Unit,
	modifier: Modifier
) {
	val context = LocalContext.current
	val readerAssetLoader = remember(context) {
		WebViewAssetLoader.Builder()
			.setDomain(ReaderWebRuntime.AssetLoaderDomain)
			.addPathHandler(
				ReaderWebRuntime.AssetLoaderAssetsPathPrefix,
				WebViewAssetLoader.AssetsPathHandler(context)
			)
			.addPathHandler(
				ReaderPublicationCachePathPrefix,
				WebViewAssetLoader.InternalStoragePathHandler(context, readerManagedStorageRoot(context))
			)
			.build()
	}
	val currentOnEvent by rememberUpdatedState(onEvent)
	val publicationKey = remember(
		publicationUrl,
		mediaOverlayEnabled,
		externalShellCover,
		suppressWebShellCover,
		nativeShellCoverTint,
		startCfi,
		startHref,
		startProgress
	) {
		listOf(
			publicationUrl,
			mediaOverlayEnabled.toString(),
			externalShellCover.toString(),
			suppressWebShellCover.toString(),
			nativeShellCoverTint.orEmpty(),
			startCfi.orEmpty(),
			startHref.orEmpty(),
			startProgress?.toString().orEmpty()
		).joinToString("|")
	}
	val openCommand = remember(
		publicationUrl,
		mediaOverlayEnabled,
		externalShellCover,
		suppressWebShellCover,
		nativeShellCoverTint,
		settings,
		startCfi,
		startHref,
		startProgress
	) {
		ReaderBridgeCommand.OpenPublication(
			url = publicationUrl,
			foliateSessionId = ReaderUnboundFoliateSessionId,
			mediaOverlayEnabled = mediaOverlayEnabled,
			externalShellCover = externalShellCover,
			suppressWebShellCover = suppressWebShellCover,
			nativeShellCoverTint = nativeShellCoverTint,
			startLocator = ReaderLocator(
				cfi = startCfi,
				href = startHref,
				progress = startProgress
			).takeIf { it.cfi != null || it.href != null || it.progress != null },
			settings = settings.copy(nativeTapZones = true)
		)
	}
	val currentPublicationKey by rememberUpdatedState(publicationKey)
	val currentOpenCommand by rememberUpdatedState(openCommand)
	val currentRawTextProvenanceDescriptors by rememberUpdatedState(rawTextProvenanceDescriptors)
	val currentCommands by rememberUpdatedState(command.toReaderBridgeCommandsWithEngineNativeTapZones())
	val currentCommandKey by rememberUpdatedState(commandKey)
	val currentRecentCommands by rememberUpdatedState(recentCommands)
	var webView by remember { mutableStateOf<WebView?>(null) }
	var webViewGeneration by remember { mutableStateOf(0) }
	var commandDispatchState by remember {
		mutableStateOf(ReaderWebCommandDispatchState(hostInstance = ReaderWebHostInstances.incrementAndGet()))
	}
	val settingsMutationRequestSequence = remember { AtomicLong(0L) }
	val settingsVisualStateSequence = remember { AtomicLong(0L) }
	val activeSettingsMutation = remember {
		AtomicReference<ActiveReaderSettingsWebViewMutation?>(null)
	}
	var readerRuntimeReady by remember { mutableStateOf(false) }
	val runtimeRecovery = remember { ReaderEngineRuntimeRecovery() }

	fun restartInterruptedReaderRuntime(
		generation: Int,
		retireGeneration: () -> Boolean
	) {
		if (generation != webViewGeneration || !retireGeneration()) return
		runtimeRecovery.reset()
		readerRuntimeReady = false
		Logger.i(
			ReaderEngineWebViewHostTag,
			"Restarting interrupted reader runtime after window visibility restored"
		)
		webViewGeneration += 1
	}

	fun cancelActiveSettingsMutation(runtimeGeneration: Int? = null) {
		while (true) {
			val active = activeSettingsMutation.get() ?: return
			if (
				runtimeGeneration != null &&
				active.runtimeGeneration != runtimeGeneration
			) return
			if (activeSettingsMutation.compareAndSet(active, null)) {
				active.mutation.cancel()
				return
			}
		}
	}

	fun WebView.dispatchSettingsCommand(
		dispatch: ReaderBridgeDispatchCommand,
		dispatchNext: () -> Unit
	) {
		val targetView = this
		val expectedGeneration = webViewGeneration
		fun rejectHandoff(reason: String) {
			// A native refusal will never receive a JavaScript acknowledgement.
			targetView.post {
				if (expectedGeneration != webViewGeneration || webView !== targetView) return@post
				val next = commandDispatchState.rejectSettingsHandoff(dispatch.id, expectedGeneration)
				if (next == commandDispatchState) return@post
				commandDispatchState = next
				Logger.w(ReaderEngineWebViewHostTag, reason)
				dispatchNext()
			}
		}
		val ownershipHost = findReaderSettingsWebViewMutationHost()
		if (ownershipHost == null) {
			rejectHandoff("Reader settings mutation has no foreground ownership host")
			return
		}
		val requestId = settingsMutationRequestSequence.incrementAndGet()
		ownershipHost.acquireSettingsMutation(requestId) { readiness ->
			when (readiness) {
				is ReaderSettingsWebViewMutationReadiness.Ready -> {
					if (
						expectedGeneration != webViewGeneration ||
						webView !== targetView ||
						commandDispatchState.acknowledgedCommand(dispatch.id) !=
							dispatch.command
					) {
						readiness.mutation.cancel()
						return@acquireSettingsMutation
					}
					val active = ActiveReaderSettingsWebViewMutation(
						commandId = dispatch.id,
						runtimeGeneration = expectedGeneration,
						mutation = readiness.mutation
					)
					if (!activeSettingsMutation.compareAndSet(null, active)) {
						readiness.mutation.cancel()
						rejectHandoff("Another reader settings mutation still owns the foreground WebView")
						return@acquireSettingsMutation
					}
					Logger.i(
						ReaderEngineWebViewHostTag,
						ReaderEngineLogProjector.command(dispatch)
					)
					evaluateJavascript(
						ReaderWebRuntime.commandScript(dispatch),
						null
					)
				}
				is ReaderSettingsWebViewMutationReadiness.Rejected -> {
					rejectHandoff("Reader settings mutation foreground ownership was rejected: ${readiness.readiness}")
				}
			}
		}
	}

	fun WebView.dispatchReadyReaderCommands() {
		if (
			!shouldDispatchReaderCommandsToWebRuntime(
				runtimeReady = readerRuntimeReady,
				currentUrl = url,
				entrypointUrl = ReaderWebRuntime.entrypointUrl
			)
		) {
			Logger.i(
				ReaderEngineWebViewHostTag,
				"Skipping reader command dispatch: ready=$readerRuntimeReady url=${url?.engineUrlLabel().orEmpty()}"
			)
			return
		}
		val step = commandDispatchState.commandsForReadyReaderRuntime(
			runtimeGeneration = webViewGeneration,
			publicationKey = currentPublicationKey,
			openCommand = currentOpenCommand,
			commands = currentCommands,
			commandKey = currentCommandKey,
			recentCommands = currentRecentCommands.map { it.key to it.command.command.withEngineNativeTapZones() },
			rawTextProvenanceDescriptors = currentRawTextProvenanceDescriptors
		)
		commandDispatchState = step.state
		step.commands.forEach { dispatch ->
			if (dispatch.command is ReaderBridgeCommand.ApplySettings) {
				dispatchSettingsCommand(dispatch) { dispatchReadyReaderCommands() }
			} else {
				Logger.i(
					ReaderEngineWebViewHostTag,
					ReaderEngineLogProjector.command(dispatch)
				)
				val script = if (dispatch.command.isReaderJump()) {
					findReaderJumpObserver()?.onReaderJumpDispatched()
					ReaderWebRuntime.explicitJumpScript(dispatch)
				} else ReaderWebRuntime.commandScript(dispatch)
				evaluateJavascript(script, null)
			}
		}
	}

	fun WebView.commitSettingsPresentation(
		settings: ReaderSettings,
		active: ActiveReaderSettingsWebViewMutation
	) {
		val sequence = settingsVisualStateSequence.incrementAndGet()
		val expectedGeneration = webViewGeneration
		val targetView = this
		postVisualStateCallback(
			sequence,
			object : WebView.VisualStateCallback() {
				override fun onComplete(requestId: Long) {
					val mutation = active.mutation
					if (
						settingsVisualStateSequence.get() != sequence ||
						expectedGeneration != webViewGeneration ||
						webView !== targetView ||
						activeSettingsMutation.get() !== active ||
						!mutation.isCurrent()
					) {
						if (activeSettingsMutation.compareAndSet(active, null)) {
							mutation.cancel()
						}
						return
					}
					val snapshotKey = settings.readerPageRasterSnapshotKey()
					if (
						!activeSettingsMutation.compareAndSet(active, null) ||
						!mutation.commit(snapshotKey, settings.readerPageLayoutKey())
					) {
						mutation.cancel()
						return
					}
					commandDispatchState =
						commandDispatchState.acknowledge(active.commandId)
					currentOnEvent(
						ReaderEngineHostEvent.SettingsPresentationCommitted(
							snapshotKey
						)
					)
					dispatchReadyReaderCommands()
				}
			}
		)
	}

	fun handleReaderBridgeEvent(event: ReaderBridgeEvent) {
		Logger.i(ReaderEngineWebViewHostTag, ReaderEngineLogProjector.event(event))
		when (event) {
			ReaderBridgeEvent.Ready -> {
				runtimeRecovery.onRuntimeReady()
				readerRuntimeReady = true
				webView?.dispatchReadyReaderCommands()
			}
			is ReaderBridgeEvent.CommandAcknowledged -> {
				val acknowledged = commandDispatchState.acknowledgedCommand(event.commandId)
				val targetView = webView
				if (acknowledged is ReaderBridgeCommand.ApplySettings) {
					val active = activeSettingsMutation.get()
						?.takeIf { it.commandId == event.commandId }
					if (targetView != null && active != null) {
						targetView.commitSettingsPresentation(
							acknowledged.settings,
							active
						)
					}
				} else {
					commandDispatchState =
						commandDispatchState.acknowledge(event.commandId)
					targetView?.dispatchReadyReaderCommands()
				}
				return
			}
			is ReaderBridgeEvent.CommandFailed -> {
				val failed = commandDispatchState.acknowledgedCommand(event.commandId)
					?: return
				if (failed is ReaderBridgeCommand.OpenPublication) {
					// A failed open (missing input, unreadable or unreachable EPUB) was already
					// surfaced as a reader error and would fail again in a rebuilt WebView, so it
					// is retired as terminal instead of restarting the runtime.
					commandDispatchState = commandDispatchState.acknowledge(event.commandId)
					return
				}
				if (failed is ReaderBridgeCommand.ApplySettings) {
					val active = activeSettingsMutation.get()
						?.takeIf { it.commandId == event.commandId }
					if (
						active != null &&
						activeSettingsMutation.compareAndSet(active, null)
					) {
						active.mutation.cancel()
					}
				}
				runtimeRecovery.reset()
				readerRuntimeReady = false
				if (webView != null) webViewGeneration += 1
				return
			}
			is ReaderBridgeEvent.LocationChanged -> {
				commandDispatchState = commandDispatchState.observeLocator(event.locator)
			}
			else -> Unit
		}
		currentOnEvent(ReaderEngineHostEvent.FoliateBridge(event))
	}

	key(webViewGeneration) {
		val generation = webViewGeneration
		val generationDisposed = remember(generation) { AtomicBoolean(false) }
		val generationReleased = remember(generation) { AtomicBoolean(false) }
		val generationWebView = remember(generation) { AtomicReference<WebView?>(null) }
		val bridge = remember(generation) {
			ReaderJavascriptBridge(
				onEvent = bridgeEvent@{ event ->
					val targetView = generationWebView.get() ?: return@bridgeEvent
					targetView.post {
						if (
							!generationDisposed.get() &&
							generation == webViewGeneration &&
							webView === targetView
						) {
							handleReaderBridgeEvent(event)
						}
					}
				}
			)
		}
		val retireGeneration: () -> Boolean = {
			if (generationDisposed.compareAndSet(false, true)) {
				bridge.deactivate()
				cancelActiveSettingsMutation(generation)
				true
			} else {
				false
			}
		}
		val releaseGeneration: (WebView?) -> Boolean = { requestedView ->
			retireGeneration()
			if (!generationReleased.compareAndSet(false, true)) {
				false
			} else {
				val targetView = generationWebView.getAndSet(null) ?: requestedView
				targetView?.removeJavascriptInterface(ReaderWebRuntime.AndroidBridgeName)
				if (webView === targetView) webView = null
				targetView?.destroy()
				true
			}
		}

		val runtimeStartGate = remember(generation) { ReaderEngineRuntimeStartGate() }
		fun WebView.startReaderRuntimeIfVisible() {
			if (
				generationDisposed.get() ||
				generation != webViewGeneration ||
				webView !== this ||
				!runtimeStartGate.startIfVisible(windowVisibility == View.VISIBLE)
			) return
			runtimeRecovery.onRuntimeLoadStarted()
			ReaderWebRuntime.configure(
				this,
				bridge,
				enableDebugging = settings.webContentsDebuggingEnabled == true
			)
		}

		DisposableEffect(bridge, generation) {
			onDispose {
				retireGeneration()
			}
		}

		AndroidView(
			modifier = modifier,
			factory = {
				ReaderEngineWebView(context).apply {
					webView = this
					generationWebView.set(this)
					windowVisibilityListener = { visibility ->
						val visible = visibility == View.VISIBLE
						if (runtimeRecovery.onWindowVisibilityChanged(visible)) {
							restartInterruptedReaderRuntime(
								generation = generation,
								retireGeneration = retireGeneration
							)
						} else if (visible) {
							startReaderRuntimeIfVisible()
						}
					}
					isLongClickable = false
					setOnLongClickListener {
						Logger.i(
							ReaderEngineWebViewHostTag,
							"Reader WebView native long-click suppressed; native frame owns selection actions"
						)
						true
					}
					webChromeClient = object : WebChromeClient() {
						override fun onConsoleMessage(message: ConsoleMessage): Boolean {
							val logMessage = ReaderEngineLogProjector.console(
								level = message.messageLevel().name,
								message = message.message(),
								sourceId = message.sourceId()
							)
							when (message.messageLevel()) {
								ConsoleMessage.MessageLevel.ERROR -> Logger.e(ReaderEngineWebViewHostTag, logMessage)
								ConsoleMessage.MessageLevel.WARNING -> Logger.w(ReaderEngineWebViewHostTag, logMessage)
								else -> Logger.i(ReaderEngineWebViewHostTag, logMessage)
							}
							return true
						}
					}
					webViewClient = object : WebViewClient() {
						override fun shouldInterceptRequest(
							view: WebView,
							request: WebResourceRequest
						): WebResourceResponse? =
							readerAssetLoader.shouldInterceptRequest(request.url)
								?: super.shouldInterceptRequest(view, request)

						override fun onPageFinished(view: WebView, url: String?) {
							Logger.i(
								ReaderEngineWebViewHostTag,
								"Reader engine page finished: ${url?.engineUrlLabel().orEmpty()}"
							)
							view.dispatchReadyReaderCommands()
						}

						override fun onReceivedError(
							view: WebView,
							request: WebResourceRequest,
							error: WebResourceError
						) {
							Logger.e(
								ReaderEngineWebViewHostTag,
								"Reader engine WebView error main=${request.isForMainFrame} " +
									"url=${request.url.toString().engineUrlLabel()} " +
									"code=${error.errorCode} description=${error.description}"
							)
						}

						override fun onReceivedHttpError(
							view: WebView,
							request: WebResourceRequest,
							errorResponse: WebResourceResponse
						) {
							Logger.w(
								ReaderEngineWebViewHostTag,
								"Reader engine WebView HTTP error main=${request.isForMainFrame} " +
									"url=${request.url.toString().engineUrlLabel()} " +
									"status=${errorResponse.statusCode} reason=${errorResponse.reasonPhrase}"
							)
						}

						override fun onRenderProcessGone(
							view: WebView,
							detail: RenderProcessGoneDetail
						): Boolean {
							if (
								generationDisposed.get() ||
								generation != webViewGeneration ||
								webView !== view
							) return true
							Logger.e(
								ReaderEngineWebViewHostTag,
								"Reader engine WebView render process gone didCrash=${detail.didCrash()} " +
									"priorityAtExit=${detail.rendererPriorityAtExit()} " +
									"publication=${currentPublicationKey.hashCode()}"
							)
							// The rebuilt generation reopens at the last known locator, so a loss recovers
							// in place. Reporting it would unmount the engine before it can recover.
							val crashLoop = runtimeRecovery.onRendererLost()
							runtimeRecovery.reset()
							readerRuntimeReady = false
							if (crashLoop) {
								currentOnEvent(
									ReaderEngineHostEvent.FoliateBridge(
										ReaderBridgeEvent.Error(
											message = "Reader WebView renderer stopped.",
											code = "webview_render_process_gone"
										)
									)
								)
							}
							if (retireGeneration() && generation == webViewGeneration) {
								webViewGeneration += 1
							}
							return true
						}
					}
					post { startReaderRuntimeIfVisible() }
				}
			},
			onRelease = { view ->
				view.windowVisibilityListener = null
				ReaderWebViewReleaseQueue.enqueue {
					releaseGeneration(view)
				}
			},
			update = { view ->
				view.keepScreenOn = settings.keepScreenOn == true
				ReaderWebRuntime.setWebContentsDebuggingEnabled(settings.webContentsDebuggingEnabled == true)
				if (
					shouldDispatchReaderCommandsToWebRuntime(
						runtimeReady = readerRuntimeReady,
						currentUrl = view.url,
						entrypointUrl = ReaderWebRuntime.entrypointUrl
					)
				) {
					view.dispatchReadyReaderCommands()
				}
			}
		)
	}
}

internal fun ReaderBridgeCommand.isReaderJump(): Boolean =
	this is ReaderBridgeCommand.GoToLocator ||
		this is ReaderBridgeCommand.GoToCfi ||
		this is ReaderBridgeCommand.GoToHref ||
		this is ReaderBridgeCommand.GoToProgress ||
		this is ReaderBridgeCommand.GoToChapterProgress

private fun View.findReaderJumpObserver(): ReaderJumpObserver? {
	var candidate: View? = this
	while (candidate != null) {
		if (candidate is ReaderJumpObserver) return candidate
		candidate = candidate.parent as? View
	}
	return null
}

private fun View.findReaderSettingsWebViewMutationHost():
	ReaderSettingsWebViewMutationHost? {
	var candidate: View? = this
	while (candidate != null) {
		if (candidate is ReaderSettingsWebViewMutationHost) return candidate
		candidate = candidate.parent as? View
	}
	return null
}

private fun ReaderEngineHostCommand?.toReaderBridgeCommandsWithEngineNativeTapZones(): List<ReaderBridgeCommand> =
	when (this) {
		is ReaderEngineHostCommand.FoliateBridge -> listOf(command.withEngineNativeTapZones())
		is ReaderEngineHostCommand.FoliateBridgeSequence -> commands.map { it.withEngineNativeTapZones() }
		null -> emptyList()
	}

private fun ReaderBridgeCommand.withEngineNativeTapZones(): ReaderBridgeCommand =
	when (this) {
		is ReaderBridgeCommand.OpenPublication -> copy(settings = (settings ?: ReaderSettings()).copy(nativeTapZones = true))
		is ReaderBridgeCommand.ApplySettings -> copy(settings = settings.copy(nativeTapZones = true))
		else -> this
	}

private fun String.engineUrlLabel(): String {
	val scheme = substringBefore(":", missingDelimiterValue = "").takeIf { it.isNotBlank() }
	val tail = substringAfterLast('/').take(80)
	return when {
		scheme != null && tail.isNotBlank() -> "$scheme:$tail"
		scheme != null -> scheme
		else -> take(80)
	}
}

private val ReaderWebHostInstances = java.util.concurrent.atomic.AtomicLong(0L)
