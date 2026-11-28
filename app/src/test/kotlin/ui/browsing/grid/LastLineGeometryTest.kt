package org.jellyfin.androidtv.ui.browsing.grid

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RelativeLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import org.jellyfin.androidtv.ui.browsing.FinalSizeFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * Task 202 end to end: a real LazyVerticalGrid in a ComposeView, in a copy of the grid screen's
 * RelativeLayout (horizontal_grid_browse: header, rowsFragment match_parent below it with a 6 px top
 * margin, status line under it), with the SK4 Pro's Movies geometry: 167 items, 11 columns, cell 247,
 * pitch 254, padding 7, grid 884 high on a 1080 screen.
 *
 * The grid is scrolled to its end the way bring-into-view does it (a scroll at the 884 constraints),
 * then the header asks for a layout (addInfoRow) and the screen runs a pass. Straight in the container
 * the RelativeLayout's first measure at 1074 clamps the scroll back and the last line ends below the
 * grid (the bug on hero.83); in a [FinalSizeFrame] it stays in view.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LastLineGeometryTest {
	private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

	private class Screen(val root: RelativeLayout, val header: View, val rows: FrameLayout)

	private fun screen(): Screen {
		val root = RelativeLayout(activity)
		val header = View(activity).apply { id = View.generateViewId() }
		val status = View(activity).apply { id = View.generateViewId() }
		val rows = FrameLayout(activity)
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
		activity.setContentView(root)
		return Screen(root, header, rows)
	}

	private fun pass(root: View) {
		root.measure(
			View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
		)
		root.layout(0, 0, 1920, 1080)
	}

	private fun settle(root: View) = repeat(5) {
		ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
		pass(root)
	}

	private fun matchParent() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

	/** The Movies grid at density 1 (px = dp): cell 247, spacing 7 (pitch 254), padding 7. */
	private fun grid(state: LazyGridState, count: Int = ITEMS) = ComposeView(activity).apply {
		setContent {
			LazyVerticalGrid(
				columns = GridCells.Fixed(COLUMNS),
				state = state,
				contentPadding = PaddingValues(vertical = PADDING.dp, horizontal = 20.dp),
				verticalArrangement = Arrangement.spacedBy((PITCH - CELL).dp),
				horizontalArrangement = Arrangement.spacedBy(10.dp),
			) {
				items(count) { Box(Modifier.fillMaxWidth().height(CELL.dp).background(Color.Gray)) }
			}
		}
	}

	private enum class Host { Direct, Frame }

	private fun host(screen: Screen, view: ComposeView, host: Host) {
		when (host) {
			Host.Direct -> screen.rows.addView(view, matchParent())
			Host.Frame -> screen.rows.addView(FinalSizeFrame(activity).apply { addView(view, matchParent()) }, matchParent())
		}
	}

	private fun composed(state: LazyGridState) =
		Assume.assumeTrue("Compose did not lay out in this JVM", state.layoutInfo.totalItemsCount > 0)

	/** Bottom of the last item, in the grid's own coordinates, or null when it is not laid out. */
	private fun lastBottom(state: LazyGridState): Int? =
		state.layoutInfo.visibleItemsInfo.lastOrNull { it.index == state.layoutInfo.totalItemsCount - 1 }
			?.let { it.offset.y + it.size.height }

	private fun viewport(state: LazyGridState) = state.layoutInfo.viewportSize.height

	/**
	 * Where the last line ends when the grid is at its end, in the same coordinates as [lastBottom]:
	 * item offsets start after the top padding (viewportStartOffset = -padding), so on an 884 grid
	 * this is 884 - 2 x padding = 870, not 877.
	 */
	private fun endBottom(state: LazyGridState) = state.layoutInfo.viewportEndOffset - state.layoutInfo.afterContentPadding

	/**
	 * The info line filling in after a move: the header asks for a layout, and Compose's own host view
	 * (the ComposeView's AndroidComposeView child) has asked for one too, as it does when a card not
	 * shown before composes or loads its picture. Without that the host's View measure cache answers
	 * the 1074 pass and Compose never sees it: on the SK4 the jump shows only on cards not visited yet.
	 */
	private fun headerUpdate(screen: Screen, view: ComposeView) {
		screen.header.requestLayout()
		view.getChildAt(0).requestLayout()
	}

	/** As bring-into-view does after a focus move: a scroll measured at the grid's current constraints. */
	private fun scrollToEnd(state: LazyGridState) = runBlocking { state.scrollBy(100_000f) }

	/** The grid at its end, then the info line fills in (header requestLayout) and the screen runs a pass. */
	private fun endThenHeaderUpdate(host: Host): Pair<Int?, Int?> {
		val screen = screen()
		val state = LazyGridState()
		val view = grid(state)
		host(screen, view, host)
		settle(screen.root)
		composed(state)
		scrollToEnd(state)
		val before = lastBottom(state)
		headerUpdate(screen, view)
		pass(screen.root)
		assertEquals(884, viewport(state))
		return before to lastBottom(state)
	}

	@Test
	fun `straight in the container the header update scrolls the last line under the bottom (the cause)`() {
		val (before, after) = endThenHeaderUpdate(Host.Direct)
		assertEquals("at the end the last line ends at the bottom padding", 884 - 2 * PADDING, before)
		assertTrue("after the header update the last line ends at $after, below the grid", after == null || after > 884 - PADDING)
	}

	@Test
	fun `in a FinalSizeFrame the last line stays in view after the header update`() {
		val (before, after) = endThenHeaderUpdate(Host.Frame)
		assertEquals(884 - 2 * PADDING, before)
		assertEquals(884 - 2 * PADDING, after)
	}

	@Test
	fun `in a FinalSizeFrame repeated header updates keep the last line in view`() {
		val screen = screen()
		val state = LazyGridState()
		val view = grid(state)
		host(screen, view, Host.Frame)
		settle(screen.root)
		composed(state)
		scrollToEnd(state)
		repeat(5) {
			headerUpdate(screen, view)
			pass(screen.root)
			assertEquals("pass $it", endBottom(state), lastBottom(state))
		}
	}

	@Test
	fun `a grid opened at its end (Back to the last line) shows the last line in full`() {
		val screen = screen()
		val state = LazyGridState(firstVisibleItemIndex = ITEMS - 1)
		val view = grid(state)
		host(screen, view, Host.Frame)
		settle(screen.root)
		composed(state)
		assertEquals(884, viewport(state))
		assertEquals(endBottom(state), lastBottom(state))
	}

	@Test
	fun `a partial last line (one item) also stays in view`() {
		val screen = screen()
		val state = LazyGridState()
		val view = grid(state, count = 155)
		host(screen, view, Host.Frame) // 14 full lines + 1 item
		settle(screen.root)
		composed(state)
		scrollToEnd(state)
		headerUpdate(screen, view)
		pass(screen.root)
		assertEquals(endBottom(state), lastBottom(state))
	}

	/** A full last line (165 = 15 x 11, every column of the last line filled): cut straight in the container, whole in the frame. */
	@Test
	fun `a full last line is cut straight in the container and stays in view in a FinalSizeFrame`() {
		for (host in Host.entries) {
			val screen = screen()
			val state = LazyGridState()
			val view = grid(state, count = 165)
				host(screen, view, host)
			settle(screen.root)
			composed(state)
			scrollToEnd(state)
			assertEquals("$host at the end", endBottom(state), lastBottom(state))
			headerUpdate(screen, view)
			pass(screen.root)
			val after = lastBottom(state)
			when (host) {
				Host.Direct -> assertTrue("Direct: last line ends at $after, below the grid", after == null || after > endBottom(state))
				Host.Frame -> assertEquals("Frame", endBottom(state), after)
			}
			// Every item of the last line is laid out and ends at the same y.
			if (host == Host.Frame) {
				val last = state.layoutInfo.visibleItemsInfo.filter { it.index >= 165 - COLUMNS }
				assertEquals(COLUMNS, last.size)
				assertEquals(1, last.map { it.offset.y + it.size.height }.distinct().size)
			}
		}
	}

	@Test
	fun `a line in the middle keeps its position after the header update, in both hosts`() {
		for (host in Host.entries) {
			val screen = screen()
			val state = LazyGridState()
			val view = grid(state)
			host(screen, view, host)
			settle(screen.root)
			composed(state)
			runBlocking { state.scrollToItem(7 * COLUMNS, 100) }
			val index = state.firstVisibleItemIndex
			val offset = state.firstVisibleItemScrollOffset
			headerUpdate(screen, view)
			pass(screen.root)
			assertEquals("$host index", index, state.firstVisibleItemIndex)
			assertEquals("$host offset", offset, state.firstVisibleItemScrollOffset)
		}
	}

	@Test
	fun `a taller header shrinks the grid and keeps its scroll`() {
		val screen = screen()
		val state = LazyGridState()
		val view = grid(state)
		host(screen, view, Host.Frame)
		settle(screen.root)
		composed(state)
		scrollToEnd(state)
		val before = lastBottom(state)
		(screen.header.layoutParams as RelativeLayout.LayoutParams).height = 233
		headerUpdate(screen, view)
		pass(screen.root)
		// A smaller grid keeps its scroll, as LazyGrid does (no clamp back); keeping the focused card in
		// view after a shrink is bring-into-view's job on the device, with a focused card.
		assertEquals(784, viewport(state))
		assertEquals(before, lastBottom(state))
	}

	@Test
	fun `a list shorter than the grid is not scrolled by the header update`() {
		val screen = screen()
		val state = LazyGridState()
		val view = grid(state, count = 20)
		host(screen, view, Host.Frame) // 2 lines
		settle(screen.root)
		composed(state)
		scrollToEnd(state)
		headerUpdate(screen, view)
		pass(screen.root)
		assertEquals(0, state.firstVisibleItemIndex)
		assertEquals(0, state.firstVisibleItemScrollOffset)
	}

	private companion object {
		const val ITEMS = 167
		const val COLUMNS = 11
		const val CELL = 247
		const val PITCH = 254
		const val PADDING = 7
	}

}
