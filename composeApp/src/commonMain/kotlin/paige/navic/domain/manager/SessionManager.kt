package paige.navic.domain.manager

import com.russhwolf.settings.Settings
import com.russhwolf.settings.set
import dev.zt64.subsonic.client.SubsonicClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import paige.navic.data.remote.SubsonicClientFactory

class SessionManager(
	private val settings: Settings,
	private val preferenceManager: PreferenceManager,
	private val sessionLifetime: AuthenticatedSessionLifetime,
	private val clientFactory: SubsonicClientFactory,
	private val artworkColorManager: ArtworkColorManager,
	private val downloadAccountIdentity: DownloadAccountIdentity,
	private val playbackAccountBoundary: PlaybackAccountBoundary
) {
	private val transitionMutex = Mutex()
	private val _isLoggedIn = MutableStateFlow(false)
	val isLoggedIn: StateFlow<Boolean> = _isLoggedIn.asStateFlow()
	val ownerId: StateFlow<String?> = downloadAccountIdentity.ownerId
	val startupOwnerId: String? = downloadAccountIdentity.startupOwnerId

	private val clientSlot = SessionResourceSlot(createClient(
		instanceUrl = storedInstanceUrl(),
		username = settings.getString("username", ""),
		password = preferenceManager.serverPassword.get().orEmpty(),
	))

	init {
		val storedInstanceUrl = settings.getString("instanceUrl", "")
		val normalizedInstanceUrl = normalizeSubsonicInstanceUrl(storedInstanceUrl)
		if (storedInstanceUrl.isNotBlank() && storedInstanceUrl != normalizedInstanceUrl) {
			settings["instanceUrl"] = normalizedInstanceUrl
		}
		// A backup restored on another device brings the user name without the password: sign in again.
		_isLoggedIn.value = settings.getStringOrNull("username") != null &&
			preferenceManager.serverPassword.get() != null
		if (_isLoggedIn.value) sessionLifetime.activateInitialSession()
	}

	private fun storedInstanceUrl(): String =
		normalizeSubsonicInstanceUrl(settings.getString("instanceUrl", ""))

	/** Address of the configured music server. */
	fun serverUrl(): String = storedInstanceUrl()

	private fun createClient(
		instanceUrl: String,
		username: String,
		password: String,
	) = clientFactory.create(
		instanceUrl = instanceUrl,
		username = username,
		password = password,
		requestHeaders = preferenceManager.serverRequestHeadersMap()
	)

	suspend fun login(
		instanceUrl: String,
		username: String,
		password: String
	) {
		val normalizedInstanceUrl = normalizeSubsonicInstanceUrl(instanceUrl)
		val client = createClient(normalizedInstanceUrl, username, password)

		try {
			client.ping()
		} catch (e: Exception) {
			throw Exception(
				"Failed to connect to the instance. Please check your credentials and try again.",
				e
			)
		}

		transitionMutex.withLock {
			withContext(NonCancellable) {
				val accountChanged = _isLoggedIn.value && (
					storedInstanceUrl() != normalizedInstanceUrl ||
						settings.getString("username", "") != username
					)
				downloadAccountIdentity.deactivate()
				sessionLifetime.endSession()
				playbackAccountBoundary.transitionTo(musicDownloadOwnerId(normalizedInstanceUrl, username))
				if (accountChanged) {
					resetLibrarySyncTimes()
					artworkColorManager.clear()
				}

				settings["instanceUrl"] = normalizedInstanceUrl
				settings["username"] = username
				preferenceManager.serverPassword.set(password)

				clientSlot.swap(client)
				downloadAccountIdentity.activate(normalizedInstanceUrl, username)
				sessionLifetime.startSession()
				_isLoggedIn.value = true
			}
		}
	}

	suspend fun logout() {
		withContext(NonCancellable) {
			transitionMutex.withLock {
				downloadAccountIdentity.deactivate()
				sessionLifetime.endSession()
				playbackAccountBoundary.transitionTo(null)
				resetLibrarySyncTimes()
				artworkColorManager.clear()
				settings["username"] = null
				preferenceManager.serverPassword.set(null)
				clientSlot.swap(createClient(storedInstanceUrl(), "", ""))
				_isLoggedIn.value = false
			}
		}
	}

	/** Pending changes stay in the database: they belong to their account and wait for its return. */
	private fun resetLibrarySyncTimes() {
		preferenceManager.lastFullSyncTime = 0L
		preferenceManager.lastCompleteLibrarySyncTime = 0L
	}

	fun refreshClient() {
		clientSlot.swap(createClient(
			instanceUrl = storedInstanceUrl(),
			username = settings.getString("username", ""),
			password = preferenceManager.serverPassword.get().orEmpty(),
		))
	}

	internal suspend fun <T> withApi(block: suspend (SubsonicClient) -> T): T =
		clientSlot.withResource(block)

	suspend fun ping() {
		withApi { it.ping() }
	}

	fun getStreamUrl(id: String): String =
		clientSlot.snapshot().getStreamUrl(id)

	fun getStreamUrl(id: String, bitrate: Int, container: String?): String =
		clientSlot.snapshot().getStreamUrl(id, bitrate, container)

	fun getCoverArtUrl(coverArtId: String) = clientSlot.snapshot().getCoverArtUrl(
		coverArtId,
		auth = true,
		size = "${preferenceManager.coverArtQuality.value}"
	)
}
