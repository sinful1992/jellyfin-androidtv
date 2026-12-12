package org.jellyfin.androidtv.ui

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.children
import coil3.ImageLoader
import io.mockk.every
import io.mockk.mockk
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.itemdetail.MyDetailsOverviewRow
import org.jellyfin.androidtv.ui.presentation.MyDetailsOverviewRowPresenter
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaProtocol
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.VideoRangeType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume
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
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * The details page's line of format tags (task 252). Task 168 drew it as a second line inside a row
 * fixed at 20sp, one line high, so no details page with art ever showed its tags (Venom, 4K HDR10
 * TrueHD Atmos, on the SK4). And a series has no file of its own, so it had none to show.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h540dp-land-xhdpi")
class DetailsTagsLineTests {
	private lateinit var activity: ComponentActivity
	private lateinit var parent: FrameLayout
	private lateinit var holder: MyDetailsOverviewRowPresenter.ViewHolder
	private val view get() = holder.view as DetailRowView
	private val infoRow get() = view.binding.fdMainInfoRow

	@Before
	fun setUp() {
		activity = Robolectric.buildActivity(ComponentActivity::class.java).apply { get().setTheme(R.style.Theme_Jellyfin) }.setup().get()
		startKoin { modules(module { single<ImageLoader> { ImageLoader.Builder(activity).build() } }) }
		parent = FrameLayout(activity).also { activity.setContentView(it) }
		holder = MyDetailsOverviewRowPresenter.ViewHolder(DetailRowView(activity), mockk(relaxed = true))
		parent.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
	}

	@After
	fun tearDown() = stopKoin()

	private fun item(type: BaseItemKind, sources: List<MediaSourceInfo>? = null) = mockk<BaseItemDto>(relaxed = true).also {
		every { it.type } returns type
		every { it.name } returns "Title"
		every { it.seriesName } returns null
		every { it.genres } returns listOf("Documentary")
		every { it.mediaSources } returns sources
		every { it.productionYear } returns 2026
		every { it.runTimeTicks } returns 34_800_000_000L
		every { it.officialRating } returns "PG"
		every { it.communityRating } returns 9.2f
		every { it.id } returns UUID(0, 1)
	}

	private val fourK = mockk<MediaSourceInfo>(relaxed = true).also { source ->
		val video = mockk<MediaStream> {
			every { type } returns MediaStreamType.VIDEO
			every { width } returns 3840
			every { height } returns 2160
			every { videoRangeType } returns VideoRangeType.HDR10
			every { isInterlaced } returns false
			every { index } returns 0
		}
		every { source.protocol } returns MediaProtocol.FILE
		every { source.mediaStreams } returns listOf(video)
		every { source.defaultAudioStreamIndex } returns null
		every { source.video3dFormat } returns null
	}

	private fun bind(item: BaseItemDto) = MyDetailsOverviewRow(item, summary = null).apply { backdropUrl = "file:///none" }.also {
		holder.setItem(it)
		settle()
	}

	private fun settle() = repeat(10) {
		ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
		parent.measure(
			View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
		)
		parent.layout(0, 0, 1920, 1080)
	}

	/** The height the facts and tags want when nothing limits them. */
	private fun wantedHeight(): Int {
		val meta = infoRow.children.filterIsInstance<ComposeView>().single()
		meta.measure(
			View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST),
			View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
		)
		Assume.assumeTrue("Compose did not compose in this JVM", meta.measuredHeight > 0)
		return meta.measuredHeight
	}

	@Test
	fun `a 4K film's tags fit in their row`() {
		bind(item(BaseItemKind.MOVIE, listOf(fourK)))
		val row = infoRow.height
		val wanted = wantedHeight()
		assertTrue("the row is $row px high, facts and tags need $wanted px", wanted <= row)
	}

	@Test
	fun `a series shows its episode's tags when they arrive, without the page moving or losing its buttons`() {
		val row = bind(item(BaseItemKind.SERIES))
		val before = view.binding.fdGenreRow.top
		val plain = wantedHeight()
		settle()

		row.playsEpisode = item(BaseItemKind.EPISODE, listOf(fourK))
		assertNotNull(row.formatsSource)
		holder.setFormats(row)
		settle()

		assertEquals("the page must not move", before, view.binding.fdGenreRow.top)
		val height = infoRow.height
		val wanted = wantedHeight()
		assertTrue("tags must add a line ($plain → $wanted px)", wanted > plain)
		assertTrue("the row is $height px high, facts and tags need $wanted px", wanted <= height)
	}

	@Test
	fun `the tags line moves the text down, never the title up`() {
		bind(item(BaseItemKind.MOVIE))
		val title = view.binding.fdTitle.top
		bind(item(BaseItemKind.MOVIE, listOf(fourK)))
		assertEquals(title, view.binding.fdTitle.top)
	}
}
