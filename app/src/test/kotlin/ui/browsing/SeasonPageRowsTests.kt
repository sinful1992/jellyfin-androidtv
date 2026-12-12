package org.jellyfin.androidtv.ui.browsing

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.io.File

// GenericFolderFragment needs Koin, an activity and the server, so this checks its wiring in the source.
// The upstream merge of task 39 put upstream's season posters and Series row back next to the fork's
// own seasons row without a conflict, and the season page showed "Seasons" twice (task 252).
private val source = File("src/main/java/org/jellyfin/androidtv/ui/browsing/GenericFolderFragment.kt").readText()

private fun occurrences(text: String) = source.split(text).size - 1

class SeasonPageRowsTests : FunSpec({
	test("the season page has one Seasons row") {
		occurrences("R.string.lbl_seasons") shouldBe 1
		occurrences("addSeasonsRow()") shouldBe 2 // its definition and one call
	}

	test("the season page has no row with only the series in it: Back goes there") {
		source shouldNotContain "R.string.lbl_series"
	}
})
