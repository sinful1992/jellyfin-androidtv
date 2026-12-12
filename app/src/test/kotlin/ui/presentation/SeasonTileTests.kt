package org.jellyfin.androidtv.ui.presentation

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File

private fun tile(name: String, number: Int?, unwatched: Int? = 5, played: Boolean = false, only: Boolean = false) =
	seasonTile(name, number, unwatched, played, only)

private fun source(path: String) = File("src/main/java/org/jellyfin/androidtv/ui/$path").readText()

class SeasonTileTests : FunSpec({
	test("a season with the server's own name is its number, in any language") {
		listOf("Season 3", "Season 03", "Staffel 3", "Sezonas 3", "3 sezonas", "3. Staffel", " Season 3 ").forEach {
			tile(it, 3) shouldBe SeasonTile("3", isNumber = true, unwatched = 5, watched = false)
		}
		tile("Season 2024", 2024).title shouldBe "2024"
	}

	test("a season with a name of its own keeps it") {
		listOf("Specials" to 0, "Season 0" to 0, "Book Two: Earth" to 2, "Season 3: The Return" to 3, "Season 4" to 3, "Season" to 3, "" to 3).forEach { (name, number) ->
			tile(name, number).title shouldBe name
			tile(name, number).isNumber shouldBe false
		}
		tile("Season 3", null).title shouldBe "Season 3"
		tile("Season 99999999999", 3).title shouldBe "Season 99999999999"
	}

	test("the only season of a show keeps its name: a lone 1 says nothing") {
		tile("Season 1", 1, only = true) shouldBe SeasonTile("Season 1", isNumber = false, unwatched = 5, watched = false)
		// Selling Sunset: its one season is number 10
		tile("Season 10", 10, only = true).title shouldBe "Season 10"
	}

	test("a season is watched only when the server says so and nothing is left") {
		tile("Season 1", 1, unwatched = 0, played = true).watched shouldBe true
		tile("Season 1", 1, unwatched = null, played = true).watched shouldBe true
		tile("Season 1", 1, unwatched = 2, played = true).watched shouldBe false
		// No episodes yet, or no count from the server: say nothing
		tile("Season 1", 1, unwatched = 0, played = false) shouldBe SeasonTile("1", isNumber = true, unwatched = 0, watched = false)
		tile("Season 1", 1, unwatched = -1, played = false).unwatched shouldBe 0
	}

	// The pages need Koin, an activity and the server, so this checks their wiring in the source.
	test("series, season and episode pages all draw their seasons with these tiles") {
		source("browsing/GenericFolderFragment.kt") shouldContain "SeasonTilePresenter(mFolder.id)"

		val details = source("itemdetail/FullDetailsFragment.java")
		Regex("createSeasonsRequest\\(").findAll(details).count() shouldBe 2
		Regex("new SeasonTilePresenter\\(").findAll(details).count() shouldBe 2
		// The series page is the one that still shows a lone season, so it has to say there is one
		details shouldContain "new SeasonTilePresenter(null, Integer.valueOf(1).equals(mBaseItem.getChildCount()))"
		details shouldContain "new SeasonTilePresenter(mBaseItem.getSeasonId())"
		Regex("createSeasonsRequest\\([^;]*CardPresenter").containsMatchIn(details) shouldBe false
	}

	test("picking another season on an episode page marks it, without leaving the page") {
		val click = source("itemdetail/FullDetailsFragment.java")
			.substringAfter("EpisodeNavigationKt.switchesSeason(mBaseItem, target)").substringBefore("return;")
		click shouldContain "mSeasonTiles.setCurrentSeason(target.getId())"
		click shouldNotContain "navigate("
	}

	test("what is left is read again after an episode was played or marked watched") {
		source("browsing/GenericFolderFragment.kt") shouldContain "seasonsAdapter.setReRetrieveTriggers(arrayOf(ChangeTriggerType.TvPlayback))"
		source("itemdetail/FullDetailsFragment.java").substringAfter("Updating info after playback").substringBefore("mLastUpdated = ") shouldContain "mSeasonsAdapter.Retrieve()"
		source("itemdetail/FullDetailsFragmentHelper.kt").substringAfter("fun FullDetailsFragment.togglePlayed()") shouldContain "mSeasonsAdapter?.Retrieve()"
	}
})
