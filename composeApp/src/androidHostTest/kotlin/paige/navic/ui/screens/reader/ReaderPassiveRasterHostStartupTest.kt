package paige.navic.ui.screens.reader

import android.app.Activity
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class ReaderPassiveRasterHostStartupTest {
	class DisplaylessActivity : Activity() {
		var denyDisplay = false
		override fun getSystemService(name: String): Any? =
			if (denyDisplay && name == DISPLAY_SERVICE) null else super.getSystemService(name)
	}

	@Test
	fun missingOffscreenDisplayReturnsUnavailableRatherThanCrashingTheReader() {
		val controller = Robolectric.buildActivity(DisplaylessActivity::class.java).setup()
		try {
			val activity = controller.get().apply { denyDisplay = true }
			assertNull(ReaderPassiveRasterWebViewHost.openOrNull(
				activity, "offscreen", ReaderPassiveRasterGeometry(32, 32, 0, 0, 32, 32)
			))
		} finally {
			controller.get().denyDisplay = false
			controller.pause().stop().destroy()
		}
	}
}
