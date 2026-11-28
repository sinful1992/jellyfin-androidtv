package org.jellyfin.androidtv.ui.browsing

import android.app.Application
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RelativeLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Task 202: the grid screen's RelativeLayout measures its match_parent grid container twice per pass,
 * first at the whole screen height, then at its real height. The lazy grid clamps its scroll on each
 * measure, so the taller pass scrolled the last line under the bottom edge. [FinalSizeFrame] measures
 * the grid only at its final size.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FinalSizeFrameTests {
	private val context: Context = RuntimeEnvironment.getApplication()

	/** Records every height it is measured with. */
	private class RecordingView(context: Context) : View(context) {
		val heights = mutableListOf<Int>()
		override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
			heights += MeasureSpec.getSize(heightMeasureSpec)
			super.onMeasure(widthMeasureSpec, heightMeasureSpec)
		}
	}

	private class Screen(val root: RelativeLayout, val header: View, val rows: FrameLayout)

	/**
	 * The parts of horizontal_grid_browse that size the grid on a 1080p screen at density 1.5: a
	 * header ending at y 133, the grid (rowsFragment: match_parent, below the header with a 6 px top
	 * margin, above the status line) and a status line from y 1023.
	 */
	private fun screen(): Screen {
		val root = RelativeLayout(context)
		val header = View(context).apply { id = View.generateViewId() }
		val status = View(context).apply { id = View.generateViewId() }
		val rows = FrameLayout(context)
		root.addView(header, RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 133).apply {
			addRule(RelativeLayout.ALIGN_PARENT_TOP)
		})
		root.addView(status, RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 57).apply {
			addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
		})
		root.addView(rows, RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
			addRule(RelativeLayout.BELOW, header.id)
			addRule(RelativeLayout.ABOVE, status.id)
			topMargin = 6
		})
		return Screen(root, header, rows)
	}

	private fun pass(root: View) {
		root.measure(
			View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
		)
		root.layout(0, 0, 1920, 1080)
	}

	private fun matchParent() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

	@Test
	fun `the grid straight in the container is measured taller than it is (the cause)`() {
		val screen = screen()
		val grid = RecordingView(context)
		screen.rows.addView(grid, matchParent())

		pass(screen.root)

		assertEquals(884, screen.rows.height)
		assertTrue("measured at ${grid.heights}", grid.heights.any { it > 884 })
	}

	@Test
	fun `the grid in a FinalSizeFrame is measured only at its real height`() {
		val screen = screen()
		val grid = RecordingView(context)
		screen.rows.addView(FinalSizeFrame(context).apply { addView(grid, matchParent()) }, matchParent())

		pass(screen.root)

		assertEquals(listOf(884), grid.heights.distinct())
		assertEquals(884, grid.height)
		assertEquals(1920, grid.width)
	}

	@Test
	fun `a header layout request after the first pass still measures the grid only at its real height`() {
		val screen = screen()
		val grid = RecordingView(context)
		screen.rows.addView(FinalSizeFrame(context).apply { addView(grid, matchParent()) }, matchParent())
		pass(screen.root)

		// The info line filling in after a move (addInfoRow) asks the whole screen for a new layout.
		screen.header.requestLayout()
		grid.requestLayout()
		pass(screen.root)

		assertTrue("measured again", grid.heights.size >= 2)
		assertEquals(listOf(884), grid.heights.distinct())
	}

	@Test
	fun `a new size reaches the grid at once and exactly`() {
		val screen = screen()
		val grid = RecordingView(context)
		screen.rows.addView(FinalSizeFrame(context).apply { addView(grid, matchParent()) }, matchParent())
		pass(screen.root)

		(screen.header.layoutParams as RelativeLayout.LayoutParams).height = 233
		screen.header.requestLayout()
		pass(screen.root)

		assertEquals(784, screen.rows.height)
		assertEquals(784, grid.height)
		assertEquals(listOf(884, 784), grid.heights.distinct())
	}

	@Test
	fun `a gone child is neither measured nor laid out`() {
		val screen = screen()
		val grid = RecordingView(context).apply { visibility = View.GONE }
		screen.rows.addView(FinalSizeFrame(context).apply { addView(grid, matchParent()) }, matchParent())

		pass(screen.root)

		assertTrue(grid.heights.isEmpty())
		assertEquals(0, grid.height)
	}

	@Test
	fun `the frame itself takes the size its parent gives`() {
		val frame = FinalSizeFrame(context)
		frame.measure(
			View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.AT_MOST),
			View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
		)
		assertEquals(300, frame.measuredWidth)
		assertEquals(200, frame.measuredHeight)
	}
}
