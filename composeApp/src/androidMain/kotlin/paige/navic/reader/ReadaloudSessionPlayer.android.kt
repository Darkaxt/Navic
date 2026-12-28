package paige.navic.reader

import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/** The player stopped by itself: the headphones were unplugged, or another app took the sound for good. */
internal fun isReadaloudInterruption(playWhenReady: Boolean, reason: Int): Boolean = !playWhenReady &&
	(reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY ||
		reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)

/** The session's player. It tells who pressed Play, Pause or Stop, which the player's state doesn't. */
@OptIn(UnstableApi::class)
internal fun readaloudSessionPlayer(
	player: Player,
	isExternalRequest: () -> Boolean,
	onExternalRequest: (ReaderReadaloudPlaybackCommand) -> Unit
): Player = object : ForwardingPlayer(player) {
	private fun tell(command: ReaderReadaloudPlaybackCommand) {
		if (isExternalRequest()) onExternalRequest(command)
	}

	override fun play() {
		tell(ReaderReadaloudPlaybackCommand.Play)
		super.play()
	}

	override fun pause() {
		tell(ReaderReadaloudPlaybackCommand.Pause)
		super.pause()
	}

	override fun setPlayWhenReady(playWhenReady: Boolean) {
		tell(if (playWhenReady) ReaderReadaloudPlaybackCommand.Play else ReaderReadaloudPlaybackCommand.Pause)
		super.setPlayWhenReady(playWhenReady)
	}

	override fun stop() {
		tell(ReaderReadaloudPlaybackCommand.StopAndReset)
		super.stop()
	}
}
