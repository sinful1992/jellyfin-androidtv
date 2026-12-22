package org.jellyfin.androidtv.util

import android.app.Activity
import android.app.Application
import android.hardware.display.DisplayManager
import android.view.Display
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.jellyfin.androidtv.preference.constant.RefreshRateSwitchingBehavior
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.shadows.ShadowLooper
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** When the HDR10 clip's hook runs, on a display at 60 Hz that also has 23.976 Hz (task 277). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DisplayModeSwitcherClipTests {
	/** Robolectric's activities have no display of their own on this SDK. */
	class ScreenActivity : Activity() {
		override fun getDisplay(): Display? = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
	}

	private val activity = Robolectric.buildActivity(ScreenActivity::class.java).setup().get()
	private val currentId = activity.display!!.mode.modeId
	private val filmId = currentId + 1
	private val calls = mutableListOf<String>()

	private fun mode(id: Int, rate: Float) = Display.Mode::class.java
		.getDeclaredConstructor(Int::class.java, Int::class.java, Int::class.java, Float::class.java)
		.apply { isAccessible = true }
		.newInstance(id, 3840, 2160, rate)

	/** The display is in the first mode, at [currentRate]; the other one is a film's 23.976 Hz. */
	private fun switcher(
		currentRate: Float = 60f,
		behavior: RefreshRateSwitchingBehavior = RefreshRateSwitchingBehavior.SCALE_ON_TV,
	): DisplayModeSwitcher {
		ShadowDisplayManager.setSupportedModes(activity.display!!.displayId, mode(currentId, currentRate), mode(filmId, 23.976f))
		ShadowLooper.idleMainLooper()
		return DisplayModeSwitcher(activity, behavior, modeTimeout = 10.milliseconds, settleDelay = Duration.ZERO)
	}

	/** Real items: mockk can't change classes inside Robolectric. */
	private fun film(rate: Float?): BaseItemDto {
		val video = Json.decodeFromString<MediaStream>(
			"""
			{"Type":"Video","Index":0,"Width":3840,"Height":2160,"RealFrameRate":$rate,"AverageFrameRate":$rate,
			"IsInterlaced":false,"IsDefault":true,"IsForced":false,"IsHearingImpaired":false,"IsExternal":false,
			"IsTextSubtitleStream":false,"SupportsExternalStream":false}
			"""
		)
		return BaseItemDto(id = UUID.randomUUID(), type = BaseItemKind.MOVIE, mediaStreams = listOf(video))
	}

	private val preferred get() = activity.window.attributes.preferredDisplayModeId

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
		assertEquals(filmId, preferred)
	}

	@Test
	fun `a player gone after the clip does not ask for the film's mode`() {
		assertFalse(switcher().play(23.976f, wanted = false))
		assertEquals(0, preferred)
	}

	@Test
	fun `no clip without a rate change`() {
		switcher().play(23.976f)
		assertEquals("the same film does get it with a change", 1, calls.size)
		calls.clear()
		activity.window.attributes = activity.window.attributes.apply { preferredDisplayModeId = 0 }

		switcher(currentRate = 23.976f).play(23.976f)
		switcher().play(59.94f)
		switcher().play(null)
		switcher(behavior = RefreshRateSwitchingBehavior.DISABLED).play(23.976f)
		assertEquals(emptyList<String>(), calls)
	}
}
