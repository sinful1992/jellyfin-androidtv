package org.jellyfin.androidtv.ui.presentation

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import io.mockk.every
import io.mockk.mockk
import org.jellyfin.androidtv.ui.itemhandling.BaseItemDtoBaseRowItem
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.UUID
import java.util.concurrent.TimeUnit

/** The season tiles as drawn (task 252): one size in every state, and the three states told apart. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h540dp-land-xhdpi")
class SeasonTileViewTests {
	private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
	private val strip = LinearLayout(activity).also { activity.setContentView(it) }

	private fun season(id: Long, name: String, unwatched: Int) = mockk<BaseItemDto>(relaxed = true).also {
		val data = mockk<UserItemDataDto>(relaxed = true)
		every { data.unplayedItemCount } returns unwatched
		every { data.played } returns (unwatched == 0)
		every { it.type } returns BaseItemKind.SEASON
		every { it.id } returns UUID(0, id)
		every { it.name } returns name
		every { it.indexNumber } returns id.toInt()
		every { it.userData } returns data
	}

	private fun show(presenter: SeasonTilePresenter, seasons: List<BaseItemDto>): List<View> {
		val views = seasons.map { season ->
			val holder = presenter.onCreateViewHolder(strip)
			strip.addView(holder.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
			presenter.onBindViewHolder(holder, BaseItemDtoBaseRowItem(season))
			holder.view
		}
		settle()
		Assume.assumeTrue("Compose did not compose in this JVM", views.first().width > 0)
		return views
	}

	// As wide as its tiles, like the app's scrolling row: a fixed width squeezes the last ones
	private fun settle() = repeat(40) {
		ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
		strip.measure(
			View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
			View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
		)
		strip.layout(0, 0, strip.measuredWidth, 300)
	}

	private fun picture(): Bitmap = Bitmap.createBitmap(1920, 300, Bitmap.Config.ARGB_8888).also {
		Canvas(it).apply { drawColor(Color.rgb(16, 16, 16)) }.let(strip::draw)
	}

	/** The tile's own colour, beside its text: the middle of its left padding. */
	private fun Bitmap.tileColor(view: View) = getPixel(view.left + 12, view.top + view.height / 2)

	private val fifteen = (1L..15L).map { season(it, "Season $it", if (it < 5) 0 else 23) }

	@Test
	fun `number tiles are all one size, whatever they say`() {
		val views = show(SeasonTilePresenter(UUID(0, 5)), fifteen)
		assertEquals(1, views.map { it.width to it.height }.distinct().size)
	}

	@Test
	fun `focus, the season you are in and the others are told apart`() {
		val views = show(SeasonTilePresenter(UUID(0, 5)), fifteen)
		views[6].requestFocus()
		settle()

		val drawn = picture()
		assertEquals(Color.WHITE, drawn.tileColor(views[6]))
		assertEquals(Color.rgb(0x5B, 0x60, 0x67), drawn.tileColor(views[4]))
		assertEquals(Color.rgb(0x2B, 0x2D, 0x30), drawn.tileColor(views[8]))
	}

	@Test
	fun `another season can be marked while the tiles are on screen`() {
		val presenter = SeasonTilePresenter(UUID(0, 5))
		val views = show(presenter, fifteen)
		strip.clearFocus()
		presenter.setCurrentSeason(UUID(0, 9))
		settle()

		val drawn = picture()
		assertEquals(Color.rgb(0x5B, 0x60, 0x67), drawn.tileColor(views[8]))
		assertEquals(Color.rgb(0x2B, 0x2D, 0x30), drawn.tileColor(views[4]))
	}

	@Test
	fun `a named season gets a wider tile of the same height, up to a limit`() {
		val views = show(SeasonTilePresenter(null), listOf(season(1, "Season 1", 5), season(2, "Book Two: Earth", 20), season(3, "A very long season name ".repeat(10), 1)))
		assertEquals(1, views.map { it.height }.distinct().size)
		assertTrue(views[1].width > views[0].width)
		assertTrue("${views[2].width} px", views[2].width <= 520)
	}

	@Test
	fun `a screen reader gets the season's name and what is left`() {
		val views = show(SeasonTilePresenter(null), listOf(season(1, "Season 1", 0), season(2, "Season 2", 3)))
		assertEquals(listOf("Season 1, Watched", "Season 2, 3 left"), views.map { it.contentDescription.toString() })
	}
}
