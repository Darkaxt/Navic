package paige.navic.shared

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackProgressLoopTest {
	@Test
	fun quickPauseAndResumeKeepsOneLoop() = runTest {
		var playing = true
		var ticks = 0
		val first = backgroundScope.launchPlaybackProgressLoop(null, { playing }) { ticks++ }
		runCurrent()
		playing = false
		playing = true // resumed before the loop's next check
		val second = backgroundScope.launchPlaybackProgressLoop(first, { playing }) { ticks++ }
		assertSame(first, second)
		advanceTimeBy(1_000)
		runCurrent()
		// One loop at 200 ms: ticks at 0, 200, 400, 600, 800, 1000.
		assertEquals(6, ticks)
	}

	@Test
	fun aStoppedLoopIsReplaced() = runTest {
		var playing = true
		val first = backgroundScope.launchPlaybackProgressLoop(null, { playing }) {}
		runCurrent()
		playing = false
		advanceTimeBy(300)
		runCurrent()
		assertFalse(first.isActive)
		playing = true
		val second = backgroundScope.launchPlaybackProgressLoop(first, { playing }) {}
		assertNotSame(first, second)
	}
}
