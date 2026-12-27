package paige.navic.di

import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module
import paige.navic.data.database.dao.LidaClipDownloadDao
import paige.navic.domain.manager.StorageManager
import paige.navic.domain.repositories.offlinePlaybackClip
import paige.navic.domain.manager.BinderyReaderPrefetcher
import paige.navic.domain.manager.ConnectivityManager
import paige.navic.reader.ReaderIllustrationResolver
import paige.navic.domain.repositories.AurralRepository
import paige.navic.data.remote.aurral.AurralApiClient
import paige.navic.data.remote.aurral.KtorAurralApiClient
import paige.navic.domain.repositories.AlbumRepository
import paige.navic.domain.repositories.ArtistRepository
import paige.navic.domain.repositories.AurralMetadataCache
import paige.navic.domain.repositories.AurralArtistCreditLookup
import paige.navic.domain.repositories.BinderyMetadataCache
import paige.navic.domain.repositories.BinderyRepository
import paige.navic.data.remote.bindery.BinderyApiClient
import paige.navic.data.remote.bindery.KtorBinderyApiClient
import paige.navic.domain.repositories.CollectionRepository
import paige.navic.domain.repositories.DbRepository
import paige.navic.domain.repositories.GenreRepository
import paige.navic.domain.repositories.LastFmRepository
import paige.navic.domain.repositories.LastFmApiClient
import paige.navic.domain.repositories.KtorLastFmApiClient
import paige.navic.domain.repositories.LidaClipsRepository
import paige.navic.domain.repositories.LidaClipsApiClient
import paige.navic.domain.repositories.KtorLidaClipsApiClient
import paige.navic.domain.repositories.LyricsRepository
import paige.navic.domain.repositories.MusicBrainzArtworkRepository
import paige.navic.domain.repositories.PlaybackOriginRepository
import paige.navic.domain.repositories.PlaylistRepository
import paige.navic.domain.repositories.RadioRepository
import paige.navic.domain.repositories.RoomAurralMetadataCache
import paige.navic.domain.repositories.RoomBinderyMetadataCache
import paige.navic.domain.repositories.SearchRepository
import paige.navic.domain.repositories.ShareRepository
import paige.navic.domain.repositories.SongRepository
import paige.navic.domain.repositories.ArtistCreditLookup
import paige.navic.domain.repositories.ArtistCreditResolutionRepository

val repositoryModule = module {
	singleOf(::AlbumRepository)
	singleOf(::ArtistRepository)
	singleOf(::DbRepository)
	singleOf(::GenreRepository)
	single<LastFmApiClient> { KtorLastFmApiClient(get()) }
	single { LastFmRepository(preferenceManager = get(), apiClient = get()) }
	single<AurralMetadataCache> { RoomAurralMetadataCache(get()) }
	single<BinderyMetadataCache> { RoomBinderyMetadataCache(get()) }
	single<BinderyApiClient> { KtorBinderyApiClient(get()) }
	single { BinderyRepository(preferenceManager = get(), apiClient = get(), metadataCache = get()) }
	single {
		val connectivityManager = get<ConnectivityManager>()
		BinderyReaderPrefetcher(
			repository = get(),
			publication = get(),
			canPrefetch = { requireUnmetered ->
				connectivityManager.isOnline.value &&
					!(requireUnmetered && connectivityManager.isCellular.value)
			},
			illustrations = getOrNull()
		)
	}
	single { ReaderIllustrationResolver(repository = get(), storage = getOrNull()) }
	single<LidaClipsApiClient> { KtorLidaClipsApiClient(get()) }
	single {
		val clipDownloads = get<LidaClipDownloadDao>()
		val storage = get<StorageManager>()
		LidaClipsRepository(preferenceManager = get(), apiClient = get(), offlinePlaybackClip = { songId ->
			val row = clipDownloads.getDownloadBySongId(songId) ?: return@LidaClipsRepository null
			row.offlinePlaybackClip { storedPath, extension ->
				val path = storage.getLidaClipOfflinePath(songId, row.clipId, extension)
				if (path == storedPath && storage.fileExists(path) && storage.getFileSize(path) > 0L) storage.fileUri(path)
				else null
			}
		})
	}
	single<AurralApiClient> { KtorAurralApiClient(get()) }
	single {
		AurralRepository(
			preferenceManager = get(),
			apiClient = get(),
			metadataCache = get(),
			confirmationWorkerEnabled = true
		)
	}
	single<ArtistCreditLookup> { AurralArtistCreditLookup(get()) }
	single { ArtistCreditResolutionRepository(metadataCache = get(), lookup = get()) }
	singleOf(::LyricsRepository)
	singleOf(::MusicBrainzArtworkRepository)
	single { PlaybackOriginRepository(get()) }
	singleOf(::SearchRepository)
	singleOf(::ShareRepository)
	singleOf(::CollectionRepository)
	singleOf(::PlaylistRepository)
	singleOf(::SongRepository)
	singleOf(::RadioRepository)
}
