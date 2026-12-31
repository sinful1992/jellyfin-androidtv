package org.jellyfin.androidtv.ui.composable

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.jellyfin.playback.core.PlaybackManager
import org.jellyfin.playback.core.model.PlayState
import org.jellyfin.playback.core.model.PositionInfo
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Task 293: the time stood still on a skip made while paused, until Play. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PausedPositionTests {
	private val playState = MutableStateFlow(PlayState.PAUSED)
	private var position = 10.seconds
	private var reads = 0
	private val shown = mutableListOf<Duration>()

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
		val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
		activity.setContent {
			val info = rememberPlayerPositionInfo(manager)
			shown += info.value.active
		}
		pass(400)
	}

	/** Compose's dispatcher has no clock of its own, so its delays run in real time. */
	private fun pass(ms: Long) = repeat((ms / 20).toInt()) {
		Thread.sleep(20)
		ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
	}

	@Test
	fun `a skip while paused moves the time`() {
		show()
		position = 40.seconds
		pass(600)
		assertEquals(40.seconds, shown.last())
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
		pass(1500)
		assertEquals(11.seconds, shown.last())
	}
}
