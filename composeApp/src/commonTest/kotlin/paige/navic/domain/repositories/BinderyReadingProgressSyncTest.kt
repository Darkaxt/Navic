package paige.navic.domain.repositories

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import paige.navic.data.remote.bindery.BinderyApiClient
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BinderyReadingProgressSyncTest {
	/** Bindery's rule: only an upload that names the saved position, or repeats it, replaces it. */
	private class Server : BinderyApiClient by FakeBinderyApiClient() {
		var saved: BinderyReadingProgress? = null
		var clock = 1_000L
		var loseNextAnswer = false
		var beforeRead: suspend () -> Unit = {}
		val known = mutableListOf<String?>()

		override suspend fun fetchReadingProgress(
			baseUrl: String,
			requestHeaders: Map<String, String>,
			bookId: String,
			alias: String?
		): BinderyReadingProgress {
			val read = saved ?: BinderyReadingProgress(bookId = bookId)
			beforeRead()
			return read
		}

		override suspend fun putReadingProgress(
			baseUrl: String,
			requestHeaders: Map<String, String>,
			progress: BinderyReadingProgress
		): BinderyProgressReply {
			known += progress.knownUpdatedAt
			val current = saved
			if (current != null && current.updatedAt != progress.knownUpdatedAt && current.textHref != progress.textHref) {
				return BinderyProgressReply(current, conflict = true)
			}
			save(progress)
			if (loseNextAnswer) {
				loseNextAnswer = false
				error("connection lost")
			}
			return BinderyProgressReply(saved)
		}

		fun save(progress: BinderyReadingProgress) {
			clock += 100
			saved = progress.copy(updatedAt = clock.toString(), knownUpdatedAt = null)
		}
	}

	private val server = Server()
	private var deviceClock = 100_000L
	private val sync = BinderyReadingProgressSync(server) { deviceClock }

	private fun page(name: String, at: Long) =
		BinderyReadingProgress(bookId = "7", textHref = name, updatedAt = at.toString())

	private suspend fun upload(name: String, at: Long) = sync.upload("https://b/opds", emptyMap(), page(name, at)) {}

	private suspend fun fetch() = sync.fetch("https://b/opds", emptyMap(), "7", null)

	@Test
	fun consecutiveUploadsFromOneDeviceNeverConflictEvenWithASlowDeviceClock() = runTest {
		fetch()
		upload("3.xhtml", at = 10)
		upload("4.xhtml", at = 11)
		upload("2.xhtml", at = 12)
		assertEquals("2.xhtml", server.saved?.textHref)
		assertEquals(listOf<String?>("", "1100", "1200"), server.known.toList())
	}

	@Test
	fun lateUploadLeavesTheNewerPositionOfAnotherDeviceInPlace() = runTest {
		server.save(page("1.xhtml", at = 0))
		fetch()
		server.clock = 5_000
		server.save(page("9.xhtml", at = 0))
		upload("2.xhtml", at = 2_000)
		assertEquals("9.xhtml", server.saved?.textHref)
		assertEquals(1, server.known.size)
	}

	@Test
	fun everyWaitingUploadGivesWayToTheNewerPositionAndReadingOnStillCounts() = runTest {
		server.save(page("1.xhtml", at = 0))
		fetch()
		server.clock = 50_000
		server.save(page("9.xhtml", at = 0))
		upload("2.xhtml", at = 2_000)
		upload("3.xhtml", at = 3_000)
		assertEquals("9.xhtml", server.saved?.textHref)
		upload("4.xhtml", at = 100_001)
		assertEquals("4.xhtml", server.saved?.textHref)
	}

	@Test
	fun reopeningTheBookDoesNotLetAWaitingOldUploadThrough() = runTest {
		server.clock = 50_000
		server.save(page("9.xhtml", at = 0))
		fetch()
		upload("2.xhtml", at = 2_000)
		assertEquals("9.xhtml", server.saved?.textHref)
		assertEquals(0, server.known.size)
	}

	@Test
	fun readingOnAfterAnotherDeviceSavedReplacesItsPosition() = runTest {
		server.save(page("1.xhtml", at = 0))
		fetch()
		server.save(page("9.xhtml", at = 0))
		upload("2.xhtml", at = 60_000)
		assertEquals("2.xhtml", server.saved?.textHref)
	}

	@Test
	fun withoutAServerReadAnOlderUploadStillCannotReplaceANewerPosition() = runTest {
		server.save(page("9.xhtml", at = 0))
		upload("2.xhtml", at = 500)
		assertEquals("9.xhtml", server.saved?.textHref)
		assertEquals(listOf<String?>(""), server.known.toList())
	}

	@Test
	fun anUploadWhoseAnswerWasLostIsRecognisedAsOurOwn() = runTest {
		fetch()
		server.loseNextAnswer = true
		assertFailsWith<IllegalStateException> { upload("3.xhtml", at = 10) }
		upload("4.xhtml", at = 11)
		assertEquals("4.xhtml", server.saved?.textHref)
	}

	@Test
	fun aSlowReadDoesNotForgetTheUploadAnsweredMeanwhile() = runTest {
		val release = CompletableDeferred<Unit>()
		server.beforeRead = { release.await() }
		val read = async(start = CoroutineStart.UNDISPATCHED) { fetch() }
		upload("3.xhtml", at = 10)
		release.complete(Unit)
		read.await()
		upload("4.xhtml", at = 11)
		assertEquals("4.xhtml", server.saved?.textHref)
		assertEquals("1100", server.known.last())
	}
}
