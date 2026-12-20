package org.jellyfin.androidtv.ui

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import org.jellyfin.androidtv.preference.UserPreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** The screensaver timer is shared by every activity (task 271): it must outlive the first one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScreensaverTimerTests {
	private val preferences = UserPreferences(RuntimeEnvironment.getApplication())
	private val tracker = InteractionTrackerViewModel(preferences)
	private val timeout = preferences[UserPreferences.screensaverInAppTimeout]

	private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

	/** As Android does when the activity that first asked for the tracker is closed. */
	private fun closeFirstActivity() = ViewModelStore().apply { put("tracker", tracker) }.clear()

	@Test
	fun `it starts after the timeout`() {
		pass(timeout - 1000)
		assertFalse(tracker.visible.value)
		pass(2000)
		assertTrue(tracker.visible.value)
	}

	@Test
	fun `it still starts after the first activity is closed`() {
		tracker.activityPaused = true
		closeFirstActivity()
		tracker.activityPaused = false
		pass(timeout + 1000)
		assertTrue(tracker.visible.value)
	}

	@Test
	fun `it does not start while the app is in the background`() {
		tracker.activityPaused = true
		closeFirstActivity()
		pass(timeout * 2)
		assertFalse(tracker.visible.value)
	}

	@Test
	fun `a key press starts the wait again, also after the first activity is closed`() {
		closeFirstActivity()
		tracker.notifyInteraction(canCancel = true)
		pass(timeout - 1000)
		tracker.notifyInteraction(canCancel = true)
		pass(timeout - 1000)
		assertFalse(tracker.visible.value)
		pass(2000)
		assertTrue(tracker.visible.value)
	}
}
