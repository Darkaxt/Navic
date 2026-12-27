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
internal class BinderyReadingProgressSync(
	private val apiClient: BinderyApiClient,
	private val currentTimeMillis: () -> Long
) {
	private data class Key(val baseUrl: String, val bookId: String, val alias: String?)

	/** The server position last seen, and, when it may be another device's, since when this device knows it. */
	private class Known(val saved: BinderyReadingProgress, val foreignSinceMillis: Long? = null) {
		val updatedAt: String get() = saved.updatedAt.orEmpty()
	}

	private val uploads = Mutex()
	private val known = MutableStateFlow<Map<Key, Known>>(emptyMap())

	/** Uploads that got no answer: Bindery may hold any of them. Guarded by [uploads]. */
	private val unanswered = mutableMapOf<Key, List<BinderyReadingProgress>>()

	suspend fun fetch(
		baseUrl: String,
		headers: Map<String, String>,
		bookId: String,
		alias: String?
	): BinderyReadingProgress {
		val key = Key(baseUrl, bookId, alias)
		val before = known.value[key]
		val saved = apiClient.fetchReadingProgress(baseUrl, headers, bookId, alias)
		// An upload answered meanwhile knows a later position than this read.
		if (before == null || before.updatedAt != saved.updatedAt.orEmpty()) {
			val seen = Known(saved, foreignSinceMillis = currentTimeMillis())
			known.update { if (it[key] === before) it + (key to seen) else it }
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
			if (isOutdated(known.value[key], progress, earlier)) {
				Logger.i(TAG, "Dropped a waiting position of book ${progress.bookId}; the server has a newer one")
				return@withContext
			}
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

	/** Read before this device knew of the newer position; naming that one now would let it through. */
	private fun isOutdated(
		current: Known?,
		progress: BinderyReadingProgress,
		earlier: List<BinderyReadingProgress>
	): Boolean {
		val since = current?.foreignSinceMillis ?: return false
		val readAt = progress.updatedAt.readerProgressTimestampMillis() ?: return false
		return readAt < since && current.saved.isNewerThan(progress) && earlier.none(current.saved::isSamePlaceAs)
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
			progress.copy(knownUpdatedAt = known.value[key]?.updatedAt.orEmpty())
		)
		reply.saved?.takeIf { it.updatedAt != null }?.let { saved ->
			val seen = Known(saved, foreignSinceMillis = if (reply.conflict) currentTimeMillis() else null)
			known.update { it + (key to seen) }
		}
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
