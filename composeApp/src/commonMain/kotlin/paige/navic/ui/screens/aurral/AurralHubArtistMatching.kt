package paige.navic.ui.screens.aurral

import androidx.compose.runtime.Immutable
import paige.navic.domain.models.DomainArtist
import paige.navic.domain.repositories.AurralAlbumSearchItem
import paige.navic.domain.repositories.AurralConfirmationQueueItem
import paige.navic.domain.repositories.AurralConfirmationStatus
import paige.navic.domain.repositories.AurralDiscoverArtist
import paige.navic.domain.repositories.AurralDiscoverySummary
import paige.navic.domain.repositories.aurralArtistMonitoringConfirmationItem
import paige.navic.ui.screens.artist.AurralMonitorActionState
import paige.navic.ui.screens.artist.aurralMonitorActionState

@Immutable
data class AurralArtistIdentity(
	val mbid: String,
	val name: String,
	val imageUrl: String? = null
)

fun aurralDiscoverArtistMonitorActionState(
	artist: AurralDiscoverArtist
): AurralMonitorActionState? =
	artist.monitored?.let(::aurralMonitorActionState)

fun aurralDiscoverArtistMonitorActionState(
	artist: AurralDiscoverArtist,
	confirmationQueue: List<AurralConfirmationQueueItem>
): AurralMonitorActionState {
	val confirmation = aurralArtistMonitoringConfirmationItem(confirmationQueue, artist.id)
	return when (confirmation?.status) {
		AurralConfirmationStatus.Pending -> AurralMonitorActionState.PendingConfirmation
		AurralConfirmationStatus.Confirmed -> {
			if (confirmation.expectedMonitored == false) {
				AurralMonitorActionState.NotMonitored
			} else {
				AurralMonitorActionState.Monitored
			}
		}
		AurralConfirmationStatus.Failed, null ->
			artist.monitored?.let(::aurralMonitorActionState)
				?: AurralMonitorActionState.PendingVerification
	}
}

fun aurralMonitorStateForLocalArtist(
	artist: DomainArtist,
	libraryArtists: List<AurralDiscoverArtist>
): AurralMonitorActionState? {
	if (libraryArtists.isEmpty()) return null
	val artistKey = artist.musicBrainzId.normalizedAurralKey()
	val nameKey = artist.name.normalizedAurralName()
	val match = if (artistKey != null) {
		libraryArtists.firstOrNull { it.id.normalizedAurralKey() == artistKey }
	} else {
		libraryArtists.singleOrNull { nameKey != null && it.name.normalizedAurralName() == nameKey }
	}
	return match?.let(::aurralDiscoverArtistMonitorActionState)
}

fun aurralMonitorStateForLocalArtist(
	artist: DomainArtist,
	libraryArtists: List<AurralDiscoverArtist>,
	confirmationQueue: List<AurralConfirmationQueueItem>
): AurralMonitorActionState? {
	val confirmation = aurralArtistMonitoringConfirmationItem(
		queue = confirmationQueue,
		artistMbid = artist.musicBrainzId ?: artist.id
	)
	return when (confirmation?.status) {
		AurralConfirmationStatus.Pending -> AurralMonitorActionState.PendingConfirmation
		AurralConfirmationStatus.Confirmed -> {
			if (confirmation.expectedMonitored == false) {
				AurralMonitorActionState.NotMonitored
			} else {
				AurralMonitorActionState.Monitored
			}
		}
		AurralConfirmationStatus.Failed, null -> aurralMonitorStateForLocalArtist(artist, libraryArtists)
	}
}
fun aurralRecommendedAlbumsForArtist(
	discovery: AurralDiscoverySummary,
	artistMbid: String?,
	artistName: String?,
	limit: Int = 8
): List<AurralAlbumSearchItem> {
	val discovered = discovery.recommendations + discovery.globalTop + discovery.basedOn
	val nameKey = artistName.normalizedAurralName()
	val artistKey = artistMbid.normalizedAurralKey() ?: (
		discovered.filter { nameKey != null && it.name.normalizedAurralName() == nameKey }.map { it.id } +
			discovery.recentReleases.filter { nameKey != null && it.artistName.normalizedAurralName() == nameKey }
				.map { it.artistMbid }
		).mapNotNull { it.normalizedAurralKey() }.distinct().singleOrNull() ?: return emptyList()
	return (
		discovered.filter { it.id.normalizedAurralKey() == artistKey }.flatMap { it.recommendedAlbums } +
			discovery.recentReleases.filter { it.artistMbid.normalizedAurralKey() == artistKey }
		)
		.filter { album ->
			album.id.isNotBlank() &&
				album.title.isNotBlank() &&
				album.artistName.isNotBlank() &&
				album.artistMbid.isNotBlank()
		}
		.distinctBy { it.id.trim().lowercase() }
		.take(limit.coerceAtLeast(0))
}

fun aurralArtistIdentityForLocalArtist(
	discovery: AurralDiscoverySummary,
	artist: DomainArtist
): AurralArtistIdentity? =
	aurralArtistIdentityCandidatesForLocalArtist(discovery, artist).firstOrNull()

fun aurralArtistIdentityCandidatesForLocalArtist(
	discovery: AurralDiscoverySummary,
	artist: DomainArtist
): List<AurralArtistIdentity> {
	val localMbid = artist.musicBrainzId?.trim()?.takeIf { it.isNotEmpty() }
	val localName = artist.name.trim().takeIf { it.isNotEmpty() }
	val localNameKey = localName.normalizedAurralName()
	val discovered = aurralDiscoverArtistsForLocalArtist(discovery)
	if (localMbid != null) {
		val match = discovered.firstOrNull { it.id.normalizedAurralKey() == localMbid.normalizedAurralKey() }
		return listOf(AurralArtistIdentity(localMbid, localName ?: localMbid, match?.imageUrl))
	}
	val match = discovered.singleOrNull {
		localNameKey != null && it.name.normalizedAurralName() == localNameKey
	} ?: return emptyList()
	val mbid = match.id.trim().takeIf { it.isNotEmpty() } ?: return emptyList()
	return listOf(AurralArtistIdentity(mbid, match.name.trim().ifEmpty { localName ?: mbid }, match.imageUrl))
}

fun aurralRecommendedAlbumsForLocalArtist(
	discovery: AurralDiscoverySummary,
	artist: DomainArtist,
	limit: Int = 8
): List<AurralAlbumSearchItem> {
	return aurralRecommendedAlbumsForArtist(
		discovery = discovery,
		artistMbid = artist.musicBrainzId,
		artistName = artist.name,
		limit = limit
	)
}
private fun aurralDiscoverArtistsForLocalArtist(
	discovery: AurralDiscoverySummary
): List<AurralDiscoverArtist> =
	mergeAurralDiscoverArtists(
		discovery.recommendations +
			discovery.recentReleases.mapNotNull { it.toDiscoverArtistRecommendation() } +
			discovery.globalTop +
			discovery.basedOn
	).withLibraryArtistMonitoring(discovery.libraryArtists)
