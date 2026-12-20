package org.jellyfin.androidtv.ui.itemhandling

import android.app.Application
import androidx.leanback.widget.ObjectAdapter
import androidx.leanback.widget.Presenter
import io.mockk.mockk
import org.jellyfin.androidtv.ui.presentation.MutableObjectAdapter
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

/** Seasons read again after playback (task 252): a new count must not move the row's selection. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SeasonsRefreshTests {
	private fun season(number: Int, unwatched: Int) = BaseItemDtoBaseRowItem(BaseItemDto(
		id = UUID(0, number.toLong()),
		type = BaseItemKind.SEASON,
		name = "Season $number",
		indexNumber = number,
		userData = UserItemDataDto(
			unplayedItemCount = unwatched,
			playbackPositionTicks = 0,
			playCount = 0,
			isFavorite = false,
			played = unwatched == 0,
			key = "$number",
			itemId = UUID(0, number.toLong()),
		),
	))

	private fun changes(new: List<Any>, same: (Any, Any) -> Boolean = ::isSameItem): List<String> {
		val adapter = MutableObjectAdapter<Any>(mockk<Presenter>(relaxed = true))
		adapter.replaceAll(listOf(season(1, 0), season(2, 5), season(3, 5)))
		val seen = mutableListOf<String>()
		adapter.registerObserver(object : ObjectAdapter.DataObserver() {
			// Every callback: one left to its default would turn into onChanged and go unseen
			override fun onChanged() { seen += "changed all" }
			override fun onItemMoved(from: Int, to: Int) { seen += "moved $from to $to" }
			override fun onItemRangeChanged(position: Int, count: Int) { seen += "changed $position+$count" }
			override fun onItemRangeChanged(position: Int, count: Int, payload: Any?) { seen += "changed $position+$count" }
			override fun onItemRangeInserted(position: Int, count: Int) { seen += "inserted $position+$count" }
			override fun onItemRangeRemoved(position: Int, count: Int) { seen += "removed $position+$count" }
		})
		adapter.replaceAll(new, same)
		return seen
	}

	@Test
	fun `a season with a new count changes in place, the others are left alone`() {
		val new = listOf(season(1, 0), season(2, 4), season(3, 5))
		assertEquals(listOf("changed 1+1"), changes(new))
		// The bug: compared as a whole, the season is taken out and put back
		assertTrue(changes(new) { old, other -> old == other }.any { it.startsWith("removed") })
	}

	@Test
	fun `nothing new, nothing redrawn`() =
		assertEquals(emptyList<String>(), changes(listOf(season(1, 0), season(2, 5), season(3, 5))))

	@Test
	fun `a new season is only an insert`() =
		assertEquals(listOf("inserted 3+1"), changes(listOf(season(1, 0), season(2, 5), season(3, 5), season(4, 8))))

	@Test
	fun `items without an id are not taken for each other`() = assertFalse(isSameItem(Any(), Any()))

	// The pages need Koin and the server, so this checks their wiring in the source
	@Test
	fun `the seasons of all three pages are read that way`() {
		val root = "src/main/java/org/jellyfin/androidtv/ui"
		// The default for every list since task 271, so no list may bring its own
		val helper = File("$root/itemhandling/ItemRowAdapterHelper.kt").readText()
		assertEquals(1, Regex("areItemsTheSame: .*= ::isSameItem").findAll(helper).count())
		assertFalse(helper.contains(Regex("areItemsTheSame = ")))
		assertTrue(File("$root/browsing/GenericFolderFragment.kt").readText().contains("GetSeasonsRequest("))
	}
}
