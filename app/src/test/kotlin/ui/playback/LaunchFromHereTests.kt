package org.jellyfin.androidtv.ui.playback

import android.app.Application
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.ui.navigation.Destination
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaType
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

/** Task 293: "Play from here" in a list of videos, see [PlayFromHereTests] for the queue itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LaunchFromHereTests {
	private val videos = (1..5).map { number ->
		BaseItemDto(id = UUID(0, number.toLong()), type = BaseItemKind.MOVIE, mediaType = MediaType.VIDEO)
	}
	private val queue = VideoQueueManager()
	private val destination = slot<Destination.Fragment>()
	private val navigation = mockk<NavigationRepository>(relaxed = true) {
		every { currentDestination } returns null
		every { navigate(capture(destination), any()) } returns Unit
	}
	private val preferences = mockk<UserPreferences> { every { get(UserPreferences.useExternalPlayer) } returns false }
	private val launcher = PlaybackLauncher(mockk(relaxed = true), queue, navigation, preferences)
	private val context = RuntimeEnvironment.getApplication()
	private val startMs get() = destination.captured.arguments.getInt("position")

	@Test
	fun `the queue starts at the chosen video, at its place`() {
		launcher.launch(context, videos, 90_000, itemsPosition = 3)
		assertEquals(videos.drop(3), queue.getRemainingVideoQueue())
		assertEquals(90_000, startMs)
	}

	@Test
	fun `without a choice the whole list plays`() {
		launcher.launch(context, videos)
		assertEquals(videos, queue.getRemainingVideoQueue())
	}

	@Test
	fun `shuffled, no video is left out and none starts at another one's place`() {
		repeat(20) {
			launcher.launch(context, videos, 90_000, itemsPosition = 3, shuffle = true)
			assertEquals(videos.toSet(), queue.getRemainingVideoQueue().toSet())
			assertEquals(0, startMs)
		}
	}
}
