package paige.navic.domain.manager

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SessionLogoutOrderingSourceTest {
	@Test
	fun logoutJoinsSessionBeforeClearingCredentialsAndKeepsPendingChanges() {
		val source = sourceFile().readText()
		val logout = source.substringAfter("suspend fun logout()")
			.substringBefore("fun refreshClient()")
		val endSession = logout.indexOf("sessionLifetime.endSession()")
		val clearQueue = logout.indexOf("resetLibrarySyncTimes()")
		val clearArtwork = logout.indexOf("artworkColorManager.clear()")
		val clearUsername = logout.indexOf("settings[\"username\"] = null")

		assertTrue(endSession >= 0)
		assertTrue(clearQueue > endSession)
		assertTrue(clearArtwork > clearQueue)
		assertTrue(clearUsername > clearArtwork)
		assertFalse("syncActionDao" in source, "Sign-out must keep changes that were not sent yet")
		assertTrue("withContext(NonCancellable)" in logout)
	}

	private fun sourceFile(): File = listOf(
		File("src/commonMain/kotlin/paige/navic/domain/manager/SessionManager.kt"),
		File("composeApp/src/commonMain/kotlin/paige/navic/domain/manager/SessionManager.kt")
	).firstOrNull { it.isFile }
		?: error("Unable to locate SessionManager.kt")
}
