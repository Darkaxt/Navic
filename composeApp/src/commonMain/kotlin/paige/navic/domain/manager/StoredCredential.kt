package paige.navic.domain.manager

import androidx.compose.runtime.mutableIntStateOf
import com.russhwolf.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.reflect.KProperty

/**
 * A secret kept in the credential store, which backups leave out. A value an older version left in the
 * preferences moves over at the first read, and leaves them only after the store has given it back.
 */
class StoredCredential(
	private val store: CredentialStore,
	private val key: String,
	private val settings: Settings,
	private val preferenceKey: String
) {
	private class Loaded(val value: String?)

	private val loaded = MutableStateFlow<Loaded?>(null)

	// Compose cannot observe the store; reading this makes the getter a snapshot read.
	private val revision = mutableIntStateOf(0)

	/** Null when no secret is stored, or when the store cannot read it on this device. */
	fun get(): String? {
		revision.intValue
		loaded.value?.let { return it.value }
		val secure = store.get(key)
		if (secure != null) {
			settings.remove(preferenceKey)
			loaded.compareAndSet(null, Loaded(secure))
			return secure
		}
		val old = settings.getStringOrNull(preferenceKey) ?: return null
		if (save(old)) loaded.compareAndSet(null, Loaded(old))
		return old
	}

	fun set(value: String?) {
		if (value == null) {
			store.remove(key)
			settings.remove(preferenceKey)
		} else if (!save(value)) {
			// The store does not work: keep the secret where it was before, not nowhere.
			store.remove(key)
			settings.putString(preferenceKey, value)
		}
		loaded.value = Loaded(value)
		revision.intValue++
	}

	private fun save(value: String): Boolean {
		if (!store.put(key, value) || store.get(key) != value) return false
		settings.remove(preferenceKey)
		return true
	}

	operator fun getValue(thisRef: Any, property: KProperty<*>): String = get().orEmpty()

	operator fun setValue(thisRef: Any, property: KProperty<*>, value: String) = set(value.ifEmpty { null })
}
