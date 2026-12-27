package paige.navic.domain.manager

/** Budget for stream failures while the server's control endpoint still works. */
internal class StreamDownloadRetries {
	private data class Attempt(val generation: Long, val failures: Int)
	private val attempts = mutableMapOf<String, Attempt>()

	fun nextAttemptAt(songId: String, generation: Long, now: Long): Long? {
		val failures = attempts[songId]?.takeIf { it.generation == generation }?.failures ?: 0
		val delay = backoffMillis.getOrNull(failures)
		if (delay == null) {
			attempts.remove(songId)
			return null
		}
		attempts[songId] = Attempt(generation, failures + 1)
		return now + delay
	}

	fun forget(songId: String) { attempts.remove(songId) }
	fun clear() { attempts.clear() }

	private companion object {
		val backoffMillis = listOf(2_000L, 10_000L, 30_000L)
	}
}
