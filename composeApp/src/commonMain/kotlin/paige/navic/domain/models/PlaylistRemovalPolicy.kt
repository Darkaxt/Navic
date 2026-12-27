package paige.navic.domain.models

sealed interface PlaylistRemoval {
	data class At(val index: Int) : PlaylistRemoval
	data object AlreadyGone : PlaylistRemoval
	data object Ambiguous : PlaylistRemoval
}

/**
 * The server removes playlist entries by position, so the entry selected in a possibly outdated view
 * has to be found again in the server's current order.
 */
fun resolvePlaylistRemoval(
	shownSongIds: List<String>,
	shownIndex: Int,
	serverSongIds: List<String>
): PlaylistRemoval {
	val songId = shownSongIds.getOrNull(shownIndex) ?: return PlaylistRemoval.Ambiguous
	val onServer = serverSongIds.indices.filter { serverSongIds[it] == songId }
	val shown = shownSongIds.indices.filter { shownSongIds[it] == songId }
	return when {
		onServer.isEmpty() -> PlaylistRemoval.AlreadyGone
		onServer.size == shown.size -> PlaylistRemoval.At(onServer[shown.indexOf(shownIndex)])
		else -> PlaylistRemoval.Ambiguous
	}
}

/** Stored position of the song shown at [shownIndex], which differs when the screen sorts the playlist. */
fun storedPlaylistIndex(storedSongIds: List<String>, songId: String, shownIndex: Int): Int? =
	if (storedSongIds.getOrNull(shownIndex) == songId) shownIndex
	else storedSongIds.indexOf(songId).takeIf { it >= 0 }
