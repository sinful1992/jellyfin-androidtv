package org.jellyfin.androidtv.ui.player.video

import android.app.Application
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.preference.constant.RefreshRateSwitchingBehavior
import org.jellyfin.androidtv.ui.navigation.Destination
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationAction
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.navigation.NavigationRepositoryImpl
import org.jellyfin.androidtv.ui.playback.VideoQueueManager
import org.jellyfin.androidtv.util.LastVideo
import org.jellyfin.playback.core.PlaybackManager
import org.jellyfin.playback.core.PlayerState
import org.jellyfin.playback.core.model.PlayState
import org.jellyfin.playback.core.queue.QueueEntry
import org.jellyfin.playback.core.queue.QueueService
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * The player page when it is shown again after a stop (task 286). A stop clears the queue, so without a
 * lost HDMI link (another app on the box, the launcher) it stayed up as a black player.
 * The page is added without a container: its lifecycle is what is tested, not what it draws.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayerShownAgainTests {
	private val playState = MutableStateFlow(PlayState.STOPPED)
	private val entry = MutableStateFlow<QueueEntry?>(null)
	private val state = mockk<PlayerState>(relaxed = true).also { every { it.playState } returns playState }
	private val queue = mockk<QueueService>(relaxed = true).also { every { it.entry } returns entry }
	private val playback = mockk<PlaybackManager>(relaxed = true).also {
		every { it.state } returns state
		every { it.getService(QueueService::class) } returns queue
	}
	private val navigation = spyk<NavigationRepository>(NavigationRepositoryImpl(Destinations.home))
	private lateinit var activity: ActivityController<FragmentActivity>

	@Before
	fun setUp() {
		val film = BaseItemDto(
			id = UUID(0, 1),
			type = BaseItemKind.EPISODE,
			mediaStreams = listOf(mockk<MediaStream>(relaxed = true).also { every { it.type } returns MediaStreamType.VIDEO }),
		)
		every { state.stop() } answers {
			entry.value = null
			playState.value = PlayState.STOPPED
		}
		startKoin {
			modules(module {
				single { VideoQueueManager().apply { setCurrentVideoQueue(listOf(film)) } }
				single { LastVideo() }
				single { playback }
				single { navigation }
				single<ApiClient> { mockk(relaxed = true) }
				single<UserPreferences> {
					mockk(relaxed = true) {
						every { this@mockk[UserPreferences.refreshRateSwitchingBehavior] } returns RefreshRateSwitchingBehavior.DISABLED
					}
				}
			})
		}
		activity = Robolectric.buildActivity(FragmentActivity::class.java).setup()
	}

	@After
	fun tearDown() = stopKoin()

	private fun settle() = ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)

	private fun open(destination: Destination.Fragment): VideoPlayerFragment {
		navigation.navigate(destination)
		return show(destination)
	}

	private fun show(destination: Destination.Fragment): VideoPlayerFragment {
		val page = VideoPlayerFragment().apply { arguments = destination.arguments }
		activity.get().supportFragmentManager.beginTransaction().add(page, "player").commitNow()
		settle()
		return page
	}

	private fun play() {
		entry.value = mockk(relaxed = true)
		playState.value = PlayState.PLAYING
		settle()
	}

	@Test
	fun `a player stopped by another app leaves when it is shown again`() {
		open(Destinations.videoPlayerNew(0))
		play()

		activity.pause().stop()
		settle()
		verify(exactly = 0) { navigation.goBack() }

		activity.restart().start().resume()
		settle()
		verify(exactly = 1) { navigation.goBack() }
	}

	/** What the page host is told to show next. */
	private fun shown() = (navigation.currentAction.replayCache.last() as NavigationAction.NavigateFragment).destination

	// Seen on the SK4 with hero.96: Home during an episode, then an episode opened from outside the app.
	@Test
	fun `a page opened from the launcher while the player was hidden is not replaced by home`() {
		open(Destinations.videoPlayerNew(0))
		play()
		activity.pause().stop()

		val opened = Destinations.itemDetails(UUID(0, 2))
		navigation.reset(opened, true)
		activity.restart().start().resume()
		settle()

		assertEquals(opened, shown())
		verify(exactly = 0) { navigation.goBack() }
	}

	@Test
	fun `a page opened on top of the hidden player stays open`() {
		open(Destinations.videoPlayerNew(0))
		play()
		activity.pause().stop()

		val opened = Destinations.itemDetails(UUID(0, 2))
		navigation.navigate(opened)
		activity.restart().start().resume()
		settle()

		assertEquals(opened, navigation.currentDestination)
		verify(exactly = 0) { navigation.goBack() }
	}

	@Test
	fun `a hidden player that is the only page goes home when it is shown again`() {
		val player = Destinations.videoPlayerNew(0)
		navigation.reset(player, true)
		show(player)
		play()

		activity.pause().stop()
		activity.restart().start().resume()
		settle()

		assertEquals(Destinations.home, shown())
	}

	@Test
	fun `a pause without a stop keeps the player and plays on`() {
		open(Destinations.videoPlayerNew(0))
		play()

		activity.pause()
		settle()
		activity.resume()
		settle()

		verify(exactly = 0) { navigation.goBack() }
		verify(atLeast = 2) { state.unpause() }
	}

	@Test
	fun `a film waiting for the network is paused by standby and does not start by itself after`() {
		open(Destinations.videoPlayerNew(0))
		play()
		playState.value = PlayState.ERROR
		settle()
		clearMocks(state, answers = false)

		activity.pause()
		settle()
		verify(exactly = 1) { state.pause() }

		activity.resume()
		settle()
		verify(exactly = 0) { state.unpause() }
		verify(exactly = 0) { state.play() }
	}

	@Test
	fun `a stop before the queue went to the player keeps it, the film starts when it is back`() {
		val page = VideoPlayerFragment().apply { arguments = Destinations.videoPlayerNew(0).arguments }
		activity.pause().stop()
		activity.get().supportFragmentManager.beginTransaction().add(page, "player").setMaxLifecycle(page, Lifecycle.State.RESUMED).commitNowAllowingStateLoss()
		activity.restart().start().resume()
		settle()

		verify(exactly = 0) { navigation.goBack() }
		verify(exactly = 1) { queue.addSupplier(any()) }
	}

	@Test
	fun `a page rebuilt from the same destination after playback does not play its queue again`() {
		val destination = Destinations.videoPlayerNew(0)
		val first = open(destination)
		play()
		activity.get().supportFragmentManager.beginTransaction().remove(first).commitNow()
		settle()

		open(destination)

		verify(exactly = 1) { queue.addSupplier(any()) }
	}
}
