package paige.navic

import androidx.compose.runtime.derivedStateOf
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.EaseOutQuart
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy.Companion.detailPane
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy.Companion.listPane
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.navigation3.ui.NavDisplay.popTransitionSpec
import androidx.navigation3.ui.NavDisplay.predictivePopTransitionSpec
import androidx.navigation3.ui.NavDisplay.transitionSpec
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import androidx.savedstate.serialization.SavedStateConfiguration
import kotlinx.coroutines.flow.collectLatest
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import org.jetbrains.compose.resources.getString
import org.koin.compose.koinInject
import paige.navic.di.InstallSingletonImageLoaderFactory
import paige.navic.domain.manager.BottomBarScrollManager
import paige.navic.domain.manager.AppLogManager
import paige.navic.domain.manager.DownloadQueueNotificationCoordinator
import paige.navic.domain.manager.PreferenceManager
import paige.navic.domain.manager.SessionManager
import paige.navic.domain.manager.SnackBarManager
import paige.navic.domain.manager.NavidromeAvailabilityManager
import paige.navic.domain.manager.SyncManager
import paige.navic.shared.MediaPlayerViewModel
import paige.navic.ui.components.snackbars.NavicSnackbar
import paige.navic.ui.components.common.PlaybackStartDialog
import paige.navic.ui.components.common.ShakeToSkipEffect
import paige.navic.ui.components.sheets.ChangelogSheet
import paige.navic.ui.components.sheets.shouldRunUpdateCheck
import paige.navic.ui.navigation.BottomSheetSceneStrategy
import paige.navic.ui.navigation.NowPlayingSceneStrategy
import paige.navic.ui.navigation.Screen
import paige.navic.ui.navigation.SearchScope
import paige.navic.ui.navigation.canNavigateBack
import paige.navic.ui.navigation.performNavicBack
import paige.navic.ui.screens.activity.ActivityScreen
import paige.navic.ui.screens.album.AlbumListScreen
import paige.navic.ui.screens.artist.ArtistDetailScreen
import paige.navic.ui.screens.artist.ArtistListScreen
import paige.navic.ui.screens.aurral.AurralArtistScreen
import paige.navic.ui.screens.aurral.AurralDiscoverListScreen
import paige.navic.ui.screens.aurral.AurralHubScreen
import paige.navic.ui.screens.aurral.AurralMissingAlbumScreen
import paige.navic.ui.screens.bindery.BinderyAudiobookPlayerScreen
import paige.navic.ui.screens.bindery.BinderyAudiobookDetailScreen
import paige.navic.ui.screens.bindery.BinderyCatalogScreen
import paige.navic.ui.screens.bindery.BinderyCatalogTab
import paige.navic.ui.screens.bindery.BinderyBookScreen
import paige.navic.ui.screens.bindery.BinderyDetailKind
import paige.navic.ui.screens.bindery.BinderyDetailScreen
import paige.navic.ui.screens.bindery.BinderyFindingScreen
import paige.navic.ui.screens.bindery.BinderyHubScreen
import paige.navic.ui.screens.bindery.BinderySearchScreen
import paige.navic.ui.screens.collection.CollectionDetailScreen
import paige.navic.ui.screens.genre.GenreListScreen
import paige.navic.ui.screens.genre.GenreDetailScreen
import paige.navic.ui.screens.library.LibraryScreen
import paige.navic.ui.screens.login.LoginScreen
import paige.navic.ui.screens.lidaClips.LidaClipPlayerScreen
import paige.navic.ui.screens.lyrics.LyricsScreen
import paige.navic.ui.screens.musicBrainz.MusicBrainzInfoScreen
import paige.navic.ui.screens.nowPlaying.NowPlayingScreen
import paige.navic.ui.screens.nowPlaying.PlaybackSpeedScreen
import paige.navic.ui.screens.playlist.PlaylistListScreen
import paige.navic.ui.navigation.PlaylistListKind
import paige.navic.ui.screens.queue.QueueScreen
import paige.navic.ui.screens.radio.RadioListScreen
import paige.navic.ui.screens.reader.ReaderScreen
import paige.navic.ui.screens.search.SearchScreen
import paige.navic.ui.screens.settings.BottomBarScreen
import paige.navic.ui.screens.settings.FontsScreen
import paige.navic.ui.screens.settings.SettingsAboutScreen
import paige.navic.ui.screens.settings.SettingsAcknowledgementsScreen
import paige.navic.ui.screens.settings.SettingsAurralScreen
import paige.navic.ui.screens.settings.SettingsAppearanceScreen
import paige.navic.ui.screens.settings.SettingsBinderyScreen
import paige.navic.ui.screens.settings.SettingsCustomHeadersScreen
import paige.navic.ui.screens.settings.SettingsDataStorageScreen
import paige.navic.ui.screens.settings.SettingsCacheManagerScreen
import paige.navic.ui.screens.settings.SettingsDeveloperScreen
import paige.navic.ui.screens.settings.SettingsEbooksScreen
import paige.navic.ui.screens.settings.SettingsIntegrationsScreen
import paige.navic.ui.screens.settings.SettingsLastFmScreen
import paige.navic.ui.screens.settings.SettingsLibraryRowsScreen
import paige.navic.ui.screens.settings.SettingsLogsScreen
import paige.navic.ui.screens.settings.SettingsLidaClipsScreen
import paige.navic.ui.screens.settings.SettingsNowPlayingScreen
import paige.navic.ui.screens.settings.SettingsPlaybackScreen
import paige.navic.ui.screens.settings.SettingsScreen
import paige.navic.ui.screens.settings.SettingsStreamingQualityScreen
import paige.navic.ui.screens.settings.SettingsThemesScreen
import paige.navic.ui.screens.share.ShareListScreen
import paige.navic.ui.screens.song.SongDetailScreen
import paige.navic.ui.screens.song.SongListScreen
import paige.navic.ui.screens.starred.StarredScreen
import paige.navic.ui.theme.NavicTheme
import paige.navic.util.core.PlatformContext
import paige.navic.util.core.rememberPlatformContext
import paige.navic.util.ui.Material3Transitions

@OptIn(ExperimentalSerializationApi::class)
private val config = SavedStateConfiguration {
	serializersModule = SerializersModule {
		polymorphic(NavKey::class) {
			subclassesOfSealed<Screen>()
		}
	}
}

val LocalPlatformContext = staticCompositionLocalOf<PlatformContext> { error("no platform context") }
val LocalNavStack = staticCompositionLocalOf<NavBackStack<NavKey>> { error("no backstack") }
val LocalSnackbarState = staticCompositionLocalOf<SnackbarHostState> { error("no snackbar state") }
val LocalUpdateCheckRequester = staticCompositionLocalOf<() -> Unit> { {} }
val LocalSharedTransitionScope =
	staticCompositionLocalOf<SharedTransitionScope> { error("no shared transition scope") }

val LocalBottomBarScrollManager = staticCompositionLocalOf<BottomBarScrollManager> {
	error("No BottomBarScrollManager provided")
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun App(initialScreenOverride: Screen? = null) {
	InstallSingletonImageLoaderFactory()

	val platformContext = rememberPlatformContext()
	val sessionManager = koinInject<SessionManager>()
	val preferenceManager = koinInject<PreferenceManager>()
	val appLogManager = koinInject<AppLogManager>()
	val syncManager = koinInject<SyncManager>()
	val downloadQueueNotificationCoordinator = koinInject<DownloadQueueNotificationCoordinator>()
	val isLoggedIn by sessionManager.isLoggedIn.collectAsStateWithLifecycle()
	val snackBarManager = koinInject<SnackBarManager>()
	val navidromeAvailabilityManager = koinInject<NavidromeAvailabilityManager>()
	val backStack = rememberNavBackStack(
		config, initialScreenOverride ?: if (isLoggedIn) {
			Screen.Library()
		} else {
			Screen.Login
		}
	)
	val snackbarState = remember { SnackbarHostState() }
	var forceUpdateCheckRequests by remember { mutableIntStateOf(0) }

	LaunchedEffect(appLogManager) {
		appLogManager.start()
	}

	LaunchedEffect(isLoggedIn, syncManager, downloadQueueNotificationCoordinator) {
		if (isLoggedIn) {
			syncManager.startPeriodicSync()
			downloadQueueNotificationCoordinator.start()
		}
	}

	LaunchedEffect(snackBarManager) {
		snackBarManager.events.collectLatest { event ->
			snackbarState.showSnackbar(getString(event.resource, *event.args.toTypedArray()))
		}
	}

	LaunchedEffect(navidromeAvailabilityManager, snackBarManager) {
		navidromeAvailabilityManager.state.collect {
			if (navidromeAvailabilityManager.claimConnectionLostNotice()) {
				snackBarManager.notifyConnectionLost()
			}
		}
	}

	val density = LocalDensity.current
	val layoutDirection = LocalLayoutDirection.current
	val scrollManager = remember {
		BottomBarScrollManager(with(density) { 50.dp.toPx() })
	}
	SharedTransitionLayout {
		CompositionLocalProvider(
			LocalPlatformContext provides platformContext,
			LocalNavStack provides backStack,
			LocalSnackbarState provides snackbarState,
			LocalUpdateCheckRequester provides { forceUpdateCheckRequests += 1 },
			LocalSharedTransitionScope provides this@SharedTransitionLayout,
			LocalBottomBarScrollManager provides scrollManager
		) {
			NavicTheme {
				if (isLoggedIn) {
					val player = koinInject<MediaPlayerViewModel>()
					PlaybackStartDialog(player.playbackStartFeedback, onCancel = player::cancelPlaybackStart)
					ShakeToSkipEffect(
						enabled = preferenceManager.shakeToSkip,
						onSkip = player::next
					)
				}
				Scaffold(
					modifier = Modifier.nestedScroll(scrollManager.connection),
					snackbarHost = {
						SnackbarHost(hostState = snackbarState) { snackbarData ->
							NavicSnackbar(snackbarData = snackbarData)
						}
					}
				) { contentPadding ->
					val handleNavicBack = {
						if (!scrollManager.tryHandleBackToTop()) {
							backStack.performNavicBack()
						}
						Unit
					}
					NavigationBackHandler(
						state = rememberNavigationEventState(NavigationEventInfo.None),
						isBackEnabled = scrollManager.isTriggered || canNavigateBack(backStack),
						onBackCompleted = handleNavicBack
					)
					// The reader is edge to edge (#70): with no side cutout inset, its other
					// orientation is exactly the current viewport swapped, so "Both layouts"
					// prepares it without rotating the device.
					val readerOnTop = backStack.lastOrNull() is Screen.Reader
					NavDisplay(
						modifier = Modifier
							.padding(
								start = if (readerOnTop) 0.dp else contentPadding
									.calculateStartPadding(layoutDirection),
								end = if (readerOnTop) 0.dp else contentPadding
									.calculateEndPadding(layoutDirection)
							)
							.fillMaxSize()
							.background(MaterialTheme.colorScheme.surface),
						backStack = backStack,
						sceneStrategies = listOf(
							remember { NowPlayingSceneStrategy() },
							remember { BottomSheetSceneStrategy() },
							rememberListDetailSceneStrategy()
						),
						entryDecorators = listOf(
							rememberSaveableStateHolderNavEntryDecorator(),
							rememberViewModelStoreNavEntryDecorator()
						),
						onBack = {
							handleNavicBack()
						},
						entryProvider = remember(backStack.size) { entryProvider(backStack) },
						transitionSpec = {
							Material3Transitions.SharedXAxisEnterTransition(
								density
							) togetherWith Material3Transitions.SharedXAxisExitTransition(
								density
							)
						},
						popTransitionSpec = {
							Material3Transitions.SharedXAxisPopEnterTransition(
								density
							) togetherWith Material3Transitions.SharedXAxisPopExitTransition(
								density
							)
						},
						predictivePopTransitionSpec = {
							slideInHorizontally(
								animationSpec = tween(300, easing = EaseOutQuart),
								initialOffsetX = { -it }
							) togetherWith slideOutHorizontally(
								animationSpec = tween(300, easing = EaseOutQuart),
								targetOffsetX = { it }
							)
						}
					)
				}
				if (shouldRunUpdateCheck(
						platformName = platformContext.name,
						automaticChecksEnabled = preferenceManager.checkForUpdates,
						forceCheckRequests = forceUpdateCheckRequests
					)
				) {
					ChangelogSheet(updateCheckRequests = forceUpdateCheckRequests)
				}
			}
		}
	}
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class, ExperimentalMaterial3Api::class)
private fun entryProvider(
	backStack: NavBackStack<NavKey>
): (NavKey) -> (NavEntry<NavKey>) {
	val navtabMetadata = if (backStack.size == 1)
		listPane("root") + transitionSpec {
			ContentTransform(fadeIn(), fadeOut())
		} + popTransitionSpec {
			ContentTransform(fadeIn(), fadeOut())
		} + predictivePopTransitionSpec {
			ContentTransform(fadeIn(), fadeOut())
		}
	else listPane("root")
	return androidx.navigation3.runtime.entryProvider {
		// tabs
		entry<Screen.Library>(metadata = navtabMetadata) {
			LibraryScreen()
		}
		entry<Screen.Starred>(metadata = navtabMetadata) {
			StarredScreen()
		}
		entry<Screen.AlbumList>(metadata = navtabMetadata) { key ->
			AlbumListScreen(key.nested, key.listType)
		}
		entry<Screen.PlaylistList>(metadata = navtabMetadata) { key ->
			PlaylistListScreen(
				nested = key.nested,
				kind = if (key.stationsOnly) PlaylistListKind.Stations else key.kind
			)
		}
		entry<Screen.ArtistList>(metadata = navtabMetadata) { key ->
			ArtistListScreen(key.nested, key.listType)
		}
		entry<Screen.Activity>(metadata = navtabMetadata) {
			ActivityScreen()
		}
		entry<Screen.GenreList>(metadata = navtabMetadata) { key ->
			GenreListScreen(key.nested)
		}
		entry<Screen.GenreDetail>(metadata = navtabMetadata) { key ->
			GenreDetailScreen(key.genreName)
		}
		entry<Screen.SongList>(metadata = navtabMetadata) { key ->
			SongListScreen(key.nested, key.artistId, key.artistName, key.listType)
		}

		entry<Screen.RadioList>(metadata = navtabMetadata) { key ->
			RadioListScreen(key.nested)
		}
		entry<Screen.Audiobooks>(metadata = navtabMetadata) {
			BinderyHubScreen()
		}
		entry<Screen.BinderyBooks>(metadata = navtabMetadata) {
			BinderyCatalogScreen(BinderyCatalogTab.Books)
		}
		entry<Screen.BinderyCollections>(metadata = navtabMetadata) {
			BinderyCatalogScreen(BinderyCatalogTab.Collections)
		}
		entry<Screen.BinderyAuthors>(metadata = navtabMetadata) {
			BinderyCatalogScreen(BinderyCatalogTab.Authors)
		}
		entry<Screen.BinderyCatalog>(metadata = navtabMetadata) { key ->
			BinderyCatalogScreen(
				tab = null,
				path = key.path,
				title = key.title
			)
		}
		entry<Screen.BinderyAuthor>(metadata = navtabMetadata) { key ->
			BinderyDetailScreen(
				kind = BinderyDetailKind.Author,
				path = key.path,
				title = key.title
			)
		}
		entry<Screen.BinderyCollection>(metadata = navtabMetadata) { key ->
			BinderyDetailScreen(
				kind = BinderyDetailKind.Collection,
				path = key.path,
				title = key.title
			)
		}
		entry<Screen.BinderyBook>(metadata = navtabMetadata) { key ->
			BinderyBookScreen(
				bookId = key.bookId,
				title = key.title
			)
		}
		entry<Screen.BinderyAudiobookPlayer>(
			metadata = NowPlayingSceneStrategy.bottomSheet(maxWidth = Dp.Unspecified)
		) { key ->
			BinderyAudiobookPlayerScreen(
				bookId = key.bookId,
				title = key.title,
				audiobookId = key.audiobookId
			)
		}
		entry<Screen.BinderyAudiobookDetail>(metadata = navtabMetadata) { key ->
			BinderyAudiobookDetailScreen(
				audiobookId = key.audiobookId,
				title = key.title
			)
		}
		entry<Screen.BinderyFinding>(metadata = navtabMetadata) { key ->
			BinderyFindingScreen(
				path = key.path,
				title = key.title
			)
		}
		// Single-pane in every window size: a list-detail scene change on rotation would move the
		// reader's native host, detaching it and reloading the book behind a dark shield (#50).
		entry<Screen.Reader> { key ->
			ReaderScreen(key)
		}

		// misc
		entry<Screen.Login> {
			LoginScreen()
		}
		entry<Screen.NowPlaying>(
			metadata = NowPlayingSceneStrategy.bottomSheet(maxWidth = Dp.Unspecified)
		) {
			NowPlayingScreen()
		}
		entry<Screen.Lyrics>(metadata = NowPlayingSceneStrategy.bottomSheet(isTransparent = true)) {
			val player = koinInject<MediaPlayerViewModel>()
			val playerState = player.uiState.collectAsState()
			val song by remember { derivedStateOf { playerState.value.currentSong } }
			LyricsScreen(song)
		}
		entry<Screen.MusicBrainzInfo>(metadata = NowPlayingSceneStrategy.bottomSheet(isTransparent = true)) {
			val player = koinInject<MediaPlayerViewModel>()
			val playerState = player.uiState.collectAsState()
			val song by remember { derivedStateOf { playerState.value.currentSong } }
			MusicBrainzInfoScreen(song)
		}
		entry<Screen.Queue>(metadata = BottomSheetSceneStrategy.bottomSheet()) {
			QueueScreen()
		}
		entry<Screen.PlaybackSpeed>(metadata = BottomSheetSceneStrategy.bottomSheet()) {
			PlaybackSpeedScreen()
		}
		entry<Screen.LidaClipPlayer>(
			metadata = NowPlayingSceneStrategy.bottomSheet(maxWidth = Dp.Unspecified)
		) { key ->
			LidaClipPlayerScreen(key.songId)
		}
		entry<Screen.AurralHub> {
			AurralHubScreen()
		}
		entry<Screen.AurralDiscoverList> {
			AurralDiscoverListScreen()
		}
		entry<Screen.AurralDiscoverCollection> { key ->
			AurralDiscoverListScreen(collectionKind = key.kind)
		}
		entry<Screen.AurralDiscoverTag> { key ->
			AurralDiscoverListScreen(tag = key.tag)
		}
		entry<Screen.AurralArtist> { key ->
			AurralArtistScreen(key)
		}
		entry<Screen.AurralMissingAlbum> { key ->
			AurralMissingAlbumScreen(key)
		}
		entry<Screen.CollectionDetail> { key ->
			CollectionDetailScreen(key)
		}
		entry<Screen.SongDetail> { key ->
			SongDetailScreen(key.songId)
		}
		entry<Screen.Search>(metadata = navtabMetadata) { key ->
			when (key.scope) {
				SearchScope.Music -> SearchScreen(
					nested = key.nested,
					initialQuery = key.initialQuery
				)
				SearchScope.Audiobooks -> BinderySearchScreen(
					nested = key.nested,
					initialQuery = key.initialQuery
				)
			}
		}
		entry<Screen.ShareList> {
			ShareListScreen()
		}
		entry<Screen.ArtistDetail> { key ->
			ArtistDetailScreen(key.artist)
		}

		// settings
		entry<Screen.Settings.Root>(metadata = listPane("settings")) {
			SettingsScreen()
		}
		entry<Screen.Settings.Appearance>(metadata = detailPane("settings")) {
			SettingsAppearanceScreen()
		}
		entry<Screen.Settings.Themes>(metadata = detailPane("settings")) {
			SettingsThemesScreen()
		}
		entry<Screen.Settings.LibraryRows>(metadata = detailPane("settings")) {
			SettingsLibraryRowsScreen()
		}
		entry<Screen.Settings.BottomAppBar>(metadata = detailPane("settings")) {
			BottomBarScreen()
		}
		entry<Screen.Settings.NowPlaying>(metadata = detailPane("settings")) {
			SettingsNowPlayingScreen()
		}
		entry<Screen.Settings.Playback>(metadata = detailPane("settings")) {
			SettingsPlaybackScreen()
		}
		entry<Screen.Settings.Ebooks>(metadata = detailPane("settings")) {
			SettingsEbooksScreen()
		}
		entry<Screen.Settings.Developer>(metadata = detailPane("settings")) {
			SettingsDeveloperScreen()
		}
		entry<Screen.Settings.Logs>(metadata = detailPane("settings")) {
			SettingsLogsScreen()
		}
		entry<Screen.Settings.About>(metadata = detailPane("settings")) {
			SettingsAboutScreen()
		}
		entry<Screen.Settings.Acknowledgements>(metadata = detailPane("settings")) {
			SettingsAcknowledgementsScreen()
		}
		entry<Screen.Settings.DataStorage>(metadata = detailPane("settings")) {
			SettingsDataStorageScreen()
		}
		entry<Screen.Settings.CacheManager>(metadata = detailPane("settings")) {
			SettingsCacheManagerScreen()
		}
		entry<Screen.Settings.Integrations>(metadata = detailPane("settings")) {
			SettingsIntegrationsScreen()
		}
		entry<Screen.Settings.LidaClips>(metadata = detailPane("settings")) {
			SettingsLidaClipsScreen()
		}
		entry<Screen.Settings.LastFm>(metadata = detailPane("settings")) {
			SettingsLastFmScreen()
		}
		entry<Screen.Settings.Bindery>(metadata = detailPane("settings")) {
			SettingsBinderyScreen()
		}
		entry<Screen.Settings.Aurral>(metadata = detailPane("settings")) {
			SettingsAurralScreen()
		}
		entry<Screen.Settings.Fonts> {
			FontsScreen()
		}
		entry<Screen.Settings.CustomHeaders> {
			SettingsCustomHeadersScreen()
		}
		entry<Screen.Settings.StreamingQuality> {
			SettingsStreamingQualityScreen()
		}
	}
}
