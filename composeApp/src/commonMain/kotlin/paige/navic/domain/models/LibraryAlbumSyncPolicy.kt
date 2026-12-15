package paige.navic.domain.models

import paige.navic.data.database.Converters
import paige.navic.data.database.entities.AlbumEntity

// #92 F7: the hourly library sync fetched every album (getAlbum per album, 1,646 requests
// and ~38 s against the owner's library) even when nothing had changed. An incremental pass
// re-fetches only albums whose list entry differs from the stored row; new tracks, edits that
// change the album's count/duration/cover, plays, stars and ratings all change that entry.
// Song-level edits that leave the album entry unchanged wait for the daily complete sync.
fun libraryAlbumNeedsFetch(summary: AlbumEntity, stored: AlbumEntity?): Boolean =
	stored == null || summary.asStored(stored) != stored

// The server sends timestamps with nanoseconds but Room keeps milliseconds, and genres
// round-trip through a joined string; compare the summary as it would read back from the DB.
// The album list omits the rating and version that the album detail carries (stored as 0 and
// ""), so those are compared only when the list provides them; a rating changed from another
// client waits for the daily complete sync (ratings made in Navic are written locally).
private val storageConverters = Converters()

private fun AlbumEntity.asStored(stored: AlbumEntity): AlbumEntity = with(storageConverters) {
	copy(
		userRating = userRating ?: stored.userRating,
		version = version ?: stored.version,
		musicBrainzId = musicBrainzId ?: stored.musicBrainzId,
		genres = toStringList(fromStringList(genres)).orEmpty(),
		duration = toDuration(fromDuration(duration)),
		createdAt = toInstant(fromInstant(createdAt)) ?: createdAt,
		starredAt = toInstant(fromInstant(starredAt)),
		lastPlayedAt = toInstant(fromInstant(lastPlayedAt))
	)
}

// Names the fields that made an incremental pass re-fetch an album, for the sync log.
fun libraryAlbumChangedFields(summary: AlbumEntity, stored: AlbumEntity?): List<String> {
	if (stored == null) return listOf("new")
	val s = summary.asStored(stored)
	return listOfNotNull(
		"name".takeIf { s.name != stored.name },
		"artistName".takeIf { s.artistName != stored.artistName },
		"artistId".takeIf { s.artistId != stored.artistId },
		"year".takeIf { s.year != stored.year },
		"coverArtId".takeIf { s.coverArtId != stored.coverArtId },
		"genre".takeIf { s.genre != stored.genre },
		"genres".takeIf { s.genres != stored.genres },
		"songCount".takeIf { s.songCount != stored.songCount },
		"duration".takeIf { s.duration != stored.duration },
		"createdAt".takeIf { s.createdAt != stored.createdAt },
		"starredAt".takeIf { s.starredAt != stored.starredAt },
		"lastPlayedAt".takeIf { s.lastPlayedAt != stored.lastPlayedAt },
		"playCount".takeIf { s.playCount != stored.playCount },
		"userRating".takeIf { s.userRating != stored.userRating },
		"version".takeIf { s.version != stored.version },
		"musicBrainzId".takeIf { s.musicBrainzId != stored.musicBrainzId }
	)
}
