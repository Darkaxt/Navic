package paige.navic.domain.manager

import paige.navic.data.remote.aurral.aurralBasicAuthHeaders
import paige.navic.data.remote.bindery.configuredBinderyOpdsBaseUrl

import androidx.compose.runtime.mutableIntStateOf

import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import paige.navic.domain.manager.base.BasePreferenceManager
import paige.navic.domain.models.settings.AudioReverbPreset
import paige.navic.domain.models.settings.AutoFillQueueSource
import paige.navic.domain.models.settings.AnimationStyle
import paige.navic.domain.models.settings.ArtworkSourcePriority
import paige.navic.domain.models.settings.BottomBarProfile
import paige.navic.domain.models.settings.BottomBarCollapseMode
import paige.navic.domain.models.settings.BottomBarVisibilityMode
import paige.navic.domain.models.settings.CoverArtQuality
import paige.navic.domain.models.settings.CoverArtShape
import paige.navic.domain.models.DefaultNowPlayingBackgroundBlurDp
import paige.navic.domain.models.DefaultNowPlayingBackgroundDimPercent
import paige.navic.domain.models.DefaultLidaClipsVideoCacheSizeMb
import paige.navic.domain.models.DefaultImageCacheSizeMb
import paige.navic.domain.models.DefaultMusicBrainzCacheMaxSongs
import paige.navic.domain.models.DefaultPagePreviewCacheSizeMb
import paige.navic.domain.models.DefaultStreamedSongCacheSizeMb
import paige.navic.domain.models.BinderyDefaultBookGridColumns
import paige.navic.domain.models.IntegrationService
import paige.navic.domain.models.QuickPicksDefaultSize
import paige.navic.domain.models.integrationAttemptFailedServices
import paige.navic.domain.models.markIntegrationServiceAvailable as markIntegrationServiceAvailableJson
import paige.navic.domain.models.markIntegrationServiceDown as markIntegrationServiceDownJson
import paige.navic.domain.models.settings.FontOption
import paige.navic.domain.models.settings.GridSize
import paige.navic.domain.models.settings.LidaClipsBackgroundVideoMode
import paige.navic.domain.models.settings.LidaClipsVideoFitMode
import paige.navic.domain.models.settings.LyricsAlignment
import paige.navic.domain.models.settings.LyricsFontSize
import paige.navic.domain.models.settings.MarqueeSpeed
import paige.navic.domain.models.settings.MediaNotificationAction
import paige.navic.domain.models.settings.MiniPlayerProgressStyle
import paige.navic.domain.models.settings.MiniPlayerStyle
import paige.navic.domain.models.settings.NavigationBarLabelVisibility
import paige.navic.domain.models.settings.NavigationBarStyle
import paige.navic.domain.models.settings.NowPlayingArtworkSize
import paige.navic.domain.models.settings.NowPlayingArtworkTapAction
import paige.navic.domain.models.settings.NowPlayingBackgroundStyle
import paige.navic.domain.models.settings.NowPlayingInfoStyle
import paige.navic.domain.models.settings.NowPlayingProgressWidth
import paige.navic.domain.models.settings.NowPlayingScreenOnMode
import paige.navic.domain.models.settings.NowPlayingSliderStyle
import paige.navic.domain.models.settings.NowPlayingTechnicalInfoStyle
import paige.navic.domain.models.settings.OfflineMode
import paige.navic.domain.models.settings.QueueSwipeAction
import paige.navic.domain.models.settings.ReplayGainMode
import paige.navic.domain.models.settings.SongSwipeAction
import paige.navic.domain.models.settings.StreamingQuality
import paige.navic.domain.models.settings.Theme
import paige.navic.domain.models.settings.ThemeMode
import paige.navic.domain.models.settings.ToolbarPosition
import paige.navic.domain.models.DefaultMaxConcurrentDownloads
import paige.navic.domain.models.DomainGenreListType
import com.russhwolf.settings.Settings as KmpSettings
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

class PreferenceManager(
	settings: KmpSettings,
	private val credentialStore: CredentialStore = SettingsCredentialStore(settings)
) : BasePreferenceManager(settings) {
	var font by preference(FontOption.GoogleSans)
	var fontPath by preference("")
	var animationStyle by preference(AnimationStyle.Expressive)
	var nowPlayingBackgroundStyle by preference(NowPlayingBackgroundStyle.Dynamic)
	var nowPlayingBackgroundBlurDp by preference(DefaultNowPlayingBackgroundBlurDp)
	var nowPlayingBackgroundDimPercent by preference(DefaultNowPlayingBackgroundDimPercent)
	var nowPlayingBackgroundBottomGradient by preference(false)
	var swipeToSkip by preference(true)
	var tapArtworkForLyrics by preference(false)
	var gridSize by preference(GridSize.TwoByTwo)
	var coverArtShape by preference(CoverArtShape.Soft)
	var artistImageShape by preference(CoverArtShape.Soft)
	var coverArtQuality by preference(CoverArtQuality.High)
	var streamedSongCacheSizeMb by preference(DefaultStreamedSongCacheSizeMb)
	var imageCacheSizeMb by preference(DefaultImageCacheSizeMb)
	var pagePreviewCacheSizeMb by preference(DefaultPagePreviewCacheSizeMb)
	var clearPagePreviewsOnNextStart by preference(false)
	var musicBrainzCacheMaxSongs by preference(DefaultMusicBrainzCacheMaxSongs)
	var artistArtworkPriority by preference(ArtworkSourcePriority.AurralFirst)
	var coverArtworkPriority by preference(ArtworkSourcePriority.AurralFirst)
	private val integrationEnabledListeners = mutableMapOf<IntegrationService, MutableSet<(Boolean) -> Unit>>()
	private var musicBrainzArtworkFallbackEnabledPreference by preference("musicBrainzArtworkFallbackEnabled", false)
	var musicBrainzArtworkFallbackEnabled: Boolean
		get() = musicBrainzArtworkFallbackEnabledPreference
		set(value) = setIntegrationEnabled(
			service = IntegrationService.MusicBrainz,
			currentValue = musicBrainzArtworkFallbackEnabledPreference,
			newValue = value,
			assign = { musicBrainzArtworkFallbackEnabledPreference = it }
		)
	var musicBrainzArtworkCacheJson by preference("")
	var artGridItemSize by preference(150f)
	var marqueeSpeed by preference(MarqueeSpeed.Slow)
	var alphabeticalScroll by preference(false)
	var quickPicksEnabled by preference(true)
	var quickPicksLimit by preference(QuickPicksDefaultSize)
	var quickPicksMinDurationSeconds by preference(0)
	var libraryRowOrder by preference("")
	var libraryHiddenRows by preference("")
	var genreListSorting by preference(DomainGenreListType.AlbumCount)
	var genreListReversed by preference(false)
	var lyricsAutoscroll by preference(true)
	var lyricsBeatByBeat by preference(true)
	var lyricsKeepAlive by preference(true)
	var lyricsBlur by preference(false)
	var lyricsBrightInactive by preference(false)
	var lyricsAccentBackground by preference(false)
	var showLyricsArtwork by preference(false)
	var lyricsAnimateSize by preference(true)
	var lyricsFontSize by preference(LyricsFontSize.Medium)
	var lyricsAlignment by preference(LyricsAlignment.Auto)
	var lyricsJumpOnTap by preference(true)
	var enableScrobbling by preference(true)
	var pauseListeningHistory by preference(false)
	var scrobblePercentage by preference(.5f)
	var minDurationToScrobble by preference(30f)
	var replayGainMode by preference(ReplayGainMode.Off)
	var gaplessPlayback by preference(true)
	var audioOffload by preference(false)
	var streamingQualityWifi by preference(StreamingQuality.Lossless)
	var streamingQualityCellular by preference(StreamingQuality.Lossless)
	var isAdvancedTranscodingActive by preference(false)
	var customMaxBitrateWifi by preference(0)
	var customMaxBitrateCellular by preference(0)
	var nowPlayingToolbarPosition by preference(ToolbarPosition.Bottom)
	var showNowPlayingArtwork by preference(true)
	var nowPlayingArtworkSize by preference(NowPlayingArtworkSize.Biggest)
	var nowPlayingArtworkTapAction by preference(NowPlayingArtworkTapAction.Disabled)
	var nowPlayingArtworkSwipeToSkip by preference(true)
	var nowPlayingRotatingArtwork by preference(false)
	var shrinkNowPlayingArtworkOnPause by preference(true)
	var nowPlayingInfoStyle by preference(NowPlayingInfoStyle.Essential)
	var showNowPlayingInfoIcons by preference(false)
	var nowPlayingSongInfo by preference(true)
	var nowPlayingTechnicalInfoStyle by preference(NowPlayingTechnicalInfoStyle.Compact)
	var showNowPlayingUpNext by preference(false)
	var showNowPlayingUpNextArtwork by preference(true)
	var nowPlayingUpNextCount by preference(2)
	var showNowPlayingSeekButtons by preference(false)
	var showNowPlayingRemainingTime by preference(false)
	var swapNowPlayingControlsAndTimeline by preference(false)
	var spaceNowPlayingPlaybackControlsEvenly by preference(false)
	var openQueueOnNowPlayingControlsSwipeUp by preference(false)
	var openQueueOnNowPlayingControlsTap by preference(false)
	var showNowPlayingShuffleControl by preference(true)
	var showNowPlayingRepeatControl by preference(true)
	var showNowPlayingIndicator by preference(true)
	var showPlaylistIndicator by preference(false)
	var nowPlayingSliderStyle by preference(NowPlayingSliderStyle.Squiggly)
	var nowPlayingProgressWidth by preference(NowPlayingProgressWidth.Biggest)
	var nowPlayingScreenOnMode by preference(NowPlayingScreenOnMode.Off)
	var showNowPlayingLyricsAction by preference(true)
	var showNowPlayingQueueAction by preference(true)
	var showNowPlayingMusicVideoAction by preference(true)
	var showNowPlayingPlaybackSpeedAction by preference(true)
	var showNowPlayingEqualizerAction by preference(true)
	var showNowPlayingSleepTimerAction by preference(true)
	var showNowPlayingStartRadioAction by preference(true)
	var showNowPlayingDiscoverQueueAction by preference(true)
	var showNowPlayingDownloadAction by preference(true)
	var showNowPlayingAddToPlaylistAction by preference(true)
	var showNowPlayingMoreAction by preference(true)
	var customHeaders by preference("")
	var reverseProxyBasicAuthEnabled by preference(false)
	var reverseProxyBasicAuthUsername by preference("")
	var reverseProxyBasicAuthPassword by preference("")
	var mediaNotificationFirstAction by preference(MediaNotificationAction.Disabled)
	var mediaNotificationSecondAction by preference(MediaNotificationAction.Disabled)
	private var lidaClipsEnabledPreference by preference("lidaClipsEnabled", false)
	var lidaClipsEnabled: Boolean
		get() = lidaClipsEnabledPreference
		set(value) = setIntegrationEnabled(
			service = IntegrationService.LidaClips,
			currentValue = lidaClipsEnabledPreference,
			newValue = value,
			assign = { lidaClipsEnabledPreference = it }
		)
	var nameLookupArtistPhotosPurged by preference(false)
	var lidaClipsBaseUrl by preference("")
	var lidaClipsApiKey by preference("")
	var lidaClipsPictureInPicture by preference(false)
	var lidaClipsLandscapeVideoMode by preference(false)
	var lidaClipsBackgroundVideoMode by preference(LidaClipsBackgroundVideoMode.Blurred)
	var lidaClipsLyricsVideoBackground by preference(false)
	var lidaClipsMusicBrainzInfoVideoBackground by preference(false)
	var lidaClipsVideoFitMode by preference(LidaClipsVideoFitMode.Fit)
	var lidaClipsVideoCacheSizeMb by preference(DefaultLidaClipsVideoCacheSizeMb)
	var lidaClipsSaveClipsWithDownloads by preference(false)
	var lidaClipsPauseMusicPlayback by preference(true)
	var lidaClipsRememberPlaybackPosition by preference(true)
	var lidaClipsKeepScreenOn by preference(true)
	var lidaClipsLastClipId by preference("")
	var lidaClipsLastPositionMs by preference(0L)
	private var lastFmEnabledPreference by preference("lastFmEnabled", true)
	var lastFmEnabled: Boolean
		get() = lastFmEnabledPreference
		set(value) = setIntegrationEnabled(
			service = IntegrationService.LastFm,
			currentValue = lastFmEnabledPreference,
			newValue = value,
			assign = { lastFmEnabledPreference = it }
		)
	var lastFmApiKey by preference("")
	private var binderyEnabledPreference by preference("binderyEnabled", false)
	var binderyEnabled: Boolean
		get() = binderyEnabledPreference
		set(value) = setIntegrationEnabled(
			service = IntegrationService.Bindery,
			currentValue = binderyEnabledPreference,
			newValue = value,
			assign = { binderyEnabledPreference = it }
	)
	var binderyOpdsBaseUrl by preference("")
	private var legacyBinderyApiKey by preference("binderyApiKey", "")
	// The key lives in the credential store, which Compose cannot observe; reading this revision
	// makes the getter a snapshot read so bound text fields recompose after every write.
	private val binderyApiKeyRevision = mutableIntStateOf(0)
	var binderyApiKey: String
		get() {
			binderyApiKeyRevision.intValue
			val secureValue = credentialStore.get(BinderyApiKeyCredential)
			if (secureValue != null) {
				clearLegacyBinderyApiKey()
				return secureValue
			}
			return migrateLegacyBinderyApiKey()
		}
		set(value) {
			if (value.isEmpty()) {
				credentialStore.remove(BinderyApiKeyCredential)
				clearLegacyBinderyApiKey()
				binderyApiKeyRevision.intValue++
				return
			}
			if (credentialStore.put(BinderyApiKeyCredential, value)) {
				clearLegacyBinderyApiKey()
			}
			binderyApiKeyRevision.intValue++
		}
	var binderyLanguageFilter by preference("eng")
	/** The open sheet's last book and audiobook language per Bindery book (JSON). */
	var binderyBookLanguageChoicesJson by preference("")
	var binderyBookGridColumns by preference(BinderyDefaultBookGridColumns)
	internal val binderyPlaybackLibraryId: String?
		get() = configuredBinderyOpdsBaseUrl(binderyOpdsBaseUrl)
	private val binderyAudiobookProgressRevision = mutableIntStateOf(0)
	val binderyAudiobookProgressJson: String
		get() = binderyPlaybackLibraryId?.let(::readBinderyAudiobookProgress).orEmpty()

	// Old unscoped entries have no trustworthy library identity. Leave them intact, but
	// never let them seed another installation's listening position.
	internal fun readBinderyAudiobookProgress(libraryId: String): String {
		binderyAudiobookProgressRevision.intValue
		return settings.getString("binderyAudiobookProgress:$libraryId", "")
	}

	internal fun writeBinderyAudiobookProgress(libraryId: String, json: String) {
		settings.putString("binderyAudiobookProgress:$libraryId", json)
		binderyAudiobookProgressRevision.intValue++
	}

	var binderyWhispersyncCompanionProgressJson by preference("")
	private var aurralEnabledPreference by preference("aurralEnabled", false)
	var aurralEnabled: Boolean
		get() = aurralEnabledPreference
		set(value) = setIntegrationEnabled(
			service = IntegrationService.Aurral,
			currentValue = aurralEnabledPreference,
			newValue = value,
			assign = { aurralEnabledPreference = it }
		)
	var aurralBaseUrl by preference("")
	var aurralUsername by preference("")
	var aurralPassword by preference("")
	var integrationAttemptStatusJson by preference("")
	var respectAudioFocus by preference(true)
	var skipSilence by preference(false)
	var skipMediaOnError by preference(false)
	var resumePlaybackOnAudioDeviceConnect by preference(false)
	var pausePlaybackOnVolumeZero by preference(false)
	var audioFadeDurationMs by preference(0)
	var bassBoostEnabled by preference(false)
	var bassBoostStrength by preference(500)
	var audioReverbPreset by preference(AudioReverbPreset.Off)
	var replayGainLoudnessBoost by preference(false)
	var pauseBetweenSongsSeconds by preference(0)
	var medleyModeSeconds by preference(0)
	var playbackVolumePercent by preference(100)

	private fun migrateLegacyBinderyApiKey(): String {
		val legacyValue = legacyBinderyApiKey
		if (legacyValue.isEmpty()) return ""
		if (credentialStore.put(BinderyApiKeyCredential, legacyValue) &&
			credentialStore.get(BinderyApiKeyCredential) == legacyValue
		) {
			clearLegacyBinderyApiKey()
		}
		return credentialStore.get(BinderyApiKeyCredential) ?: legacyValue
	}

	private fun clearLegacyBinderyApiKey() {
		settings.remove("binderyApiKey")
		legacyBinderyApiKey = ""
		settings.remove("binderyApiKey")
	}
	var autoFillQueue by preference(false)
	var autoFillQueueTargetSize by preference(25)
	var autoFillQueueSource by preference(AutoFillQueueSource.RecentGenres)
	var shakeToSkip by preference(false)
	var volumeKeysSkipTracks by preference(false)
	var smartRewindSeconds by preference(1)
	var songSwipeActionsEnabled by preference(true)
	var songSwipeStartToEndAction by preference(SongSwipeAction.AddToQueue)
	var songSwipeEndToStartAction by preference(SongSwipeAction.PlayNext)
	var queueSwipeActionsEnabled by preference(true)
	var queueSwipeStartToEndAction by preference(QueueSwipeAction.RemoveFromQueue)
	var queueSwipeEndToStartAction by preference(QueueSwipeAction.RemoveFromQueue)
	var persistentQueue by preference(true)
	var resumePlaybackOnStartup by preference(false)
	var issueLoggingEnabled by preference(false)
	var issueLogJson by preference("")
	var checkForUpdates by preference(true)
	var pauseSearchHistory by preference(false)
	var searchHistoryEntries by preference("")
	var readerFontFamily by preference("system-ui, sans-serif")
	var readerFontSource by preference("navic")
	var readerCustomFontFamily by preference("")
	var readerCustomFontUrl by preference("")
	var readerFontSizePercent by preference(140)
	var readerLineHeightPercent by preference(180)
	var readerParagraphSpacingPercent by preference(100)
	var readerParagraphSpacingDefaultMigrated by preference(false)
	var readerParagraphSpacingReadableDefaultMigrated by preference(false)
	/** Page rasters default to full resolution since the paper/text split made them light. */
	var readerPageBitmapQualityNativeDefaultMigrated by preference(false)
	var readerMarginPercent by preference(0)
	var readerFontWeight by preference(400f)
	var readerLetterSpacing by preference(0f)
	var readerWordSpacing by preference(0f)
	var readerSideMargin by preference(6f)
	var readerTopMargin by preference(90f)
	var readerBottomMargin by preference(50f)
	var readerTextIndent by preference(0f)
	var readerHeadingFontSize by preference(1f)
	var readerMaxColumnCount by preference(0)
	var readerColumnThreshold by preference(720f)
	var readerDimOverlayPercent by preference(0)
	var readerColorFilterEnabled by preference(false)
	var readerColorFilterArgb by preference(0)
	var readerColorFilterMode by preference("src-over")
	var readerGrayscaleEnabled by preference(false)
	var readerInvertedColors by preference(false)
	var readerOrientation by preference("default")
	var readerDirection by preference("default")
	var readerPaperTextureEnabled by preference(true)
	var readerPageEdgesEnabled by preference(true)
	var readerPageNumberStyle by preference("plain")
	var readerPageNumberTotal by preference(true)
	var readerPageNumberPosition by preference("center")
	var readerPaperStainsEnabled by preference(true)
	var readerIllustrationsEnabled by preference(true)
	var readerCoverBackdropEnabled by preference(true)
	// The reader's menu bars: frosted glass over the page (default) or solid.
	var readerFrostedMenuEnabled by preference(true)
	var readerNavBarType by preference("vertical-right")
	var readerFlowMode by preference("paged")
	var readerDragAnimationMode by preference("canvas")
	/** Darkaxt/Navic#79: what animates while the page curl is on ("basic", "moderate", "magic"). */
	var readerAnimationLevel by preference("moderate")
	var readerPageBitmapQuality by preference("100")
	var readerPageCacheScope by preference("per-chapter")
	var readerPageCacheLayouts by preference("current")
	var readerPaged by preference(true)
	var readerTapZone by preference("default")
	var readerTapZoneInvertMode by preference("none")
	var readerSmallerTapZone by preference(false)
	var readerShowTapZones by preference(false)
	// Living plate colouring (Developer settings); defaults are LivingPlateInkTuning's.
	var livingPlateColourMillis by preference(4_000)
	var livingPlatePace by preference(2)
	var livingPlateInkTendrils by preference(22)
	var livingPlateInkRagged by preference(12)
	var livingPlateInkSpecks by preference(45)
	var livingPlateInkEdge by preference(25)
	var livingPlateInkSeed by preference(7)
	var livingPlateLoopFadeMillis by preference(500)
	var readerPdfFitMode by preference("width")
	var readerPdfCropBorders by preference(false)
	var readerPdfPageGapPercent by preference(0)
	var readerPublisherStylesEnabled by preference(false)
	var readerFullscreen by preference(true)
	var readerKeepScreenOn by preference(false)
	var readerMediaOverlayEnabled by preference(true)
	var readerReadaloudSyncEnabled by preference(true)
	var readerWhispersyncListeningEnabled by preference(true)
	var readerWhispersyncPlaybackSpeed by preference(1f)
	var readerWhispersyncHighlightLeadMs by preference(750)
	var readerWhispersyncHighlightColorArgb by preference(0x66F6C343)
	/** "true", "false", or "" (unset: follows the paper only while the colour is the default). */
	var readerWhispersyncHighlightMatchPaper by preference("")
	/** Per-book Paper menu choices (see ReaderPaperOverride). */
	var readerPaperOverridesJson by preference("")
	var readerWhispersyncHighlightLoading by preference("persistent-played-text")
	var readerWhispersyncHighlightStyle by preference("selection")
	var readerWhispersyncPageBoundaryBehavior by preference("pause-at-visible-page-end")
	var readerWhispersyncLongPressBehavior by preference("seek-audio-to-text")
	var readerVolumeKeyPageTurns by preference(false)
	var readerWebContentsDebuggingEnabled by preference(false)
	var readerBookSettingsJson by preference("")
	/** #66: Bindery book ids whose pages were prepared with "Prepare pages", one per line. */
	var readerPreparedBookIds by preference("")
	var readerBookmarksJson by preference("")
	var readerAnnotationsJson by preference("")
	var readerReadingProgressJson by preference("")
	var autoDownloadStarredSongs by preference(false)
	var autoDownloadStarredAlbums by preference(false)
	var maxConcurrentDownloads by preference(DefaultMaxConcurrentDownloads)

	// navigation bar settings
	var bottomBarCollapseMode by preference(BottomBarCollapseMode.OnScroll)
	var bottomBarVisibilityMode by preference(BottomBarVisibilityMode.AllScreens)
	var bottomBarProfile by preference(BottomBarProfile.Compact)
	var navigationBarStyle by preference(NavigationBarStyle.Normal)
	var navigationBarLabelVisibility by preference(
		NavigationBarLabelVisibility.Always
	)
	var miniPlayerStyle by preference(MiniPlayerStyle.Detached)
	var miniPlayerProgressStyle by preference(MiniPlayerProgressStyle.Seekable)
	var showMiniPlayerQueueAction by preference(false)

	// theme related settings
	var theme by preference(Theme.Dynamic)
	var themeMode by preference(ThemeMode.System)
	var dynamicThemes by preference(true)
	var accentColourH by preference(0f)
	var accentColourS by preference(0f)
	var accentColourV by preference(1f)
	var paletteStyle by preference(PaletteStyle.TonalSpot)
	var paletteSpec by preference(ColorSpec.SpecVersion.SPEC_2025)
	var paletteAccentH by preference(0f)

	// sync related settings
	var lastFullSyncTime by preference(0L)
	// #92 F7: last sync that fetched every album (the hourly pass fetches only changed ones).
	var lastCompleteLibrarySyncTime by preference(0L)

	fun customHeadersMap(): Map<String, String> = buildMap {
		for (line in customHeaders.lines()) {
			val parts = line.split(":", limit = 2)
			if (parts.size < 2) continue

			val rawKey = parts[0]
			val rawValue = parts[1]

			val key = rawKey.trim()
			val value = rawValue.trim()
			if (key.isNotEmpty() && value.isNotEmpty()) put(key, value)
		}
	}

	@OptIn(ExperimentalEncodingApi::class)
	fun serverRequestHeadersMap(): Map<String, String> = buildMap {
		putAll(customHeadersMap())

		if (
			reverseProxyBasicAuthEnabled &&
			reverseProxyBasicAuthUsername.isNotEmpty() &&
			reverseProxyBasicAuthPassword.isNotEmpty()
		) {
			val credentials = "${reverseProxyBasicAuthUsername}:${reverseProxyBasicAuthPassword}"
			keys.filter { it.equals("Authorization", ignoreCase = true) }.forEach { remove(it) }
			put("Authorization", "Basic ${Base64.encode(credentials.encodeToByteArray())}")
		}
	}

	val failedIntegrationServices: Set<IntegrationService>
		get() = integrationAttemptFailedServices(integrationAttemptStatusJson)

	fun markIntegrationServiceDown(service: IntegrationService) {
		integrationAttemptStatusJson = markIntegrationServiceDownJson(
			json = integrationAttemptStatusJson,
			service = service
		)
	}

	fun markIntegrationServiceAvailable(service: IntegrationService) {
		integrationAttemptStatusJson = markIntegrationServiceAvailableJson(
			json = integrationAttemptStatusJson,
			service = service
		)
	}

	fun addIntegrationEnabledChangeListener(
		service: IntegrationService,
		listener: (Boolean) -> Unit
	): () -> Unit {
		val listeners = integrationEnabledListeners.getOrPut(service) { mutableSetOf() }
		listeners += listener
		return {
			listeners -= listener
			if (listeners.isEmpty()) {
				integrationEnabledListeners.remove(service)
			}
		}
	}

	private fun setIntegrationEnabled(
		service: IntegrationService,
		currentValue: Boolean,
		newValue: Boolean,
		assign: (Boolean) -> Unit
	) {
		if (currentValue == newValue) return
		assign(newValue)
		integrationEnabledListeners[service]
			.orEmpty()
			.toList()
			.forEach { listener -> listener(newValue) }
	}

	fun lidaClipsRequestHeadersMap(): Map<String, String> =
		paige.navic.domain.repositories.lidaClipsRequestHeaders(lidaClipsApiKey)

	fun aurralRequestHeadersMap(): Map<String, String> =
		aurralBasicAuthHeaders(aurralUsername, aurralPassword)

	fun clearMusicBrainzArtworkCache() {
		musicBrainzArtworkCacheJson = ""
	}

	private var persistedOfflineMode by preference("offlineMode", OfflineMode.Auto)
	private val _offlineModeState = MutableStateFlow(persistedOfflineMode)
	val offlineModeState: StateFlow<OfflineMode> = _offlineModeState.asStateFlow()

	var offlineMode: OfflineMode
		get() = _offlineModeState.value
		set(value) {
			if (_offlineModeState.value == value) return
			persistedOfflineMode = value
			_offlineModeState.value = value
		}
}
