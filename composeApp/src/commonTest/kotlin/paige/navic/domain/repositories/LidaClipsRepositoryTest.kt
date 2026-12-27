package paige.navic.domain.repositories

import com.russhwolf.settings.MapSettings
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import paige.navic.data.database.entities.DownloadStatus
import paige.navic.data.database.entities.LidaClipDownloadEntity
import paige.navic.domain.manager.PreferenceManager
import paige.navic.domain.models.DomainExplicitStatus
import paige.navic.domain.models.DomainLidaClip
import paige.navic.domain.models.DomainSong

class LidaClipsRepositoryTest {
	@Test
	fun coldPlaybackUsesTheCompletedOfflineCopyBeforeAnyServiceLookup(): Unit = runBlocking {
		val preferences = PreferenceManager(MapSettings()).apply {
			lidaClipsEnabled = true
			lidaClipsBaseUrl = "https://clips.example.test"
		}
		val api = FakeLidaClipsApiClient(
			directResults = mutableListOf(Result.failure(IllegalStateException("offline"))),
			metadataResults = mutableListOf()
		)
		val row = LidaClipDownloadEntity(
			songId = "song-1", clipId = 42, title = "Fixture Clip", artist = "Fixture Artist",
			album = null, track = null, durationSeconds = 120, mimeType = "video/mp4",
			qualityTier = "official", fileName = "clip.mp4", streamUrl = "https://clips.example.test/42",
			status = DownloadStatus.DOWNLOADED, filePath = "/offline/clip.mp4", persistOffline = true
		)
		var fileExists = true
		val repository = LidaClipsRepository(preferences, api, offlinePlaybackClip = { songId ->
			row.takeIf { it.songId == songId }?.offlinePlaybackClip { path, extension ->
				if (fileExists && path == "/offline/clip.mp4" && extension == "mp4") "file:///offline/clip.mp4" else null
			}
		})
		assertEquals("file:///offline/clip.mp4", repository.findClipForPlayback("song-1").getOrThrow()?.streamUrl)
		assertTrue(api.directSongIds.isEmpty())

		fileExists = false
		assertTrue(repository.findClipForPlayback("song-1").isFailure)
		assertEquals(listOf("song-1"), api.directSongIds)
	}
	@Test
	fun cancelledDiscoveryIsNotAnUnavailableServiceOrCachedMiss(): Unit = runBlocking {
		val preferences = PreferenceManager(MapSettings()).apply {
			lidaClipsEnabled = true
			lidaClipsBaseUrl = "https://clips.example.test"
		}
		val originalStatus = preferences.integrationAttemptStatusJson
		val clip = lidaClip()
		val api = FakeLidaClipsApiClient(
			directResults = mutableListOf(
				Result.failure(kotlinx.coroutines.CancellationException("Hidden view")),
				Result.success(clip)
			),
			metadataResults = mutableListOf()
		)
		val repository = LidaClipsRepository(preferenceManager = preferences, apiClient = api)
		assertFailsWith<kotlinx.coroutines.CancellationException> {
			repository.findClipForSong(lidaSong("song-1"))
		}
		assertEquals(originalStatus, preferences.integrationAttemptStatusJson)
		assertEquals(clip, repository.findClipForSong(lidaSong("song-1")).getOrThrow())
		assertEquals(listOf("song-1", "song-1"), api.directSongIds)
	}

	@Test
	fun lidaClipsEndpointNormalizesBaseUrlAndPath() {
		assertEquals(
			"https://clips.remaxku.eu/api/v1/ping",
			lidaClipsEndpoint(" https://clips.remaxku.eu/ ", "/api/v1/ping")
		)
	}

	@Test
	fun lidaClipsEndpointRequiresConfiguredBaseUrl() {
		assertEquals(null, configuredLidaClipsBaseUrl(" "))
		assertEquals("https://clips.remaxku.eu", configuredLidaClipsBaseUrl(" https://clips.remaxku.eu/ "))

		val error = assertFailsWith<IllegalStateException> {
			lidaClipsEndpoint(" ", "/api/v1/ping")
		}
		assertEquals(LIDA_CLIPS_BASE_URL_REQUIRED_MESSAGE, error.message)
	}

	@Test
	fun lidaClipsEndpointRequiresHttpOrHttpsBaseUrl() {
		assertEquals(null, configuredLidaClipsBaseUrl("clips.remaxku.eu"))

		val error = assertFailsWith<IllegalStateException> {
			lidaClipsEndpoint("clips.remaxku.eu", "/api/v1/ping")
		}
		assertEquals(LIDA_CLIPS_BASE_URL_INVALID_SCHEME_MESSAGE, error.message)
	}

	@Test
	fun lidaClipsEndpointRequiresBaseUrlHostWithoutQueryOrFragment() {
		assertEquals(null, configuredLidaClipsBaseUrl("https:///api"))
		assertEquals(null, configuredLidaClipsBaseUrl("https://?debug=true"))
		assertEquals(null, configuredLidaClipsBaseUrl("https://clips.remaxku.eu?debug=true"))
		assertEquals(null, configuredLidaClipsBaseUrl("https://clips.remaxku.eu#setup"))
		assertEquals(null, configuredLidaClipsBaseUrl("https://user:pass@clips.remaxku.eu"))
		assertEquals(
			"https://clips.remaxku.eu/lida",
			configuredLidaClipsBaseUrl(" https://clips.remaxku.eu/lida/ ")
		)

		val error = assertFailsWith<IllegalStateException> {
			lidaClipsEndpoint("https://?debug=true", "/api/v1/ping")
		}
		assertEquals(LIDA_CLIPS_BASE_URL_INVALID_HOST_MESSAGE, error.message)
	}

	@Test
	fun lidaClipsEndpointRequiresValidBaseUrlPort() {
		assertEquals(null, configuredLidaClipsBaseUrl("https://clips.remaxku.eu:"))
		assertEquals(null, configuredLidaClipsBaseUrl("https://clips.remaxku.eu:bad"))
		assertEquals(null, configuredLidaClipsBaseUrl("https://clips.remaxku.eu:0"))
		assertEquals(null, configuredLidaClipsBaseUrl("https://clips.remaxku.eu:65536"))
		assertEquals(null, configuredLidaClipsBaseUrl("http://[::1]:bad"))
		assertEquals(
			"https://clips.remaxku.eu:8443/lida",
			configuredLidaClipsBaseUrl(" https://clips.remaxku.eu:8443/lida/ ")
		)
		assertEquals(
			"http://[::1]:8080/lida",
			configuredLidaClipsBaseUrl(" http://[::1]:8080/lida/ ")
		)

		val error = assertFailsWith<IllegalStateException> {
			lidaClipsEndpoint("https://clips.remaxku.eu:bad", "/api/v1/ping")
		}
		assertEquals(LIDA_CLIPS_BASE_URL_INVALID_HOST_MESSAGE, error.message)
	}

	@Test
	fun lidaClipsNavidromeClipUrlEncodesSongIdAsPathSegment() {
		assertEquals(
			"https://clips.remaxku.eu/api/v1/navidrome/song%2042%2Fdemo/clip",
			lidaClipsNavidromeClipUrl("https://clips.remaxku.eu", "song 42/demo")
		)
	}

	@Test
	fun lidaClipsDashboardUrlRequestsDownloadQueue() {
		assertEquals(
			"https://clips.remaxku.eu/api/v1/dashboard?include_queue=true",
			lidaClipsDashboardUrl("https://clips.remaxku.eu/")
		)
	}

	@Test
	fun lidaClipsClipSearchUrlEncodesMetadataAsQueryParameters() {
		assertEquals(
			"https://clips.remaxku.eu/api/v1/clips?artist=AC%2FDC&album=Live%20%26%20Rare&track=Thunderstruck%20%28Live%29",
			lidaClipsClipSearchUrl(
				baseUrl = "https://clips.remaxku.eu/",
				artist = "AC/DC",
				album = "Live & Rare",
				track = "Thunderstruck (Live)"
			)
		)
	}

	@Test
	fun lidaClipsClipSearchUrlOmitsBlankMetadata() {
		assertEquals(
			"https://clips.remaxku.eu/api/v1/clips?artist=Artist&track=Song",
			lidaClipsClipSearchUrl(
				baseUrl = "https://clips.remaxku.eu",
				artist = " Artist ",
				album = " ",
				track = " Song "
			)
		)
	}

	@Test
	fun lidaClipsRequestHeadersIncludeTrimmedApiKeyOnlyWhenPresent() {
		assertEquals(
			mapOf("X-Api-Key" to "secret"),
			lidaClipsRequestHeaders(" secret ")
		)
		assertEquals(emptyMap(), lidaClipsRequestHeaders(" "))
	}

	@Test
	fun lidaClipsStreamUrlResolvesRelativeApiPath() {
		assertEquals(
			"https://clips.remaxku.eu/api/v1/stream/7",
			resolveLidaClipsStreamUrl(
				baseUrl = "https://clips.remaxku.eu/",
				clipId = 7,
				streamUrl = "/api/v1/stream/7"
			)
		)
	}

	@Test
	fun lidaClipsStreamUrlKeepsAbsoluteHttpSchemesCaseInsensitively() {
		assertEquals(
			"HTTPS://cdn.example.test/video.mp4",
			resolveLidaClipsStreamUrl(
				baseUrl = "https://clips.remaxku.eu",
				clipId = 7,
				streamUrl = "HTTPS://cdn.example.test/video.mp4"
			)
		)
	}

	@Test
	fun lidaClipsStreamUrlFallsBackToClipIdWhenResponseOmitsStreamUrl() {
		assertEquals(
			"https://clips.remaxku.eu/api/v1/stream/7",
			resolveLidaClipsStreamUrl(
				baseUrl = "https://clips.remaxku.eu",
				clipId = 7,
				streamUrl = null
			)
		)
	}

	@Test
	fun lidaClipsStreamRequestHeadersKeepApiKeyForSameOriginStreams() {
		assertEquals(
			mapOf("X-Api-Key" to "secret"),
			lidaClipsStreamRequestHeaders(
				baseUrl = "https://clips.remaxku.eu",
				streamUrl = "https://clips.remaxku.eu/api/v1/stream/7",
				requestHeaders = mapOf("X-Api-Key" to "secret")
			)
		)
		assertEquals(
			mapOf("X-Api-Key" to "secret"),
			lidaClipsStreamRequestHeaders(
				baseUrl = "https://CLIPS.remaxku.eu:443/",
				streamUrl = "HTTPS://clips.remaxku.eu/api/v1/stream/7",
				requestHeaders = mapOf("X-Api-Key" to "secret")
			)
		)
	}

	@Test
	fun lidaClipsStreamRequestHeadersDropApiKeyForExternalStreams() {
		assertEquals(
			emptyMap(),
			lidaClipsStreamRequestHeaders(
				baseUrl = "https://clips.remaxku.eu",
				streamUrl = "https://cdn.example.test/video.mp4",
				requestHeaders = mapOf("X-Api-Key" to "secret")
			)
		)
	}

	@Test
	fun lidaClipsStreamRequestHeadersRequireConfiguredBasePathForSameOriginStreams() {
		assertEquals(
			mapOf("X-Api-Key" to "secret"),
			lidaClipsStreamRequestHeaders(
				baseUrl = "https://clips.remaxku.eu/lida",
				streamUrl = "https://clips.remaxku.eu/lida/api/v1/stream/7",
				requestHeaders = mapOf("X-Api-Key" to "secret")
			)
		)
		assertEquals(
			emptyMap(),
			lidaClipsStreamRequestHeaders(
				baseUrl = "https://clips.remaxku.eu/lida",
				streamUrl = "https://clips.remaxku.eu/other/api/v1/stream/7",
				requestHeaders = mapOf("X-Api-Key" to "secret")
			)
		)
		assertEquals(
			emptyMap(),
			lidaClipsStreamRequestHeaders(
				baseUrl = "https://clips.remaxku.eu/lida",
				streamUrl = "https://clips.remaxku.eu/lidarr/api/v1/stream/7",
				requestHeaders = mapOf("X-Api-Key" to "secret")
			)
		)
	}

	@Test
	fun lidaClipsLookupCacheKeyNormalizesBaseUrlAndHeaders() {
		assertEquals(
			lidaClipsLookupCacheKey(
				baseUrl = "https://clips.remaxku.eu/",
				requestHeaders = mapOf("X-Api-Key" to "secret", "X-Trace" to "1"),
				songId = "song-1"
			),
			lidaClipsLookupCacheKey(
				baseUrl = " https://clips.remaxku.eu ",
				requestHeaders = mapOf("X-Trace" to "1", "X-Api-Key" to "secret"),
				songId = "song-1"
			)
		)
	}

	@Test
	fun lidaClipsLookupCacheKeyDoesNotExposeRawHeaderValues() {
		val key = lidaClipsLookupCacheKey(
			baseUrl = "https://clips.remaxku.eu",
			requestHeaders = mapOf("X-Api-Key" to "secret"),
			songId = "song-1"
		)
		val changedKey = lidaClipsLookupCacheKey(
			baseUrl = "https://clips.remaxku.eu",
			requestHeaders = mapOf("X-Api-Key" to "different-secret"),
			songId = "song-1"
		)

		assertEquals(
			false,
			key.requestHeaders.any { (_, value) -> value.contains("secret") }
		)
		assertEquals(false, key == changedKey)
	}

	@Test
	fun lidaClipsLookupCacheDistinguishesApiKeysAndCachesMissingClips() {
		val cache = LidaClipsLookupCache()
		val firstKey = lidaClipsLookupCacheKey(
			baseUrl = "https://clips.remaxku.eu",
			requestHeaders = mapOf("X-Api-Key" to "first"),
			songId = "song-1"
		)
		val secondKey = lidaClipsLookupCacheKey(
			baseUrl = "https://clips.remaxku.eu",
			requestHeaders = mapOf("X-Api-Key" to "second"),
			songId = "song-1"
		)
		val clip = lidaClip()

		cache.put(firstKey, null)
		cache.put(secondKey, clip)

		assertEquals(LidaClipsLookupCache.Hit(null), cache.get(firstKey))
		assertEquals(LidaClipsLookupCache.Hit(clip), cache.get(secondKey))
		assertNull(cache.get(lidaClipsLookupCacheKey(
			baseUrl = "https://clips.remaxku.eu",
			requestHeaders = mapOf("X-Api-Key" to "first"),
			songId = "song-2"
		)))
	}

	@Test
	fun lidaClipsLookupCacheKeepsDirectMissesSeparateFromMetadataFallbackLookups() {
		val cache = LidaClipsLookupCache()
		val directLookupKey = lidaClipsLookupCacheKey(
			baseUrl = "https://clips.remaxku.eu",
			requestHeaders = mapOf("X-Api-Key" to "secret"),
			songId = "song-1",
			lookupKind = LidaClipsLookupKind.NavidromeSongId
		)
		val metadataFallbackLookupKey = lidaClipsLookupCacheKey(
			baseUrl = "https://clips.remaxku.eu",
			requestHeaders = mapOf("X-Api-Key" to "secret"),
			songId = "song-1",
			lookupKind = LidaClipsLookupKind.SongMetadataFallback
		)

		cache.put(directLookupKey, null)

		assertNull(cache.get(metadataFallbackLookupKey))
	}

	@Test
	fun songMetadataFallbackCachesDirectMissForLaterDirectLookup(): Unit = runBlocking {
		val preferenceManager = PreferenceManager(MapSettings()).apply {
			lidaClipsEnabled = true
			lidaClipsBaseUrl = "https://clips.remaxku.eu"
			lidaClipsApiKey = "secret"
		}
		val metadataClip = lidaClip().copy(
			id = 8,
			navidromeSongId = null,
			streamUrl = "https://clips.remaxku.eu/api/v1/stream/8"
		)
		val apiClient = FakeLidaClipsApiClient(
			directResults = mutableListOf(Result.success(null)),
			metadataResults = mutableListOf(Result.success(metadataClip))
		)
		val repository = LidaClipsRepository(
			preferenceManager = preferenceManager,
			apiClient = apiClient
		)
		val song = lidaSong(id = "song-1")

		assertEquals(metadataClip, repository.findClipForSong(song).getOrThrow())
		assertNull(repository.findClipByNavidromeSongId("song-1").getOrThrow())
		assertEquals(listOf("song-1"), apiClient.directSongIds)
		assertEquals(listOf("song-1"), apiClient.metadataSongIds)
	}

	@Test
	fun disabledIntegrationDoesNotCallClipLookupApi(): Unit = runBlocking {
		val preferenceManager = PreferenceManager(MapSettings()).apply {
			lidaClipsEnabled = false
			lidaClipsBaseUrl = "https://clips.remaxku.eu"
			lidaClipsApiKey = "secret"
		}
		val apiClient = FakeLidaClipsApiClient(
			directResults = mutableListOf(Result.success(lidaClip())),
			metadataResults = mutableListOf(Result.success(lidaClip()))
		)
		val repository = LidaClipsRepository(
			preferenceManager = preferenceManager,
			apiClient = apiClient
		)

		assertNull(repository.findClipForSong(lidaSong(id = "song-1")).getOrThrow())
		assertEquals(emptyList(), apiClient.directSongIds)
		assertEquals(emptyList(), apiClient.metadataSongIds)
	}

	@Test
	fun songMetadataFallbackRequiresTitleAndRealArtist(): Unit = runBlocking {
		val weakSongs = listOf(
			lidaSong(id = "blank-title").copy(title = " ", artistName = "Artist"),
			lidaSong(id = "missing-artist").copy(title = "Song", artistName = " "),
			lidaSong(id = "unknown-artist").copy(title = "Song", artistName = "[Unknown Artist]")
		)

		weakSongs.forEach { song ->
			val preferenceManager = PreferenceManager(MapSettings()).apply {
			lidaClipsEnabled = true
				lidaClipsBaseUrl = "https://clips.remaxku.eu"
				lidaClipsApiKey = "secret"
			}
			val apiClient = FakeLidaClipsApiClient(
				directResults = mutableListOf(Result.success(null)),
				metadataResults = mutableListOf(Result.success(lidaClip()))
			)
			val repository = LidaClipsRepository(
				preferenceManager = preferenceManager,
				apiClient = apiClient
			)

			assertNull(repository.findClipForSong(song).getOrThrow(), song.id)
			assertEquals(listOf(song.id), apiClient.directSongIds, song.id)
			assertEquals(emptyList(), apiClient.metadataSongIds, song.id)
		}
	}

	@Test
	fun lidaClipsLookupCacheExpiresHitsAndMissingClips() {
		var nowMillis = 1_000L
		val cache = LidaClipsLookupCache(
			maxAgeMillis = 1_000L,
			currentTimeMillis = { nowMillis }
		)
		val key = lidaClipsLookupCacheKey(
			baseUrl = "https://clips.remaxku.eu",
			requestHeaders = mapOf("X-Api-Key" to "secret"),
			songId = "song-1"
		)
		val clip = lidaClip()

		cache.put(key, null)
		assertEquals(LidaClipsLookupCache.Hit(null), cache.get(key))
		nowMillis = 2_000L
		assertEquals(LidaClipsLookupCache.Hit(null), cache.get(key))
		nowMillis = 2_001L
		assertNull(cache.get(key))

		cache.put(key, clip)
		assertEquals(LidaClipsLookupCache.Hit(clip), cache.get(key))
		nowMillis = 3_002L
		assertNull(cache.get(key))
	}

	@Test
	fun lidaClipsLookupCacheBypassSkipsCachedResultsWithoutClearingThem() {
		val cache = LidaClipsLookupCache()
		val missingKey = lidaClipsLookupCacheKey(
			baseUrl = "https://clips.remaxku.eu",
			requestHeaders = mapOf("X-Api-Key" to "secret"),
			songId = "missing-song"
		)
		val clipKey = lidaClipsLookupCacheKey(
			baseUrl = "https://clips.remaxku.eu",
			requestHeaders = mapOf("X-Api-Key" to "secret"),
			songId = "song-1"
		)
		val clip = lidaClip()

		cache.put(missingKey, null)
		cache.put(clipKey, clip)

		assertNull(cache.get(missingKey, bypass = true))
		assertNull(cache.get(clipKey, bypass = true))
		assertEquals(LidaClipsLookupCache.Hit(null), cache.get(missingKey))
		assertEquals(LidaClipsLookupCache.Hit(clip), cache.get(clipKey))
	}

	@Test
	fun lidaClipsServiceStatusUsesDashboardCountsAndControlRuntimeState() {
		val status = lidaClipsServiceStatus(
			baseUrl = "https://clips.remaxku.eu",
			dashboard = LidaClipsDashboardDto(
				activeClips = 12,
				officialClips = 7,
				fallbackClips = 5,
				syncPaused = false,
				recentClips = listOf(
					LidaClipsClipDto(
						id = 9,
						navidromeSongId = "song-9",
						title = "Recent video",
						artist = "Recent Artist",
						album = "Recent Album",
						track = "Recent Track",
						duration = 212,
						mimeType = "video/mp4",
						score = 0.93f,
						qualityTier = "official",
						streamUrl = "/api/v1/stream/9",
						fileName = "recent.mp4"
					)
				),
				recentFailures = listOf(
					LidaClipsRecentFailureDto(
						lidarrTrackId = 42,
						artist = "Artist",
						album = "Album",
						track = "Track",
						reason = "no_video_found",
						retryAfter = "2026-05-28T10:30:00Z",
						updatedAt = "2026-05-27T10:30:00Z"
					)
				)
			),
			control = LidaClipsControlDto(
				syncPaused = true,
				syncRunning = true
			),
			health = LidaClipsHealthDto(
				status = "degraded",
				checks = mapOf(
					"database" to LidaClipsHealthCheckDto(ok = true),
					"youtube_proxy" to LidaClipsHealthCheckDto(
						ok = false,
						error = "proxy unavailable",
						address = "http://proxy:8888"
					)
				)
			)
		)

		assertEquals(12, status.activeClips)
		assertEquals(7, status.officialClips)
		assertEquals(5, status.fallbackClips)
		assertTrue(status.syncPaused)
		assertTrue(status.syncRunning)
		assertEquals(
			listOf(
				DomainLidaClip(
					id = 9,
					navidromeSongId = "song-9",
					title = "Recent video",
					artist = "Recent Artist",
					album = "Recent Album",
					track = "Recent Track",
					durationSeconds = 212,
					mimeType = "video/mp4",
					score = 0.93f,
					qualityTier = "official",
					fileName = "recent.mp4",
					streamUrl = "https://clips.remaxku.eu/api/v1/stream/9"
				)
			),
			status.recentClips
		)
		assertEquals("degraded", status.health.status)
		assertEquals(
			listOf(
				LidaClipsHealthCheck(
					name = "database",
					ok = true,
					error = null,
					address = null,
					path = null,
					skipped = false
				),
				LidaClipsHealthCheck(
					name = "youtube_proxy",
					ok = false,
					error = "proxy unavailable",
					address = "http://proxy:8888",
					path = null,
					skipped = false
				)
			),
			status.health.checks
		)
		assertEquals(
			listOf(
				LidaClipsRecentFailure(
					lidarrTrackId = 42,
					artist = "Artist",
					album = "Album",
					track = "Track",
					reason = "no_video_found",
					retryAfter = "2026-05-28T10:30:00Z",
					updatedAt = "2026-05-27T10:30:00Z"
				)
			),
			status.recentFailures
		)
	}

	@Test
	fun lidaClipsControlRequestBodyUsesBackendFieldName() {
		assertEquals(
			"""{"sync_paused":true}""",
			Json.encodeToString(LidaClipsControlRequestDto(syncPaused = true))
		)
	}

	@Test
	fun lidaClipsHttpErrorMessagesExplainUnauthorizedApiKeyFailures() {
		assertEquals(
			"LidaClips clip lookup unauthorized. Check the LidaClips API key.",
			lidaClipsHttpErrorMessage("LidaClips clip lookup", HttpStatusCode.Unauthorized)
		)
		assertEquals(
			"LidaClips dashboard returned HTTP 500",
			lidaClipsHttpErrorMessage("LidaClips dashboard", HttpStatusCode.InternalServerError)
		)
	}

	@Test
	fun lidaClipsConnectionResultClassifiesUnauthorizedPingAsApiKeyFailure() {
		assertEquals(
			LidaClipsConnectionResult.Unauthorized,
			lidaClipsConnectionResult(
				pingStatus = HttpStatusCode.Unauthorized,
				healthStatus = null
			)
		)
	}

	@Test
	fun lidaClipsConnectionResultClassifiesUnauthorizedHealthAsApiKeyFailure() {
		assertEquals(
			LidaClipsConnectionResult.Unauthorized,
			lidaClipsConnectionResult(
				pingStatus = HttpStatusCode.OK,
				healthStatus = HttpStatusCode.Unauthorized
			)
		)
	}

	@Test
	fun lidaClipsConnectionResultRequiresSuccessfulPingAndHealth() {
		assertEquals(
			LidaClipsConnectionResult.Connected,
			lidaClipsConnectionResult(
				pingStatus = HttpStatusCode.OK,
				healthStatus = HttpStatusCode.OK
			)
		)
		assertEquals(
			LidaClipsConnectionResult.Failed("LidaClips ping returned HTTP 500"),
			lidaClipsConnectionResult(
				pingStatus = HttpStatusCode.InternalServerError,
				healthStatus = null
			)
		)
		assertEquals(
			LidaClipsConnectionResult.Failed("LidaClips health check returned HTTP 500"),
			lidaClipsConnectionResult(
				pingStatus = HttpStatusCode.OK,
				healthStatus = HttpStatusCode.InternalServerError
			)
		)
	}

	@Test
	fun lidaClipsConnectionResultTreatsDegradedHealthAsReachable() {
		assertEquals(
			LidaClipsConnectionResult.Connected,
			lidaClipsConnectionResult(
				pingStatus = HttpStatusCode.OK,
				healthStatus = HttpStatusCode.ServiceUnavailable
			)
		)
	}

	private fun lidaClip() = DomainLidaClip(
		id = 7,
		navidromeSongId = "song-1",
		title = "Music video",
		artist = "Artist",
		album = "Album",
		track = null,
		durationSeconds = 180,
		mimeType = "video/mp4",
		score = 1f,
		qualityTier = "hd",
		fileName = "clip.mp4",
		streamUrl = "https://clips.remaxku.eu/api/v1/stream/7"
	)

	private fun lidaSong(id: String) = DomainSong(
		id = id,
		title = "Song",
		artistName = "Artist",
		artistId = "artist-1",
		albumTitle = "Album",
		albumId = "album-1",
		parentId = null,
		comment = null,
		trackNumber = 1,
		discNumber = 1,
		isrc = emptyList(),
		year = null,
		genre = null,
		genres = emptyList(),
		moods = emptyList(),
		duration = 180.seconds,
		bpm = null,
		contributors = emptyList(),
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

	private class FakeLidaClipsApiClient(
		private val directResults: MutableList<Result<DomainLidaClip?>>,
		private val metadataResults: MutableList<Result<DomainLidaClip?>>
	) : LidaClipsApiClient {
		val directSongIds = mutableListOf<String>()
		val metadataSongIds = mutableListOf<String>()

		override suspend fun testConnection(
			baseUrl: String,
			requestHeaders: Map<String, String>
		): LidaClipsConnectionResult =
			LidaClipsConnectionResult.Connected

		override suspend fun fetchServiceStatus(
			baseUrl: String,
			requestHeaders: Map<String, String>
		): LidaClipsServiceStatus =
			LidaClipsServiceStatus(
				activeClips = 0,
				officialClips = 0,
				fallbackClips = 0,
				syncPaused = false,
				syncRunning = false
			)

		override suspend fun setSyncPaused(
			baseUrl: String,
			requestHeaders: Map<String, String>,
			syncPaused: Boolean
		): LidaClipsServiceStatus =
			fetchServiceStatus(baseUrl, requestHeaders)

		override suspend fun fetchClipByNavidromeSongId(
			baseUrl: String,
			requestHeaders: Map<String, String>,
			songId: String
		): Result<DomainLidaClip?> {
			directSongIds += songId
			return directResults.removeFirst()
		}

		override suspend fun fetchClipByMetadata(
			baseUrl: String,
			requestHeaders: Map<String, String>,
			song: DomainSong
		): Result<DomainLidaClip?> {
			metadataSongIds += song.id
			return metadataResults.removeFirst()
		}
	}
}
