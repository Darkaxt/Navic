package paige.navic.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Source-level guards that lock in performance-critical structure so the regressions
 * targeted by the performance plan cannot silently return. Same idiom as
 * [paige.navic.domain.models.PlaybackArtworkSurfacePolicyTest].
 */
class PerformanceAntiRegressionGuardTest {
	private fun appSource() =
		File("src/commonMain/kotlin/paige/navic/App.kt").readText()

	@Test
	fun entryProviderIsRememberedNotRebuiltEveryRecomposition() {
		val source = appSource()
		assertTrue(
			Regex("""remember\s*\(\s*backStack\.size\s*\)\s*\{[^}]*entryProvider\s*\(""").containsMatchIn(source),
			"App.kt must remember(backStack.size) { entryProvider(backStack) } so the ~57-entry map isn't rebuilt on every recomposition."
		)
		assertFalse(
			"\t\t\t\t\tentryProvider = entryProvider(backStack)," in source,
			"App.kt must not pass an un-remembered entryProvider(backStack) to NavDisplay."
		)
	}

	@Test
	fun songListKeysItemsBySongId() {
		val source = File("src/commonMain/kotlin/paige/navic/ui/screens/song/components/Content.kt").readText()
		assertTrue(
			Regex("""items\s*\(\s*data\s*,\s*key\s*=\s*\{\s*it\.id\s*\}""").containsMatchIn(source),
			"Song list must key items by song id."
		)
	}

	@Test
	fun searchSongResultsAreKeyedById() {
		val source = File("src/commonMain/kotlin/paige/navic/ui/screens/search/SearchScreen.kt").readText()
		assertTrue(
			"key = { songs[it].id }" in source,
			"Search song results must be keyed by song id."
		)
	}

	@Test
	fun songRowsDoNotSubscribeToPlayerUiStatePerRow() {
		listOf(
			"src/commonMain/kotlin/paige/navic/ui/components/common/SongRow.kt",
			"src/commonMain/kotlin/paige/navic/ui/screens/collection/components/SongRow.kt"
		).forEach { path ->
			val source = File(path).readText()
			assertFalse(
				"player.uiState.collectAsState" in source,
				"$path must not subscribe to MediaPlayerViewModel.uiState per row; pass isCurrentTrack/isPlaying from the screen."
			)
		}
	}

	@Test
	fun songSubtitlesAreRememberedNotRebuiltPerRecomposition() {
		listOf(
			"src/commonMain/kotlin/paige/navic/ui/components/common/SongRow.kt",
			"src/commonMain/kotlin/paige/navic/ui/screens/song/components/Item.kt"
		).forEach { path ->
			val source = File(path).readText()
			assertTrue(
				Regex(
					"""val\s+subtitle\s*=\s*remember\s*\([^)]*\)\s*\{\s*buildString\s*\{""",
					RegexOption.DOT_MATCHES_ALL
				).containsMatchIn(source),
				"$path must remember subtitle buildString work so row recomposition does not rebuild unchanged subtitles."
			)
		}
	}

	@Test
	fun refreshViewModelsCancelPreviousCollectorBeforeRelaunch() {
		listOf(
			"src/commonMain/kotlin/paige/navic/ui/screens/artist/viewmodels/ArtistListViewModel.kt",
			"src/commonMain/kotlin/paige/navic/ui/screens/collection/viewmodels/CollectionDetailViewModel.kt",
			"src/commonMain/kotlin/paige/navic/ui/screens/genre/viewmodels/GenreListViewModel.kt",
			"src/commonMain/kotlin/paige/navic/ui/screens/radio/viewmodels/RadioListViewModel.kt"
			// PlaylistListViewModel + SongListViewModel migrated to reactive stateIn caches — no manual collector to cancel.
		).forEach { path ->
			val source = File(path).readText()
			assertTrue(
				Regex("""\w+Job\s*\?\s*\.\s*cancel\s*\(\s*\)""").containsMatchIn(source),
				"$path must cancel its previous refresh Job before relaunching (see AlbumListViewModel)."
			)
		}
	}

	@Test
	fun artistPhotoCacheIsSharedByAnExplicitHotStoreNotCollectedPerRow() {
		val state = File("src/commonMain/kotlin/paige/navic/ui/components/common/PlaybackArtworkState.kt").readText()
		assertTrue(
			"koinInject<ArtistPhotoSnapshotStore>()" in state,
			"Playback artwork must read the shared artist-photo snapshot store."
		)
		val store = File("src/commonMain/kotlin/paige/navic/data/database/ArtistPhotoSnapshotStore.kt").readText()
		assertTrue(
			"stateIn(scope, SharingStarted.Lazily, emptyList())" in store,
			"ArtistPhotoSnapshotStore must expose one shared hot database snapshot."
		)
	}

	@Test
	fun albumCardOnlyCollectsDownloadStatusWhenSelected() {
		val lines = File("src/commonMain/kotlin/paige/navic/ui/screens/album/components/Item.kt").readLines()
		val selectedLine = lines.indexOfFirst { it.contains("if (selected)") }
		val collectLine = lines.indexOfLast { it.contains("getCollectionDownloadStatus") }
		assertTrue(
			selectedLine in 0..<collectLine,
			"Album card must collect getCollectionDownloadStatus only inside the if (selected) branch, not for every card."
		)
	}

	@Test
	fun aurralAlbumDisplayRowsDoNotAppendLocalOnlyRowsWhenRecoveryRowsExist() {
		val source = File("src/commonMain/kotlin/paige/navic/ui/screens/collection/AurralAlbumRecoveryPolicy.kt").readText()
		val body = source
			.substringAfter("fun aurralAlbumDisplayRows(")
			.substringBefore("fun aurralAlbumHeaderActionStatus(")
		assertFalse(
			"localOnlyRows" in body,
			"Aurral album display rows must not append local-only Navidrome rows once Aurral recovery rows exist."
		)
		assertFalse(
			"aurralAlbumLocalOnlyDisplayRows" in source,
			"The old local-only append helper must stay deleted; Aurral owns the canonical album track list."
		)
	}

	@Test
	fun collectionDetailAlbumRowsUseStableKeys() {
		val source = File("src/commonMain/kotlin/paige/navic/ui/screens/collection/CollectionDetailScreen.kt").readText()
		assertTrue(
			"key = { _, row -> aurralAlbumDisplayRowKey(row) }" in source,
			"Aurral album rows must be keyed by canonical row identity, not lazy-list position."
		)
		assertTrue(
			"key = { index, _ -> songKeys[index] }" in source,
			"Plain collection rows must remain keyed by local song id, numbered when a song repeats."
		)
	}

	@Test
	fun coverArtArtGridAreMadeSkippableViaStabilityConfig() {
		val conf = File("stability_config.conf")
		assertTrue(conf.isFile, "composeApp/stability_config.conf must exist to mark Map stable.")
		val text = conf.readText()
		assertTrue("kotlin.collections.Map" in text, "stability config must mark kotlin.collections.Map stable.")
		assertTrue(
			"stabilityConfigurationFile" in File("build.gradle.kts").readText(),
			"build.gradle.kts must wire stabilityConfigurationFile into composeCompiler."
		)
	}

	@Test
	fun miniPlayerDoesNotCollectFullUiState() {
		val source = File("src/commonMain/kotlin/paige/navic/ui/components/layouts/MiniPlayer.kt").readText()
		assertFalse(
			"player.uiState.collectAsState" in source,
			"MiniPlayer must not collect the full player.uiState; use the narrow flows to avoid recomposing on every progress tick."
		)
		assertTrue(
			"player.progressFlow.collectAsState" in source,
			"MiniPlayer progress overlay must isolate progress via progressFlow."
		)
	}

	@Test
	fun nowPlayingRotationsAreReadInTheDrawPhase() {
		listOf(
			"src/commonMain/kotlin/paige/navic/ui/components/common/BlendBackground.kt",
			"src/commonMain/kotlin/paige/navic/ui/screens/nowPlaying/components/Artwork.kt"
		).forEach { path ->
			val source = File(path).readText()
			assertFalse(
				Regex("""\.rotate\(""").containsMatchIn(source),
				"$path must not use Modifier.rotate(state): reading per-frame rotation in composition recomposes every frame (#92)."
			)
			assertTrue("graphicsLayer {" in source, "$path must apply its rotation inside graphicsLayer { rotationZ = ... }.")
		}
	}

	@Test
	fun nowPlayingReadsStarAndRatingOncePerSongNotPerProgressTick() {
		val source = File("src/commonMain/kotlin/paige/navic/ui/screens/nowPlaying/viewmodels/NowPlayingViewModel.kt").readText()
		assertTrue(
			Regex("""if \(resuming \|\| songStateReadFor != song\) \{\s*songStateReadFor = song\s*_songIsStarred\.value = songRepository\.isSongStarred\(song\)""")
				.containsMatchIn(source),
			"NowPlayingViewModel must only query star/rating when the song or visibility changes, not on every progress emission (#92)."
		)
	}

	@Test
	fun playerProgressLoopDoesNotStack() {
		val source = File("src/androidMain/kotlin/paige/navic/shared/AndroidMediaPlayerViewModel.android.kt").readText()
		assertTrue(
			"progressLoopJob = viewModelScope.launchPlaybackProgressLoop(progressLoopJob," in source,
			"startProgressLoop must keep its Job and not start a second loop while one runs (#92)."
		)
	}

	@Test
	fun queueJsonIsEncodedOffTheMainThread() {
		val source = File("src/commonMain/kotlin/paige/navic/shared/MediaPlayer.kt").readText()
		assertTrue(
			"withContext(Dispatchers.Default) { Json.encodeToString(state) }" in source,
			"persistState must encode the queue on Dispatchers.Default (#92)."
		)
	}

	@Test
	fun libraryListFlowsMapOffMainAndOnlySongsDownloadedListObservesDownloads() {
		listOf("SongRepository", "AlbumRepository", "PlaylistRepository").forEach { name ->
			val source = File("src/commonMain/kotlin/paige/navic/domain/repositories/$name.kt").readText()
			assertTrue(
				".flowOn(Dispatchers.Default)\n\t}" in source || ".flowOn(Dispatchers.Default)\n\n" in source,
				"$name list flow must end with flowOn(Dispatchers.Default) so mapping/sorting leaves Main (#92)."
			)
		}
		val songs = File("src/commonMain/kotlin/paige/navic/domain/repositories/SongRepository.kt").readText()
		assertTrue(
			"if (listType == DomainSongListType.Downloaded) downloadDao.getAllDownloads() else flowOf(emptyList())" in songs,
			"songsFlow must only combine the downloads query for the Downloaded list (#92)."
		)
		assertTrue(
			"internal const val DownloadProgressWriteStep = 0.05f" in
				File("src/commonMain/kotlin/paige/navic/domain/manager/DownloadManager.kt").readText(),
			"Download progress must be written in 5% steps (#92)."
		)
	}

	@Test
	fun staticImageLoaderIsSharedSoEachEntryDoesNotBuildAnHttpClient() {
		val source = File("src/commonMain/kotlin/paige/navic/di/SingletonImageLoaderInit.kt").readText()
		assertTrue(
			"sharedStaticImageLoader ?: buildStaticImageLoader(context).also { sharedStaticImageLoader = it }" in source,
			"getStaticImageLoader must reuse one loader; each new loader builds its own Ktor HttpClient (#92 item 12)."
		)
	}

	@Test
	fun musicSearchMapsResultsOffMain() {
		val source = File("src/commonMain/kotlin/paige/navic/domain/repositories/SearchRepository.kt").readText()
		assertTrue("suspend fun searchLocal(query: String): List<Any> = withContext(Dispatchers.Default) {" in source, "Local search must map results off Main (#92 item 9).")
		assertTrue(
			"val results: List<Any> by lazy(LazyThreadSafetyMode.PUBLICATION) {" in File("src/commonMain/kotlin/paige/navic/ui/screens/search/MusicSearchState.kt").readText(),
			"Merged search results must be computed once per state, not on every recomposition (#92 item 9)."
		)
		assertTrue("suspend fun searchRemote(query: String): List<Any> = withContext(Dispatchers.Default) {" in source, "Remote search must map results off Main (#92 item 9).")
		val screen = File("src/commonMain/kotlin/paige/navic/ui/screens/search/SearchScreen.kt").readText()
		assertTrue("private class SearchContentTarget(val state: UiState<List<Any>>)" in screen, "AnimatedContent must not hash the whole result list (#92 item 9).")
		assertTrue("is DomainSong -> \"song:\${item.id}\"" in File("src/commonMain/kotlin/paige/navic/ui/screens/search/MusicSearchState.kt").readText(), "Search merge keys must be cheap strings (#92 item 9).")
	}

	@Test
	fun alwaysVisiblePlayerReadersDoNotRecomposeOnProgressTicks() {
		val bar = File("src/commonMain/kotlin/paige/navic/ui/components/layouts/RootBottomBar.kt").readText()
		val scene = File("src/commonMain/kotlin/paige/navic/ui/navigation/NowPlayingScene.kt").readText()
		for ((name, source) in listOf("RootBottomBar" to bar, "NowPlayingScene" to scene)) {
			assertFalse("val playerState by player.uiState.collectAsState()" in source, "$name must not read the whole player state; it changes every 200 ms (#92 item 4).")
		}
		assertTrue("derivedStateOf { playerState.value.currentSong != null }" in bar, "The bottom bar must only react to playback starting or stopping (#92 item 4).")
	}
}
