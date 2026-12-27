package paige.navic.domain.repositories

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import paige.navic.data.remote.bindery.BinderyApiClient
import paige.navic.reader.readerProgressTimestampMillis
import paige.navic.util.core.Logger

private const val TAG = "BinderyReadingProgressSync"
private const val MaxUnansweredUploads = 20

/**
 * Uploads reading positions in event order without replacing a newer one from another device.
 *
 * Each upload names the server position this device last saw. When Bindery holds a different one it answers
 * with that position, and the reader's usual rule decides: the newer of the two stays.
 */
internal class BinderyReadingProgressSync(private val apiClient: BinderyApiClient) {
	private data class Key(val baseUrl: String, val bookId: String, val alias: String?)

	private val uploads = Mutex()
	private val knownUpdatedAt = MutableStateFlow<Map<Key, String>>(emptyMap())

	/** Uploads that got no answer: Bindery may hold any of them. Guarded by [uploads]. */
	private val unanswered = mutableMapOf<Key, List<BinderyReadingProgress>>()

	suspend fun fetch(
		baseUrl: String,
		headers: Map<String, String>,
		bookId: String,
		alias: String?
	): BinderyReadingProgress {
		val key = Key(baseUrl, bookId, alias)
		val before = knownUpdatedAt.value[key]
		val saved = apiClient.fetchReadingProgress(baseUrl, headers, bookId, alias)
		// An upload answered meanwhile knows a later position than this read.
		knownUpdatedAt.update { known ->
			if (known[key] == before) known + (key to saved.updatedAt.orEmpty()) else known
		}
		return saved
	}

	suspend fun upload(
		baseUrl: String,
		headers: Map<String, String>,
		progress: BinderyReadingProgress,
		onAnswered: suspend () -> Unit
	) = uploads.withLock {
		withContext(Dispatchers.IO) {
			val key = Key(baseUrl, progress.bookId, progress.alias)
			val earlier = unanswered[key].orEmpty()
			unanswered[key] = (earlier + progress).takeLast(MaxUnansweredUploads)

			val first = send(baseUrl, headers, key, progress)
			val saved = first.saved
			val settled = if (first.conflict && saved != null &&
				(earlier.any(saved::isSamePlaceAs) || !saved.isNewerThan(progress))
			) {
				send(baseUrl, headers, key, progress)
			} else {
				first
			}
			unanswered.remove(key)
			if (settled.conflict) Logger.i(TAG, "Kept the newer server position of book ${progress.bookId}")
			onAnswered()
		}
	}

	private suspend fun send(
		baseUrl: String,
		headers: Map<String, String>,
		key: Key,
		progress: BinderyReadingProgress
	): BinderyProgressReply {
		val reply = apiClient.putReadingProgress(
			baseUrl,
			headers,
			progress.copy(knownUpdatedAt = knownUpdatedAt.value[key].orEmpty())
		)
		reply.saved?.updatedAt?.let { updatedAt -> knownUpdatedAt.update { it + (key to updatedAt) } }
		return reply
	}
}

private fun BinderyReadingProgress.isNewerThan(other: BinderyReadingProgress): Boolean {
	val mine = updatedAt.readerProgressTimestampMillis() ?: return false
	val theirs = other.updatedAt.readerProgressTimestampMillis() ?: return false
	return mine > theirs
}

private fun BinderyReadingProgress.isSamePlaceAs(other: BinderyReadingProgress): Boolean =
	resourceKey == other.resourceKey && textHref == other.textHref && cfi == other.cfi &&
		fragmentId == other.fragmentId && progressFraction == other.progressFraction &&
		(positionMs ?: 0L) == (other.positionMs ?: 0L)
