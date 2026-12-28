package paige.navic.reader

import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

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
