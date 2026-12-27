package org.jellyfin.androidtv.ui.itemdetail

import android.app.Application
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.data.model.DataRefreshService
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.preference.constant.ClockBehavior
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.util.MarkdownRenderer
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * The details page when the player over it closes (task 286, USER #20299): episode 3 was opened, episode 4
 * followed, the TV went to Netflix for ten seconds, and the app came back on episode 3's page.
 * The pages are added without a container: what they ask for is tested, not what they draw.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h540dp-land-xhdpi")
class DetailsPageAfterPlaybackTests {
	private val series = UUID(0, 1)
	private val e3 = episode(3)
	private val e4 = episode(4)
	private val refresh = DataRefreshService()
	private val asked = mutableListOf<UUID>()
	private val answers = mutableListOf<(BaseItemDto?) -> Unit>()
	private var navigatedBack = false
	private lateinit var activity: FragmentActivity

	private fun episode(number: Long, of: UUID = series) = BaseItemDto(id = UUID(1, number), type = BaseItemKind.EPISODE, seriesId = of)

	@Before
	fun setUp() {
		startKoin {
			modules(module {
				single { refresh }
				single<NavigationRepository> { mockk(relaxed = true) { every { goBack() } answers { navigatedBack = true; true } } }
				single<UserPreferences> { mockk(relaxed = true) { every { this@mockk[UserPreferences.clockBehavior] } returns ClockBehavior.NEVER } }
				single<MarkdownRenderer> { mockk(relaxed = true) }
			})
		}
		// Every item the page asks the server for. Left unanswered: a page in these tests is given its item.
		mockkStatic("org.jellyfin.androidtv.ui.itemdetail.FullDetailsFragmentHelperKt")
		every { any<FullDetailsFragment>().getItem(any(), any()) } answers {
			asked += secondArg<UUID>()
			answers += thirdArg<(BaseItemDto?) -> Unit>()
		}
		activity = Robolectric.buildActivity(FragmentActivity::class.java).apply { get().setTheme(R.style.Theme_Jellyfin) }.setup().get()
	}

	@After
	fun tearDown() {
		stopKoin()
		unmockkAll()
	}

	private val manager get() = activity.supportFragmentManager

	/** Open the page of [item] the way the app does, with the destination's own arguments. */
	private fun open(item: BaseItemDto): FullDetailsFragment {
		val page = FullDetailsFragment().apply { arguments = Destinations.itemDetails(item.id).arguments }
		manager.beginTransaction().add(page, null).commitNow()
		page.mBaseItem = item
		settle()
		asked.clear()
		return page
	}

	private fun settle() = ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
	private fun cover(page: FullDetailsFragment) = manager.beginTransaction().detach(page).commitNow()
	private fun show(page: FullDetailsFragment) = manager.beginTransaction().attach(page).commitNow()
	private fun argument(page: FullDetailsFragment) = page.requireArguments().getString("ItemId")

	/** Move the page's last load into the past, for playback that ended [secondsAgo]. */
	private fun played(page: FullDetailsFragment, item: BaseItemDto, secondsAgo: Long) {
		loadedAt(page, Instant.now().minusSeconds(3600))
		refresh.lastPlayedItem = item
		ended(Instant.now().minusSeconds(secondsAgo))
	}

	private fun ended(time: Instant) {
		refresh.lastPlayback = time
		refresh.lastPlayedItemEnded = time
	}

	private fun loadedAt(page: FullDetailsFragment, time: Instant) =
		FullDetailsFragment::class.java.getDeclaredField("mLastUpdated").apply { isAccessible = true }.set(page, time)

	@Test
	fun `back from another app ten seconds after episode 4 stopped, the page asks for episode 4 only`() {
		val page = open(e3)
		cover(page)
		played(page, e4, secondsAgo = 10)

		show(page)
		settle()

		assertEquals(listOf(e4.id), asked)
		assertNull(refresh.lastPlayedItem)
	}

	@Test
	fun `the page still shows episode 4 after another page was opened over it`() {
		val page = open(e3)
		cover(page)
		played(page, e4, secondsAgo = 10)
		show(page)
		page.mBaseItem = e4
		settle()
		asked.clear()

		cover(page)
		show(page)
		settle()

		assertEquals(listOf(e4.id), asked)
		assertEquals(e4.id.toString(), argument(page))
	}

	@Test
	fun `a stop recorded after the view was built still switches the page`() {
		val page = open(e3)
		cover(page)
		loadedAt(page, Instant.now().minusSeconds(3600))
		refresh.lastPlayedItem = e4

		show(page)
		ended(Instant.now())
		settle()

		assertEquals(listOf(e3.id, e4.id), asked)
		assertEquals(e4.id.toString(), argument(page))
	}

	@Test
	fun `an answer for episode 3 that arrives after the switch is dropped`() {
		val page = open(e3)
		cover(page)
		loadedAt(page, Instant.now().minusSeconds(3600))
		refresh.lastPlayedItem = e4
		show(page)
		val late = answers.last()
		ended(Instant.now())
		settle()
		page.mBaseItem = e4

		late(e3)
		late(null)

		assertEquals(e4.id, page.mBaseItem.id)
		assertEquals(false, navigatedBack)
	}

	@Test
	fun `after a switch the refresh reads the new episode, also while the page still holds the old one`() {
		val page = open(e3)
		cover(page)
		played(page, e4, secondsAgo = 0)

		show(page)
		settle()

		assertEquals(listOf(e4.id, e4.id), asked)
	}

	@Test
	fun `the page's own episode stays, and a page further back does not switch to it`() {
		val back = open(e3)
		cover(back)
		val page = open(e4)
		cover(page)
		loadedAt(back, Instant.now().minusSeconds(3600))
		played(page, e4, secondsAgo = 10)

		show(page)
		settle()
		assertEquals(listOf(e4.id), asked)
		cover(page)
		asked.clear()
		show(back)
		settle()

		assertEquals(listOf(e3.id), asked)
	}

	@Test
	fun `an episode of another series does not take over the page`() {
		val page = open(e3)
		cover(page)
		played(page, episode(9, of = UUID(0, 2)), secondsAgo = 10)

		show(page)
		settle()

		assertEquals(listOf(e3.id), asked)
		assertNotNull(refresh.lastPlayedItem)
	}

	// Episode 4 was played from home, so no page consumed it. Marking watched writes lastPlayback (linus, review).
	private fun markedWatched(page: FullDetailsFragment) {
		refresh.lastPlayedItem = e4
		refresh.lastPlayedItemEnded = Instant.now().minusSeconds(600)
		loadedAt(page, Instant.now().minusSeconds(60))
		refresh.lastPlayback = Instant.now().minusSeconds(30)
	}

	@Test
	fun `marking an episode watched does not turn its page into the one played before, another page and Back`() {
		val e5 = episode(5)
		val page = open(e5)
		markedWatched(page)

		cover(page)
		show(page)
		settle()

		assertEquals(listOf(e5.id), asked)
		assertEquals(e5.id.toString(), argument(page))
	}

	@Test
	fun `marking an episode watched does not turn its page into the one played before, app left and back`() {
		val e5 = episode(5)
		val page = open(e5)
		markedWatched(page)

		manager.beginTransaction().setMaxLifecycle(page, Lifecycle.State.STARTED).commitNow()
		manager.beginTransaction().setMaxLifecycle(page, Lifecycle.State.RESUMED).commitNow()
		settle()

		assertEquals(listOf(e5.id), asked)
		assertEquals(e5.id.toString(), argument(page))
	}

	@Test
	fun `the load time is only ever one taken before the playback was read`() {
		val source = File("src/main/java/org/jellyfin/androidtv/ui/itemdetail/FullDetailsFragment.java").readText()

		val values = Regex("mLastUpdated = (.*);").findAll(source).map { it.groupValues[1] }.toList()

		assertEquals(listOf("loadedAt", "refreshedAt", "refreshedAt"), values)
	}

	@Test
	fun `a page opened fresh shows its own episode, whatever played before`() {
		refresh.lastPlayedItem = e4
		ended(Instant.now().minusSeconds(10))

		val page = FullDetailsFragment().apply { arguments = Destinations.itemDetails(e3.id).arguments }
		manager.beginTransaction().add(page, null).commitNow()
		settle()

		assertEquals(listOf(e3.id), asked)
	}
}
