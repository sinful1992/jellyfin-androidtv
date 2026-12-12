package org.jellyfin.androidtv.ui.itemdetail

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.mockk.every
import io.mockk.mockk
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaSourceInfo
import java.io.File

private fun item(type: BaseItemKind, vararg sources: MediaSourceInfo) = mockk<BaseItemDto> {
	every { this@mockk.type } returns type
	every { mediaSources } returns sources.toList()
}

class SeriesFormatsWiringTests : FunSpec({
	val first = mockk<MediaSourceInfo>()
	val second = mockk<MediaSourceInfo>()

	test("a series names the file of the episode it plays, and nothing before that is known") {
		val row = MyDetailsOverviewRow(item(BaseItemKind.SERIES))
		row.formatsSource shouldBe null
		row.playsEpisode = item(BaseItemKind.EPISODE, first, second)
		row.formatsSource shouldBe first
	}

	test("a film names the version that is picked") {
		val row = MyDetailsOverviewRow(item(BaseItemKind.MOVIE, first, second))
		row.formatsSource shouldBe first
		row.selectedMediaSourceIndex = 1
		row.formatsSource shouldBe second
		row.selectedMediaSourceIndex = 5
		row.formatsSource shouldBe null
	}

	// FullDetailsFragment needs Koin, an activity and the server, so this checks its wiring in the source.
	test("the series page asks for its episode when it opens and again after playback, and never binds the whole row for it") {
		val source = File("src/main/java/org/jellyfin/androidtv/ui/itemdetail/FullDetailsFragment.java").readText()
		source.split("loadSeriesFormats();").size - 1 shouldBe 2
		val body = source.substringAfter("private void loadSeriesFormats() {").substringBefore("public void setBaseItem(")
		body shouldContain "row != mDetailsOverviewRow"
		body shouldContain "viewHolder.setFormats(row)"
		body shouldNotContain "setItem("
	}
})
