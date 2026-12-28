package paige.navic.ui.screens.reader

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.View
import androidx.compose.ui.graphics.asAndroidBitmap
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderPageBackdropWindowTest {
	// The copy shrank the window's own background to an eighth; after Home and back the whole app
	// was clipped to that corner.
	@Test
	fun theCopyShowsTheWindowBackgroundAndLeavesItsSizeAlone() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val page = View(activity)
		activity.setContentView(page)
		val window = activity.window.decorView
		val background = ColorDrawable(Color.RED)
		window.background = background
		window.measure(
			View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY)
		)
		window.layout(0, 0, 800, 400)
		background.setBounds(0, 0, 800, 400)

		val copy = assertNotNull(readerDrawViewBackdrop(page)).image.asAndroidBitmap()

		assertEquals(Rect(0, 0, 800, 400), background.bounds)
		assertEquals(Color.RED, copy.getPixel(0, 0))
		assertEquals(Color.RED, copy.getPixel(copy.width - 1, copy.height - 1))
	}
}
