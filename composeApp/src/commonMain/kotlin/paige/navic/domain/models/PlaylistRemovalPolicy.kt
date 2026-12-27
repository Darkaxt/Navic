package paige.navic.domain.models

/** One entry of a playlist as the screen knew it: its position in the stored order. */
data class PlaylistEntry(val storedSongIds: List<String>, val index: Int)

sealed interface PlaylistRemoval {
	data class At(val index: Int) : PlaylistRemoval
	data object AlreadyGone : PlaylistRemoval
	data object Ambiguous : PlaylistRemoval
}

/**
 * The server removes playlist entries by position, so the entry selected in a possibly outdated view
 * has to be found again in the server's current order. In a changed playlist that is only certain
 * for a song that occurs once.
 */
fun resolvePlaylistRemoval(entry: PlaylistEntry, serverSongIds: List<String>): PlaylistRemoval {
	val songId = entry.storedSongIds.getOrNull(entry.index) ?: return PlaylistRemoval.Ambiguous
	return when {
		serverSongIds == entry.storedSongIds -> PlaylistRemoval.At(entry.index)
		songId !in serverSongIds -> PlaylistRemoval.AlreadyGone
		serverSongIds.count { it == songId } == 1 && entry.storedSongIds.count { it == songId } == 1 ->
			PlaylistRemoval.At(serverSongIds.indexOf(songId))
		else -> PlaylistRemoval.Ambiguous
	}
}
