package paige.navic.domain.models

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class PlaylistStationPolicyTest {
	@Test
	fun aurralMarkedPlaylistsAreStationsAndHideMarkerForDisplay() {
		val station = playlist(id = "station", name = "[A] Discover")
		val regular = playlist(id = "playlist", name = "Discover")

		assertTrue(station.isStationPlaylist())
		assertFalse(regular.isStationPlaylist())
		assertEquals("Discover", station.stationDisplayName())
		assertEquals("Discover", regular.stationDisplayName())
	}

	@Test
	fun playlistsSplitIntoStationsAndRegularPlaylists() {
		val station = playlist(id = "station", name = "[A] Training")
		val moodMix = moodPlaylist(name = "Sleep Mix")
		val genreMix = genrePlaylist(name = "Electronic_Pop_Indie")
		val regular = playlist(id = "playlist", name = "Training")

		val playlists = listOf(station, moodMix, genreMix, regular)

		assertEquals(listOf(station), playlists.stationPlaylists())
		assertEquals(listOf(moodMix), playlists.moodMixPlaylists())
		assertEquals(listOf(genreMix), playlists.genreMixPlaylists())
		assertEquals(listOf(regular), playlists.userPlaylists())
	}

	@Test
	fun emptyPlaylistsAreHiddenFromEveryDisplayCategory() {
		val playlists = listOf(
			playlist(id = "station", name = "[A] Empty", songCount = 0),
			moodPlaylist(name = "Empty Mix", songCount = 0),
			genrePlaylist(name = "Empty_Genre", songCount = 0),
			playlist(id = "regular", name = "Empty", songCount = 0)
		)

		assertEquals(emptyList(), playlists.stationPlaylists())
		assertEquals(emptyList(), playlists.moodMixPlaylists())
		assertEquals(emptyList(), playlists.genreMixPlaylists())
		assertEquals(emptyList(), playlists.userPlaylists())
	}

	@Test
	fun declaredOrLocallyLoadedSongsKeepPlaylistsVisible() {
		val declared = playlist(id = "declared", name = "Declared", songCount = 2)
		val locallyLoaded = playlist(
			id = "loaded",
			name = "Loaded",
			songCount = 0,
			songs = listOf(song("song-1"))
		)

		assertEquals(listOf(declared, locallyLoaded), listOf(declared, locallyLoaded).userPlaylists())
	}

	@Test
	fun generatedPlaylistsSplitIntoMoodAndGenreMixes() {
		val moodMix = moodPlaylist(name = "Road Trip Mix")
		val genreMix = genrePlaylist(name = "Electronic_Pop_Indie")
		val imported = playlist(id = "imported", name = "Workout Motivation 2017 (Unmixed Workout Music Ideal for Gym)")

		assertTrue(moodMix.isMoodMixPlaylist())
		assertFalse(moodMix.isGenreMixPlaylist())
		assertTrue(genreMix.isGenreMixPlaylist())
		assertFalse(genreMix.isMoodMixPlaylist())
		assertFalse(imported.isMoodMixPlaylist())
		assertFalse(imported.isGenreMixPlaylist())
	}

	@Test
	fun playlistDisplayNameKeepsStationsCleanAndPrettifiesGenreMixes() {
		assertEquals("Discover", playlist(id = "station", name = "[A] Discover").playlistDisplayName())
		assertEquals("Chill", moodPlaylist(name = "Chill Mix").playlistDisplayName())
		assertEquals(
			"Electronic / Pop / Indie",
			genrePlaylist(name = "Electronic_Pop_Indie").playlistDisplayName()
		)
		assertEquals("Training Plan", playlist(id = "manual", name = "Training Plan").playlistDisplayName())
	}

	@Test
	fun genreMixDisplayNameHidesGeneratorMetadata() {
		assertEquals(
			"Electronic / Pop / Rock",
			genrePlaylist(name = "Electronic_Pop_Rock_Medium_Danceable_Party_automatic").playlistDisplayName()
		)
		assertEquals(
			"Electronic / Pop / Indie",
			genrePlaylist(name = "Electronic_Pop_Indie_Medium_Danceable_Party_1_automatic").playlistDisplayName()
		)
	}

	@Test
	fun generatedMixAndFlowPlaylistCoversUseFallbackArtwork() {
		assertEquals(
			null,
			moodPlaylist(name = "Chill Mix", coverArtId = "generated-collage").visiblePlaylistCoverArtId()
		)
		assertEquals(
			null,
			genrePlaylist(name = "Electronic_Pop_Indie", coverArtId = "generated-collage").visiblePlaylistCoverArtId()
		)
		assertEquals(
			"manual-cover",
			playlist(id = "manual", name = "Road Trip", coverArtId = "manual-cover").visiblePlaylistCoverArtId()
		)
		assertEquals(
			null,
			playlist(id = "station", name = "[A] Discover", coverArtId = "station-cover").visiblePlaylistCoverArtId()
		)
	}

	@Test
	fun playlistFallbackKindMatchesGeneratedArtworkType() {
		assertEquals("Mix", moodPlaylist(name = "Chill Mix").playlistFallbackKind())
		assertEquals("Mix", genrePlaylist(name = "Electronic_Pop_Indie").playlistFallbackKind())
		assertEquals("Flow", playlist(id = "station", name = "[A] Discover").playlistFallbackKind())
		assertEquals("Playlist", playlist(id = "manual", name = "Training Plan").playlistFallbackKind())
	}

	@Test
	fun generatedMixArtworkLabelKeepsWholeTermsOnSeparateLines() {
		assertEquals(
			"Electronic\nPop\nRock",
			genrePlaylist(name = "Electronic_Pop_Rock_Medium_Danceable_Party_automatic").playlistArtworkLabel()
		)
		assertEquals(
			"Workout",
			moodPlaylist(name = "Workout Mix").playlistArtworkLabel()
		)
		assertEquals(
			"Discover",
			playlist(id = "station", name = "[A] Discover").playlistArtworkLabel()
		)
		assertEquals(
			"Training Plan",
			playlist(id = "manual", name = "Training Plan").playlistArtworkLabel()
		)
	}

	@Test
	fun playlistDeletionFromDetailIsOfferedForRegularPlaylistsOnly() {
		assertTrue(canDeletePlaylistFromDetail(playlist(id = "playlist", name = "Training")))
		assertFalse(canDeletePlaylistFromDetail(playlist(id = "station", name = "[A] Training")))
		assertFalse(canDeletePlaylistFromDetail(moodPlaylist(name = "Sleep Mix")))
		assertFalse(canDeletePlaylistFromDetail(genrePlaylist(name = "Electronic_Pop_Indie")))
		assertTrue(canDeletePlaylistFromDetail(playlist(id = "readonly", name = "Training").copy(readOnly = true)))
	}

	@Test
	fun navidromeImportedStationsAreRecognisedByTheirNspCommentAndShowTheFileName() {
		val renamed = playlist(
			id = "kpop",
			name = "admin - K-Pop Radar",
			comment = "Auto-imported from '[A] K-Pop Radar.nsp'"
		)
		val plain = playlist(
			id = "discover",
			name = "Discover",
			comment = "Auto-imported from '[A] Discover.nsp'"
		)
		val m3u = playlist(id = "gym", name = "Gym", comment = "Auto-imported from 'Gym.m3u'")
		val nspWithoutMarker = playlist(
			id = "smart",
			name = "Smart",
			comment = "Auto-imported from 'Smart.nsp'"
		)
		val mood = playlist(
			id = "chill",
			name = "Chill Mix",
			comment = "Last curated: 2026-11-18 03:15:02 UTC; unique mood assignment"
		)
		val playlists = listOf(renamed, plain, m3u, nspWithoutMarker, mood)

		assertEquals(listOf(renamed, plain), playlists.stationPlaylists())
		assertEquals(listOf(m3u, nspWithoutMarker), playlists.userPlaylists())
		assertEquals(listOf(mood), playlists.moodMixPlaylists())
		assertEquals("K-Pop Radar", renamed.playlistDisplayName())
		assertEquals("Discover", plain.playlistDisplayName())
		assertEquals("Gym", m3u.playlistDisplayName())
		assertFalse(canDeletePlaylistFromDetail(renamed))
	}

	@Test
	fun ordinaryPlaylistsKeepTheirTitlesCoversAndDeleteActionEvenWithGeneratedLookingNames() {
		val ordinary = listOf(
			playlist(id = "one", name = "Road Trip Mix", coverArtId = "one-cover"),
			playlist(id = "two", name = "Electronic_Pop_Indie", coverArtId = "two-cover", comment = "My own playlist")
		)
		assertEquals(ordinary, ordinary.userPlaylists())
		assertTrue(ordinary.moodMixPlaylists().isEmpty())
		assertTrue(ordinary.genreMixPlaylists().isEmpty())
		for (entry in ordinary) {
			assertEquals(entry.name, entry.playlistDisplayName())
			assertEquals(entry.coverArtId, entry.visiblePlaylistCoverArtId())
			assertTrue(canDeletePlaylistFromDetail(entry))
		}
	}

	private fun moodPlaylist(name: String, coverArtId: String? = null, songCount: Int = 1) = playlist(
		id = "mood", name = name, comment = "Last curated: 2026-11-18 03:15:02 UTC; unique mood assignment",
		coverArtId = coverArtId, songCount = songCount
	)

	private fun genrePlaylist(name: String, coverArtId: String? = null, songCount: Int = 1) = playlist(
		id = "genre", name = name, comment = "Auto-imported from '$name.nsp'",
		coverArtId = coverArtId, songCount = songCount
	)

	private fun playlist(
		id: String,
		name: String,
		comment: String? = null,
		coverArtId: String? = null,
		songCount: Int = 1,
		songs: List<DomainSong> = emptyList()
	) = DomainPlaylist(
		id = id,
		name = name,
		owner = "owner",
		comment = comment,
		coverArtId = coverArtId,
		songCount = songCount,
		duration = 0.seconds,
		createdAt = Instant.DISTANT_PAST,
		modifiedAt = Instant.DISTANT_PAST,
		public = null,
		readOnly = null,
		allowedUsers = emptyList(),
		validUntil = null,
		songs = songs
	)

	private fun song(id: String) = DomainSong(
		id = id,
		title = "Song $id",
		artistName = "Artist",
		artistId = "artist",
		albumTitle = null,
		albumId = null,
		parentId = null,
		comment = null,
		trackNumber = null,
		discNumber = null,
		isrc = emptyList(),
		year = null,
		genre = null,
		genres = emptyList(),
		moods = emptyList(),
		duration = 30.seconds,
		bpm = null,
		contributors = emptyList(),
		playCount = 0,
		userRating = null,
		averageRating = null,
		bitRate = null,
		bitDepth = null,
		sampleRate = null,
		audioChannelCount = null,
		replayGain = null,
		fileSize = 0,
		fileExtension = "mp3",
		mimeType = "audio/mpeg",
		filePath = null,
		starredAt = null,
		coverArtId = null,
		musicBrainzId = null,
		explicitStatus = DomainExplicitStatus.Unknown
	)
}
