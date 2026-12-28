package paige.navic.ui.screens.reader

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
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

	@Test
	fun thePageIsDrawnAtFullSizeAndOnlyTheCopyIsSmall() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val scales = mutableListOf<Float>()
		val page = object : View(activity) {
			override fun draw(canvas: Canvas) {
				val values = FloatArray(9)
				@Suppress("DEPRECATION")
				canvas.matrix.getValues(values)
				scales += values[Matrix.MSCALE_X]
				canvas.drawColor(Color.BLUE)
			}
		}
		activity.setContentView(page)
		page.layout(0, 0, 805, 403)
		scales.clear()

		val copy = assertNotNull(readerDrawViewBackdrop(page)).image.asAndroidBitmap()

		assertEquals(listOf(1f), scales)
		assertEquals(100 to 50, copy.width to copy.height)
		assertEquals(Color.BLUE, copy.getPixel(50, 25))
	}
}
