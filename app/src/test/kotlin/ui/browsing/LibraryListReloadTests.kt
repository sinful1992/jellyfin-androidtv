package org.jellyfin.androidtv.ui.browsing

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.leanback.widget.ItemBridgeAdapter
import androidx.leanback.widget.Presenter
import androidx.leanback.widget.VerticalGridView
import org.jellyfin.androidtv.ui.itemhandling.isSameItem
import org.jellyfin.androidtv.ui.itemhandling.BaseItemDtoBaseRowItem
import org.jellyfin.androidtv.ui.presentation.MutableObjectAdapter
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper
import java.io.File
import java.time.Duration
import java.util.UUID

private const val COLUMNS = 7
private const val CARD_WIDTH = 200
private const val CARD_HEIGHT = 300

/** The Shows list loaded again while it is open (task 271): hero.53 crashed on the bedroom TV, "Invalid item position -1". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LibraryListReloadTests {
	/** What the page is doing when the new list arrives. */
	private enum class Page { LIST_FOCUSED, TOOLBAR_FOCUSED, POSTER_LOADING }

	private class CardPresenter : Presenter() {
		override fun onCreateViewHolder(parent: ViewGroup) = ViewHolder(View(parent.context).apply {
			isFocusable = true
			isFocusableInTouchMode = true
			layoutParams = ViewGroup.LayoutParams(CARD_WIDTH, CARD_HEIGHT)
		})

		override fun onBindViewHolder(viewHolder: ViewHolder, item: Any?) = Unit
		override fun onUnbindViewHolder(viewHolder: ViewHolder) = Unit
	}

	private fun show(number: Int, unwatched: Int = 5) = BaseItemDtoBaseRowItem(BaseItemDto(
		id = UUID(0, number.toLong()),
		type = BaseItemKind.SERIES,
		name = "Show $number",
		userData = UserItemDataDto(
			unplayedItemCount = unwatched,
			playbackPositionTicks = 0,
			playCount = 0,
			isFavorite = false,
			played = false,
			key = "$number",
			itemId = UUID(0, number.toLong()),
		),
	))

	private val shows = (0 until 47).map { show(it) }

	/** Opens the list at [selected], loads [new] into it and returns what that threw. */
	private fun reload(selected: Int, new: List<Any>, same: (Any, Any) -> Boolean, animate: Boolean, page: Page): Throwable? {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val adapter = MutableObjectAdapter<Any>(CardPresenter())
		adapter.replaceAll(shows)
		val grid = VerticalGridView(activity).apply {
			setNumColumns(COLUMNS)
			setColumnWidth(CARD_WIDTH)
			setAnimateChildLayout(animate)
			this.adapter = ItemBridgeAdapter(adapter)
			setExtraLayoutSpace(821 / 4)
			selectedPosition = selected
		}
		val button = View(activity).apply { isFocusable = true; isFocusableInTouchMode = true }
		activity.setContentView(FrameLayout(activity).apply {
			addView(button, 100, 50)
			addView(grid, 1896, 821)
		})
		fun layout() {
			// A change is laid out on the next frame, as on the TV
			shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
			grid.measure(
				View.MeasureSpec.makeMeasureSpec(1896, View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(821, View.MeasureSpec.EXACTLY),
			)
			grid.layout(0, 0, 1896, 821)
		}
		layout()
		assertTrue(if (page == Page.TOOLBAR_FOCUSED) button.requestFocus() else grid.requestFocus())
		assertEquals(page != Page.TOOLBAR_FOCUSED, grid.hasFocus())
		layout()

		return runCatching {
			adapter.replaceAll(new, same)
			if (page == Page.POSTER_LOADING) grid.getChildAt(0).requestLayout()
			layout()
			assertEquals(new.size, grid.adapter!!.itemCount)
		}.exceptionOrNull()
	}

	private val whole = { old: Any, new: Any -> old == new }
	private fun changed(index: Int) = shows.mapIndexed { i, item -> if (i == index) show(i, unwatched = 4) else item }
	private fun removed(index: Int) = shows.filterIndexed { i, _ -> i != index }

	/** Every place the list can be opened at, with every show before it. */
	private fun failures(new: (Int) -> List<Any>, same: (Any, Any) -> Boolean, animate: Boolean, page: Page) = buildList {
		for (selected in 7..42 step 7) for (index in 0 until selected step 6) {
			reload(selected, new(index), same, animate, page)?.let { add("$selected/$index ${it.message?.take(60)}") }
		}
	}

	// The page needs Koin and the server, so this checks its wiring in the source
	@Test
	fun `the library page has list animations off and lets its grid go`() {
		val page = File("src/main/java/org/jellyfin/androidtv/ui/browsing/BrowseGridFragment.java").readText()
		assertTrue(page.substringAfter("private void createGrid()").substringBefore("\n    }").contains("mGridView.setAnimateChildLayout(false)"))
		assertTrue(page.substringAfter("public void onDestroyView()").substringBefore("\n    }").contains("unbindGrid();"))
	}

	private fun assertCrashes(failures: List<String>) =
		assertTrue("expected the TV's crash, got $failures", failures.any { it.contains("Invalid item position -1(-1). Item count:46") })

	@Test
	fun `hero 90 crashes when a show above the visible part changed while a poster loads`() =
		assertCrashes(failures(::changed, whole, animate = true, Page.POSTER_LOADING))

	@Test
	fun `hero 90 crashes when a show above the visible part changed and the toolbar has focus`() =
		assertCrashes(failures(::changed, whole, animate = true, Page.TOOLBAR_FOCUSED))

	@Test
	fun `hero 90 crashes when a show above the visible part is gone`() =
		assertCrashes(failures(::removed, whole, animate = true, Page.LIST_FOCUSED))

	@Test
	fun `compared by id a changed show is redrawn in place`() {
		for (page in Page.entries) assertEquals(emptyList<String>(), failures(::changed, ::isSameItem, animate = true, page))
	}

	@Test
	fun `without list animations nothing crashes`() {
		for (page in Page.entries) for (new in listOf(::changed, ::removed))
			assertEquals(emptyList<String>(), failures(new, whole, animate = false, page))
	}
}
