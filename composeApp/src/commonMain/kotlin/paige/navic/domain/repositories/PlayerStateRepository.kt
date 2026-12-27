package paige.navic.domain.repositories

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class PlayerStateRepository(
	private val dataStore: DataStore<Preferences>
) {
	private val stateKey = stringPreferencesKey("player_ui_state_key")
	private val writer = Mutex()
	private var uiOwnsState = false

	// The process-wide player model takes over before its initial read. A service-only
	// restore may checkpoint until then, but cannot publish over the model's queue.
	suspend fun loadStateForUi(): String? = writer.withLock {
		uiOwnsState = true
		loadState()
	}

	suspend fun saveState(stateJson: String) {
		writer.withLock {
			uiOwnsState = true
			dataStore.edit { prefs -> prefs[stateKey] = stateJson }
		}
	}

	internal suspend fun saveResumedState(
		expectedJson: String,
		stateJson: String,
		isStillCurrent: () -> Boolean
	): Boolean = writer.withLock {
		if (uiOwnsState) return@withLock false
		var written = false
		dataStore.edit { prefs ->
			if (prefs[stateKey] == expectedJson && isStillCurrent()) {
				prefs[stateKey] = stateJson
				written = true
			}
		}
		written
	}

	suspend fun loadState(): String? {
		return dataStore.data.map { prefs ->
			prefs[stateKey]
		}.firstOrNull()
	}

	suspend fun clearState() {
		writer.withLock {
			uiOwnsState = true
			dataStore.edit { prefs -> prefs.remove(stateKey) }
		}
	}

	companion object {
		const val DATASTORE_FILE_NAME = "playback_session.preferences_pb"
	}
}
