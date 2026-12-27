package paige.navic.domain.models

import kotlin.test.Test
import kotlin.test.assertEquals

class PlaylistRemovalPolicyTest {
	@Test
	fun findsTheSelectedSongAfterAnotherClientChangedThePlaylist() = assertEquals(
		PlaylistRemoval.At(0),
		resolvePlaylistRemoval(listOf("a", "b", "c"), 1, listOf("b", "c"))
	)

	@Test
	fun removesTheSelectedCopyOfARepeatedSong() = assertEquals(
		PlaylistRemoval.At(3),
		resolvePlaylistRemoval(listOf("a", "b", "a"), 2, listOf("x", "a", "b", "a"))
	)

	@Test
	fun refusesWhenTheNumberOfCopiesChanged() = assertEquals(
		PlaylistRemoval.Ambiguous,
		resolvePlaylistRemoval(listOf("a", "b", "a"), 2, listOf("a", "b"))
	)

	@Test
	fun aSortedViewStillRemovesTheSongTheUserPicked() {
		assertEquals(2, storedPlaylistIndex(listOf("c", "b", "a"), "a", shownIndex = 0))
		assertEquals(2, storedPlaylistIndex(listOf("a", "b", "a"), "a", shownIndex = 2))
		assertEquals(null, storedPlaylistIndex(listOf("c", "b"), "a", shownIndex = 0))
	}

	@Test
	fun doesNothingWhenTheSongIsAlreadyGone() = assertEquals(
		PlaylistRemoval.AlreadyGone,
		resolvePlaylistRemoval(listOf("a", "b"), 1, listOf("a"))
	)
}
