package paige.navic.domain.models

import kotlin.test.Test
import kotlin.test.assertEquals

class PlaylistRemovalPolicyTest {
	private fun removal(stored: List<String>, index: Int, server: List<String>) =
		resolvePlaylistRemoval(PlaylistEntry(stored, index), server)

	@Test
	fun findsTheSelectedSongAfterAnotherClientChangedThePlaylist() =
		assertEquals(PlaylistRemoval.At(0), removal(listOf("a", "b", "c"), 1, listOf("b", "c")))

	@Test
	fun removesTheSelectedCopyOfARepeatedSong() =
		assertEquals(PlaylistRemoval.At(2), removal(listOf("a", "b", "a"), 2, listOf("a", "b", "a")))

	@Test
	fun refusesARepeatedSongInAChangedPlaylist() {
		assertEquals(PlaylistRemoval.Ambiguous, removal(listOf("a", "b", "a"), 2, listOf("a", "b")))
		assertEquals(PlaylistRemoval.Ambiguous, removal(listOf("a", "b", "a"), 2, listOf("x", "a", "b", "a")))
	}

	@Test
	fun doesNothingWhenTheSongIsAlreadyGone() =
		assertEquals(PlaylistRemoval.AlreadyGone, removal(listOf("a", "b"), 1, listOf("a")))
}
