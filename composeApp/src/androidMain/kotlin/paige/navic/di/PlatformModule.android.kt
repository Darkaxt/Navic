package paige.navic.di

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import okio.Path.Companion.toPath
import org.koin.android.ext.koin.androidApplication
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module
import paige.navic.domain.manager.ConnectivityManager
import paige.navic.domain.manager.AndroidKeystoreCredentialStore
import paige.navic.domain.manager.CredentialStore
import paige.navic.domain.manager.LogManager
import paige.navic.domain.manager.PlaybackLedgerExport
import paige.navic.domain.manager.PermissionManager
import paige.navic.domain.manager.QueueNotificationManager
import paige.navic.domain.manager.ReaderPublicationPrefetch
import paige.navic.domain.manager.ShareManager
import paige.navic.domain.manager.StorageManager
import paige.navic.domain.repositories.PlayerStateRepository
import paige.navic.reader.AndroidReaderIllustrationStorage
import paige.navic.reader.AndroidReaderPaperStyleStorage
import paige.navic.reader.BinderyReaderPaperStyleSource
import paige.navic.reader.ReaderPaperStyleRepository
import paige.navic.reader.ReaderIllustrationStorage
import paige.navic.reader.androidReaderPublicationPrefetch
import paige.navic.shared.AndroidAudiobookPlaybackManager
import paige.navic.shared.AndroidMediaPlayerViewModel
import paige.navic.shared.AndroidPlaybackLedgerStore
import paige.navic.shared.AudiobookPlaybackManager
import paige.navic.shared.MediaPlayerViewModel

actual val platformModule = module {
	single<CredentialStore> { AndroidKeystoreCredentialStore(androidApplication()) }
	single { AndroidPlaybackLedgerStore(androidApplication()) }
	single<PlaybackLedgerExport> { get<AndroidPlaybackLedgerStore>() }

	single<PlayerStateRepository> {
		val context = androidApplication()
		val producePath = {
			context.filesDir.resolve(PlayerStateRepository.DATASTORE_FILE_NAME).absolutePath
		}
		PlayerStateRepository(
			PreferenceDataStoreFactory.createWithPath(
				corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
				produceFile = { producePath().toPath() }
			)
		)
	}

	single<AudiobookPlaybackManager> {
		AndroidAudiobookPlaybackManager(
			application = androidApplication(),
			audioPlaybackOwnershipCoordinator = get(),
			progressRecorder = get()
		)
	}

	single<MediaPlayerViewModel> {
		AndroidMediaPlayerViewModel(
			application = androidApplication(),
			stateRepository = get(),
			albumDao = get(),
			playbackQueueInteractor = get(),
			downloadManager = get(),
			connectivityManager = get(),
			offlineModeCoordinator = get(),
			navidromeAvailabilityManager = get(),
			sessionManager = get(),
			sessionLifetime = get(),
			playbackAccountBoundary = get(),
			platformContext = get(),
			artistPhotoCacheDao = get(),
			musicBrainzArtworkRepository = get(),
			playbackOriginRepository = get(),
			audioPlaybackOwnershipCoordinator = get(),
			preferenceManager = get(),
			snackBarManager = get()
		)
	}

	single<ReaderPublicationPrefetch> {
		androidReaderPublicationPrefetch(context = androidApplication(), repository = get())
	}
	single<ReaderIllustrationStorage> { AndroidReaderIllustrationStorage(androidApplication()) }
	single {
		ReaderPaperStyleRepository(
			source = BinderyReaderPaperStyleSource(get()),
			storage = AndroidReaderPaperStyleStorage(androidApplication())
		)
	}

	singleOf(::ShareManager)
	singleOf(::QueueNotificationManager)
	singleOf(::StorageManager)
	singleOf(::ConnectivityManager)
	singleOf(::LogManager)
	singleOf(::PermissionManager)
}
