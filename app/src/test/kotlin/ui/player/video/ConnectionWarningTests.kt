package org.jellyfin.androidtv.ui.player.video

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import org.jellyfin.androidtv.ui.base.JellyfinTheme
import org.jellyfin.playback.core.model.ConnectionState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit

/** The warning as drawn on a 1080p TV (task 297): in the middle, large, and gone with the cause. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h540dp-land-xhdpi")
class ConnectionWarningTests {
	private var connection by mutableStateOf(ConnectionState.CONNECTED)
	private var missing by mutableStateOf<MissingConnection?>(null)
	private var controller: ActivityController<ComponentActivity>? = null

	@After
	fun tearDown() {
		controller?.pause()?.stop()?.destroy()
	}

	private fun ComposeView.draw(): Bitmap {
		repeat(20) {
			ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
			measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
			layout(0, 0, 1920, 1080)
		}
		Assume.assumeTrue("Compose did not compose in this JVM", childCount > 0)
		return Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).also { draw(Canvas(it).apply { drawColor(Color.BLUE) }) }
	}

	/** Left, top, right and bottom of the card: everything unlike the picture in the corner, dimmed or not. */
	private fun Bitmap.bounds(): List<Int>? {
		val picture = getPixel(0, 0)
		val changed = (0 until width * height step 2).filter { getPixel(it % width, it / width) != picture }
		if (changed.isEmpty()) return null
		return listOf(changed.minOf { it % width }, changed.first() / width, changed.maxOf { it % width }, changed.last() / width)
	}

	@Test
	fun `the warning is in the middle while there is no connection`() {
		// The sign that turns asks for a next frame for ever: one frame each 16 ms, or the clock never gets there
		ShadowChoreographer.setPaused(true)
		ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))

		val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().also { controller = it }.get()
		val view = ComposeView(activity).also {
			it.setContent {
				JellyfinTheme {
					Box(Modifier.fillMaxSize()) { ConnectionWarning(connection, missing, Modifier.align(Alignment.Center)) }
				}
			}
			activity.setContentView(it)
		}
		view.draw().let {
			assertEquals(Color.BLUE, it.getPixel(0, 0))
			assertEquals(null, it.bounds())
		}

		val reasons = listOf(null) + MissingConnection.entries
		for (state in listOf(ConnectionState.WAITING, ConnectionState.LOST)) for (reason in reasons) {
			connection = state
			missing = reason
			val drawn = view.draw()
			System.getenv("WARNING_SHOT")?.let { dir ->
				File(dir, "$state-$reason.png").outputStream().use { drawn.compress(Bitmap.CompressFormat.PNG, 100, it) }
			}
			assertTrue("$state: the picture is dimmed but visible", Color.blue(drawn.getPixel(0, 0)) in 80..180)
			val (left, top, right, bottom) = requireNotNull(drawn.bounds())
			assertTrue("$state across: $left..$right", left > 200 && kotlin.math.abs(left - (1919 - right)) <= 4)
			assertTrue("$state down: $top..$bottom", top > 250 && kotlin.math.abs(top - (1079 - bottom)) <= 4)
			assertTrue("$state is large: ${right - left} x ${bottom - top}", right - left > 500 && bottom - top > 250)
		}

		connection = ConnectionState.CONNECTED
		view.draw().let {
			assertEquals(Color.BLUE, it.getPixel(0, 0))
			assertEquals(null, it.bounds())
		}
	}
}
