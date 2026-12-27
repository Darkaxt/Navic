package paige.navic.util.core

import android.util.Log

actual object Logger {
	private var issueLogSink: ((LoggerEvent) -> Unit)? = null

	actual fun configureIssueLogSink(sink: ((LoggerEvent) -> Unit)?) {
		issueLogSink = sink
	}

	actual fun d(tag: String, msg: String, tr: Throwable?) = log(AppLogLevel.Debug, Log.DEBUG, tag, msg, tr)
	actual fun e(tag: String, msg: String, tr: Throwable?) = log(AppLogLevel.Error, Log.ERROR, tag, msg, tr)
	actual fun i(tag: String, msg: String, tr: Throwable?) = log(AppLogLevel.Info, Log.INFO, tag, msg, tr)
	actual fun w(tag: String, msg: String, tr: Throwable?) = log(AppLogLevel.Warning, Log.WARN, tag, msg, tr)

	private fun log(level: AppLogLevel, priority: Int, tag: String, msg: String, tr: Throwable?) {
		val safeTag = tag.redactLoggedNetworkUrls()
		val safeMessage = msg.redactLoggedNetworkUrls()
		val safeTrace = tr?.stackTraceToString()?.redactLoggedNetworkUrls()
		val text = if (safeTrace == null) safeMessage else "$safeMessage\n$safeTrace"
		runCatching {
			Log.println(priority, safeTag, text)
		}.getOrElse {
			println("${level.shortLabel}/$safeTag: $text")
		}
		runCatching {
			issueLogSink?.invoke(LoggerEvent(level, safeTag, safeMessage, throwableText = safeTrace))
		}
	}
}
