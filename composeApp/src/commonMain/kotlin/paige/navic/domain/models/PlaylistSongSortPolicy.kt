package paige.navic.domain.models

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import navic.composeapp.generated.resources.Res
import navic.composeapp.generated.resources.option_sort_playlist_song_album
import navic.composeapp.generated.resources.option_sort_playlist_song_artist
import navic.composeapp.generated.resources.option_sort_playlist_song_manual
import navic.composeapp.generated.resources.option_sort_playlist_song_title
import navic.composeapp.generated.resources.option_sort_playlist_duration
import org.jetbrains.compose.resources.StringResource

@Immutable
enum class DomainPlaylistSongSortType(val displayName: StringResource) {
	ManualOrder(Res.string.option_sort_playlist_song_manual),
	Title(Res.string.option_sort_playlist_song_title),
	Artist(Res.string.option_sort_playlist_song_artist),
	Album(Res.string.option_sort_playlist_song_album),
	Duration(Res.string.option_sort_playlist_duration)
}

fun playlistSongSortOptions(): ImmutableList<DomainPlaylistSongSortType> =
	persistentListOf(
		DomainPlaylistSongSortType.ManualOrder,
		DomainPlaylistSongSortType.Title,
		DomainPlaylistSongSortType.Artist,
		DomainPlaylistSongSortType.Album,
		DomainPlaylistSongSortType.Duration
	)

fun List<DomainSong>.sortedForPlaylistDetail(
	sortType: DomainPlaylistSongSortType,
	reversed: Boolean
): List<DomainSong> = playlistDetailOrder(sortType, reversed).map(::get)

/** Stored positions in display order; a song can be in a playlist more than once. */
fun List<DomainSong>.playlistDetailOrder(
	sortType: DomainPlaylistSongSortType,
	reversed: Boolean
): List<Int> {
	fun by(vararg selectors: (DomainSong) -> Comparable<*>?): List<Int> {
		val order = compareBy(*selectors)
		return indices.sortedWith { first, second -> order.compare(this[first], this[second]) }
	}
	val sorted = when (sortType) {
		DomainPlaylistSongSortType.ManualOrder -> indices.toList()
		DomainPlaylistSongSortType.Title -> by(
			{ it.title.sortKey() },
			{ it.artistName.sortKey() },
			{ it.albumTitle.sortKey() },
			{ it.id }
		)
		DomainPlaylistSongSortType.Artist -> by(
			{ it.artistName.sortKey() },
			{ it.albumTitle.sortKey() },
			{ it.discNumber ?: Int.MAX_VALUE },
			{ it.trackNumber ?: Int.MAX_VALUE },
			{ it.title.sortKey() },
			{ it.id }
		)
		DomainPlaylistSongSortType.Album -> by(
			{ it.albumTitle.sortKey() },
			{ it.discNumber ?: Int.MAX_VALUE },
			{ it.trackNumber ?: Int.MAX_VALUE },
			{ it.title.sortKey() },
			{ it.id }
		)
		DomainPlaylistSongSortType.Duration -> by(
			{ it.duration },
			{ it.title.sortKey() },
			{ it.id }
		)
	}
	return if (reversed) sorted.reversed() else sorted
}

/** Unique list keys that stay with a song: its id, numbered from the second time it occurs. */
fun occurrenceKeys(ids: List<String>): List<String> {
	val seen = mutableMapOf<String, Int>()
	return ids.map { id ->
		val count = (seen[id] ?: 0) + 1
		seen[id] = count
		if (count == 1) id else "$id#$count"
	}
}

private fun String?.sortKey(): String = orEmpty().lowercase()
