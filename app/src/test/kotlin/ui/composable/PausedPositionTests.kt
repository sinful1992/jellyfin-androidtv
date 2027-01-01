package org.jellyfin.androidtv.ui.composable

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.jellyfin.playback.core.PlaybackManager
import org.jellyfin.playback.core.model.PlayState
import org.jellyfin.playback.core.model.PositionInfo
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Task 293: the time and the bar stood still on a skip made while paused, until Play. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PausedPositionTests {
	private val playState = MutableStateFlow(PlayState.PAUSED)
	private var position = 10.seconds
	private var reads = 0
	private val shown = mutableListOf<Duration>()
	private val bar = mutableListOf<Float>()
	private lateinit var screen: ActivityController<ComponentActivity>

	/**
	 * Compose's dispatcher lives on into the next test. Work of a screen that is still open when the
	 * looper is reset is lost, and the dispatcher then waits for it and runs nothing any more.
	 */
	@After
	fun closeScreen() {
		screen.pause().stop().destroy()
		pass(400)
	}

	private fun show() {
		val manager = mockk<PlaybackManager> {
			every { state } returns mockk {
				every { playState } returns this@PausedPositionTests.playState
				every { positionInfo } answers {
					reads++
					PositionInfo(position, position, 90.minutes)
				}
			}
		}
		screen = Robolectric.buildActivity(ComponentActivity::class.java).setup()
		screen.get().setContent {
			val info = rememberPlayerPositionInfo(manager)
			shown += info.value.active
			val playState by manager.state.playState.collectAsState()
			bar += rememberSteppedPlayerProgress(manager, playState).value
		}
		// Drawn, and the bar has read the position for the first time
		until { bar.lastOrNull()?.let { it > 0f } == true }
		pass(400)
	}

	/** Compose's dispatcher has no clock of its own, so its delays run in real time. */
	private fun pass(ms: Long) = repeat((ms / 20).toInt()) {
		Thread.sleep(20)
		ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
	}

	/** Waits for a change that has to come; on a busy machine that takes longer than the interval. */
	private fun until(condition: () -> Boolean) {
		val end = System.nanoTime() + 20.seconds.inWholeNanoseconds
		while (!condition() && System.nanoTime() < end) pass(20)
	}

	@Test
	fun `a skip while paused moves the time`() {
		show()
		position = 40.seconds
		until { shown.last() == 40.seconds }
		assertEquals(40.seconds, shown.last())
	}

	@Test
	fun `a skip while paused moves the bar`() {
		show()
		position = 45.minutes
		until { bar.last() == 0.5f }
		assertEquals(0.5f, bar.last())
	}

	@Test
	fun `a skip while there is no connection moves the time and the bar`() {
		playState.value = PlayState.ERROR
		show()
		position = 45.minutes
		until { shown.last() == 45.minutes && bar.last() == 0.5f }
		assertEquals(45.minutes, shown.last())
		assertEquals(0.5f, bar.last())
	}

	@Test
	fun `an unchanged position redraws nothing`() {
		show()
		val drawn = shown.size
		pass(2_000)
		assertEquals(drawn, shown.size)
	}

	@Test
	fun `nothing is read once playback stopped`() {
		show()
		playState.value = PlayState.STOPPED
		pass(1000)
		val before = reads
		pass(2_000)
		assertEquals(before, reads)
	}

	@Test
	fun `the time runs on while playing`() {
		playState.value = PlayState.PLAYING
		show()
		position = 11.seconds
		until { shown.last() == 11.seconds }
		assertEquals(11.seconds, shown.last())
	}

	@Test
	fun `the bar runs on while playing`() {
		playState.value = PlayState.PLAYING
		show()
		position = 45.minutes
		until { bar.last() == 0.5f }
		assertEquals(0.5f, bar.last())
	}
}
