package paige.navic.domain.manager

import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class StoredCredentialTest {
	private class Store(var works: Boolean = true) : CredentialStore {
		val values = mutableMapOf<String, String>()
		override fun get(key: String) = values[key]
		override fun put(key: String, value: String) = works.also { if (it) values[key] = value }
		override fun remove(key: String) = true.also { values.remove(key) }
	}

	private val store = Store()

	private fun credential(settings: MapSettings) = StoredCredential(store, "secure", settings, "password")

	@Test
	fun anOldPasswordMovesOutOfThePreferences() {
		val settings = MapSettings("password" to "secret")
		assertEquals("secret", credential(settings).get())
		assertEquals("secret", store.values["secure"])
		assertFalse(settings.hasKey("password"))
		assertEquals("secret", credential(settings).get())
	}

	@Test
	fun aMoveCutShortIsFinishedAtTheNextStart() {
		store.values["secure"] = "secret"
		val settings = MapSettings("password" to "secret")
		assertEquals("secret", credential(settings).get())
		assertFalse(settings.hasKey("password"))
	}

	@Test
	fun aStoreThatFailsLosesNeitherAnOldNorANewPassword() {
		store.works = false
		val settings = MapSettings("password" to "old")
		assertEquals("old", credential(settings).get())
		credential(settings).set("new")
		assertEquals("new", credential(settings).get())
		store.works = true
		assertEquals("new", credential(settings).get())
		assertFalse(settings.hasKey("password"))
	}

	@Test
	fun signingOutClearsBothPlaces() {
		val settings = MapSettings("password" to "secret")
		val password = credential(settings)
		password.set(null)
		assertNull(password.get())
		assertNull(credential(settings).get())
	}
}
