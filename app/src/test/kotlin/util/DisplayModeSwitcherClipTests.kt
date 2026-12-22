package org.jellyfin.androidtv.util

import android.app.Activity
import android.app.Application
import android.view.Display
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.jellyfin.androidtv.preference.constant.RefreshRateSwitchingBehavior
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** When the HDR10 clip's hook runs, on a display at 60 Hz that also has 23.976 Hz (task 277). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DisplayModeSwitcherClipTests {
	private val real = Robolectric.buildActivity(Activity::class.java).setup().get()
	private val calls = mutableListOf<String>()

	private fun mode(id: Int, rate: Float) = mockk<Display.Mode> {
		every { modeId } returns id
		every { physicalWidth } returns 3840
		every { physicalHeight } returns 2160
		every { refreshRate } returns rate
	}

	private fun switcher(currentId: Int = 1, behavior: RefreshRateSwitchingBehavior = RefreshRateSwitchingBehavior.SCALE_ON_TV): DisplayModeSwitcher {
		val modes = arrayOf(mode(1, 60f), mode(2, 23.976f))
		val display = mockk<Display> {
			every { supportedModes } returns modes
			every { mode } returns modes.first { it.modeId == currentId }
		}
		val activity = mockk<Activity> {
			every { this@mockk.display } returns display
			every { window } returns real.window
			every { getSystemService(any<Class<*>>()) } returns null
		}
		return DisplayModeSwitcher(activity, behavior, modeTimeout = 10.milliseconds, settleDelay = Duration.ZERO)
	}

	private fun film(rate: Float?): BaseItemDto {
		val video = mockk<MediaStream> {
			every { type } returns MediaStreamType.VIDEO
			every { width } returns 3840
			every { height } returns 2160
			every { realFrameRate } returns rate
			every { averageFrameRate } returns rate
		}
		return mockk { every { mediaStreams } returns listOf(video) }
	}

	private val preferred get() = real.window.attributes.preferredDisplayModeId

	private fun DisplayModeSwitcher.play(rate: Float?, wanted: Boolean = true) = runBlocking {
		switchFor(film(rate)) {
			calls += "clip at $preferred"
			wanted
		}
	}

	@Test
	fun `the clip runs in the old mode, before the film's mode is asked for`() {
		assertTrue(switcher().play(23.976f))
		assertEquals(listOf("clip at 0"), calls)
		assertEquals(2, preferred)
	}

	@Test
	fun `a player gone after the clip does not ask for the film's mode`() {
		assertFalse(switcher().play(23.976f, wanted = false))
		assertEquals(0, preferred)
	}

	@Test
	fun `no clip without a rate change`() {
		switcher(currentId = 2).play(23.976f)
		switcher().play(59.94f)
		switcher().play(null)
		switcher(behavior = RefreshRateSwitchingBehavior.DISABLED).play(23.976f)
		assertEquals(emptyList<String>(), calls)
	}
}
