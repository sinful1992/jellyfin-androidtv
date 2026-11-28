package org.jellyfin.androidtv.ui.home

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.leanback.widget.BaseGridView
import androidx.leanback.widget.VerticalGridView
import androidx.recyclerview.widget.RecyclerView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Task 203: the home rows list (RowsSupportFragment's VerticalGridView) with the SK4 Pro's home
 * geometry, to check a grid tuning against the leanback defaults hero.84 runs with.
 *
 * - Layout: every Down and Up puts each row at the same top as with the defaults (the home layout
 *   must not change).
 * - Cause A (code map, task203/server/codemap.md): with the defaults, the row a Down brings into view
 *   is created and bound in the move's own layout, i.e. inside the D-pad frame. A tuning that fixes
 *   it has that row bound before the move.
 *
 * Rows are plain views of fixed height: the hero row (1 px) then card rows, aligned the way
 * BaseRowSupportFragment.setAlignment does with [homeRowAlignment].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeGridMovesTest {
	private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

	private companion object {
		const val SCREEN_W = 1920
		const val SCREEN_H = 1080
		// The list starts under the info block (HomeRowsOverlap reaching into it); about 560 px of
		// the 1080 screen on the SK4, which shows the selected row and part of the next.
		const val LIST_H = 560
		const val ROW_H = 330
		const val ROWS = 9
		const val TITLE_H = 42
		const val OVERLAP = 112
	}

	/** hero.84: the switch's `off`, no setter called. */
	private val defaults = homeGridTuning(SCREEN_H, "off")

	/** What hero.85 runs with the switch unset (candidate A). */
	private val tuned = homeGridTuning(SCREEN_H)

	private class Rows(val rowHeight: Int) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
		val bindCount = IntArray(ROWS)
		val created = mutableListOf<Int>()

		override fun getItemCount() = ROWS
		override fun getItemViewType(position: Int) = if (position == 0) 0 else 1

		override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
			val view = View(parent.context).apply {
				isFocusable = true
				layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, if (viewType == 0) 1 else rowHeight)
			}
			return object : RecyclerView.ViewHolder(view) {}
		}

		override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
			bindCount[position]++
		}
	}

	private class Home(val grid: VerticalGridView, val rows: Rows, val root: FrameLayout)

	private fun home(tuning: HomeGridTuning, rowHeight: Int = ROW_H): Home {
		val root = FrameLayout(activity)
		val grid = VerticalGridView(activity)
		val rows = Rows(rowHeight)
		// As HomeRowsFragment.onViewCreated applies it.
		tuning.itemViewCacheSize?.let(grid::setItemViewCacheSize)
		tuning.extraLayoutSpacePx?.let(grid::setExtraLayoutSpace)
		tuning.itemPrefetch?.let { grid.layoutManager?.isItemPrefetchEnabled = it }
		grid.adapter = rows
		root.addView(grid, FrameLayout.LayoutParams(SCREEN_W, LIST_H))
		activity.setContentView(root)
		align(grid, heroSelected = true)
		pass(root)
		return Home(grid, rows, root)
	}

	/** BaseRowSupportFragment.setAlignment(homeRowAlignment(...)). */
	private fun align(grid: VerticalGridView, heroSelected: Boolean) {
		grid.itemAlignmentOffset = 0
		grid.itemAlignmentOffsetPercent = -1f
		grid.windowAlignmentOffset = homeRowAlignment(heroSelected, TITLE_H, OVERLAP)
		grid.windowAlignmentOffsetPercent = -1f
		grid.windowAlignment = BaseGridView.WINDOW_ALIGN_NO_EDGE
	}

	private fun pass(root: View) {
		root.measure(
			View.MeasureSpec.makeMeasureSpec(SCREEN_W, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(SCREEN_H, View.MeasureSpec.EXACTLY),
		)
		root.layout(0, 0, SCREEN_W, SCREEN_H)
	}

	private fun move(home: Home, to: Int) {
		align(home.grid, heroSelected = to == 0)
		home.grid.selectedPosition = to
		pass(home.root)
	}

	/** Top of every attached row, by adapter position (-1 = not attached). */
	private fun tops(grid: VerticalGridView): List<Int> = (0 until ROWS).map { position ->
		grid.findViewHolderForAdapterPosition(position)?.itemView?.top ?: Int.MIN_VALUE
	}

	private fun visible(grid: VerticalGridView): List<Int> = (0 until ROWS).filter { position ->
		val view = grid.findViewHolderForAdapterPosition(position)?.itemView ?: return@filter false
		view.bottom > 0 && view.top < grid.height
	}

	/** The selected row's top after each move of Down to the end then Up to the hero. */
	private fun walk(tuning: HomeGridTuning): List<Int> {
		val home = home(tuning)
		val path = (1 until ROWS) + (ROWS - 2 downTo 0)
		return path.map { to ->
			move(home, to)
			home.grid.findViewHolderForAdapterPosition(to)!!.itemView.top
		}
	}

	@Test
	fun `the default tuning is cache 12 and half a screen, and off sets nothing`() {
		assertEquals(HomeGridTuning(12, SCREEN_H / 2, null, false), tuned)
		assertEquals(HomeGridTuning(null, null, null, false), defaults)
	}

	@Test
	fun `every switch setting puts every row where hero_84 does`() {
		for (spec in listOf("", "extra=20s", "extra=0", "cache=0", "cache=0,extra=0", "prefetch=0", "prefetch=1", "stagger=1")) {
			assertEquals("spec '$spec'", walk(defaults), walk(homeGridTuning(SCREEN_H, spec)))
		}
	}

	@Test
	fun `defaults put each selected row where homeRowAlignment says`() {
		val home = home(defaults)
		assertEquals(homeRowAlignment(true, TITLE_H, OVERLAP), home.grid.findViewHolderForAdapterPosition(0)!!.itemView.top)
		for (to in 1 until ROWS - 1) {
			move(home, to)
			assertEquals("row $to", TITLE_H, home.grid.findViewHolderForAdapterPosition(to)!!.itemView.top)
		}
	}

	@Test
	fun `a tuned list puts every row where the defaults do, Down and Up`() {
		assertEquals(walk(defaults), walk(tuned))
	}

	@Test
	fun `a tuned list shows the same rows on screen after every move`() {
		val plain = home(defaults)
		val tunedHome = home(tuned)
		for (to in (1 until ROWS) + (ROWS - 2 downTo 0)) {
			move(plain, to)
			move(tunedHome, to)
			assertEquals("after move to $to", visible(plain.grid), visible(tunedHome.grid))
			// Same tops for everything on screen.
			val on = visible(plain.grid)
			assertEquals(on.map { tops(plain.grid)[it] }, on.map { tops(tunedHome.grid)[it] })
		}
	}

	/** Rows a move to [to] (Down or Up) newly brings on screen and (re)binds during the move itself. */
	private fun boundInMove(home: Home, to: Int): List<Int> {
		val before = home.rows.bindCount.copyOf()
		val onBefore = visible(home.grid).toSet()
		move(home, to)
		return visible(home.grid).filter { it !in onBefore && home.rows.bindCount[it] > before[it] }
	}

	@Test
	fun `defaults bind the row a Down brings in during the move itself (cause A)`() {
		val home = home(defaults)
		val late = (1 until ROWS).flatMap { boundInMove(home, it) }
		assertTrue("expected rows bound inside a move with the defaults, got none", late.isNotEmpty())
	}

	@Test
	fun `a tuned list has every row a Down brings in bound before the move`() {
		val home = home(tuned)
		val late = (1 until ROWS).flatMap { boundInMove(home, it) }
		assertEquals(emptyList<Int>(), late)
	}

	/** Rows a Down brings in that were not bound before it, over a Down walk from the hero. */
	private fun lateRows(tuning: HomeGridTuning, rowHeight: Int): List<Int> {
		val home = home(tuning, rowHeight)
		return (1 until ROWS).flatMap { boundInMove(home, it) }
	}

	@Test
	fun `half a screen is enough while a card row is shorter than it`() {
		// Code: 104 dp card + title; at the SK4's density well under 540 px. Pinned at the box's
		// measured height tonight; here the range around it.
		for (rowHeight in listOf(200, 330, 450, 530)) {
			assertEquals("row $rowHeight px", emptyList<Int>(), lateRows(tuned, rowHeight))
		}
	}

	@Test
	fun `a tuned list still builds nothing in a move with Up from the bottom`() {
		val home = home(tuned)
		for (to in 1 until ROWS) move(home, to)
		val late = (ROWS - 2 downTo 0).flatMap { boundInMove(home, it) }
		assertEquals(emptyList<Int>(), late)
	}

	@Test
	fun `defaults rebind a row inside an Up move after a Down walk`() {
		val home = home(defaults)
		for (to in 1 until ROWS) move(home, to)
		val late = (ROWS - 2 downTo 0).flatMap { boundInMove(home, it) }
		assertTrue("expected rebinds inside Up moves with the defaults", late.isNotEmpty())
	}

	@Test
	fun `a tuned list does not rebind rows on Up after Down`() {
		val home = home(tuned)
		for (to in 1 until ROWS) move(home, to)
		val afterDown = home.rows.bindCount.copyOf()
		for (to in ROWS - 2 downTo 0) move(home, to)
		assertEquals(afterDown.toList(), home.rows.bindCount.toList())
	}

	@Test
	fun `defaults do rebind rows on Up after Down`() {
		val home = home(defaults)
		for (to in 1 until ROWS) move(home, to)
		val afterDown = home.rows.bindCount.copyOf()
		for (to in ROWS - 2 downTo 0) move(home, to)
		assertFalse(afterDown.toList() == home.rows.bindCount.toList())
	}
}
