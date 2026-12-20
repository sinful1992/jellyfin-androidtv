package org.jellyfin.androidtv.ui.base

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import org.jellyfin.androidtv.ui.base.form.Checkbox
import org.jellyfin.androidtv.ui.base.form.RadioButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** A ticked box in Settings is blue, as drawn (task 271). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h540dp-land-xhdpi")
class SelectionControlColorTests {
	private var checked by mutableStateOf(false)

	private fun show(content: @Composable () -> Unit): ComposeView {
		val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
		return ComposeView(activity).also {
			it.setContent { JellyfinTheme { content() } }
			activity.setContentView(it)
		}
	}

	/** Blue pixels, a share of the 36 x 36 px control, once the animation is over. */
	private fun ComposeView.blue(): Float {
		repeat(40) {
			ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
			measure(View.MeasureSpec.makeMeasureSpec(36, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(36, View.MeasureSpec.EXACTLY))
			layout(0, 0, 36, 36)
		}
		Assume.assumeTrue("Compose did not compose in this JVM", childCount > 0)
		val drawn = Bitmap.createBitmap(36, 36, Bitmap.Config.ARGB_8888).also { draw(Canvas(it).apply { drawColor(Color.BLACK) }) }
		val pixels = (0 until 36 * 36).map { drawn.getPixel(it % 36, it / 36) }
		return pixels.count { Color.blue(it) > 150 && Color.red(it) < 60 } / pixels.size.toFloat()
	}

	private fun check(control: @Composable () -> Unit) {
		val view = show(control)
		assertEquals("unticked", 0f, view.blue(), 0f)
		checked = true
		view.blue().let { assertTrue("ticked: $it blue", it > 0.4f) }
		checked = false
		assertEquals("unticked again", 0f, view.blue(), 0f)
	}

	@Test
	fun `a ticked checkbox is blue`() = check { Checkbox(checked = checked, modifier = Modifier.size(18.dp)) }

	@Test
	fun `a chosen radio button is blue`() = check { RadioButton(checked = checked, modifier = Modifier.size(18.dp)) }
}
