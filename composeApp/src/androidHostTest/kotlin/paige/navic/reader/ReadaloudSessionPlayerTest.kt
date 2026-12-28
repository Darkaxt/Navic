package paige.navic.reader

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class ReadaloudSessionPlayerTest {
	private val exo = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()

	@After
	fun release() = exo.release()

	@Test
	fun onlyRequestsFromOutsideTheAppAreToldAndAllReachThePlayer() {
		var external = true
		val told = mutableListOf<ReaderReadaloudPlaybackCommand>()
		val player = readaloudSessionPlayer(exo, { external }, told::add)

		player.play()
		assertTrue(exo.playWhenReady)
		player.pause()
		assertFalse(exo.playWhenReady)
		// Pausing what the reader already paused changes nothing in the player, but it is a request.
		player.playWhenReady = false
		player.stop()
		assertEquals(
			listOf(
				ReaderReadaloudPlaybackCommand.Play,
				ReaderReadaloudPlaybackCommand.Pause,
				ReaderReadaloudPlaybackCommand.Pause,
				ReaderReadaloudPlaybackCommand.StopAndReset
			),
			told
		)

		external = false
		told.clear()
		player.play()
		assertTrue(exo.playWhenReady)
		player.pause()
		assertFalse(exo.playWhenReady)
		assertEquals(emptyList(), told)
	}

	@Test
	fun onlyAStopThePlayerMakesItselfIsAnInterruption() {
		assertTrue(isReadaloudInterruption(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY))
		assertTrue(isReadaloudInterruption(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS))
		// The hold's own pause, and the end of a track.
		assertFalse(isReadaloudInterruption(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST))
		assertFalse(isReadaloudInterruption(false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM))
		assertFalse(isReadaloudInterruption(true, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS))
	}
}
