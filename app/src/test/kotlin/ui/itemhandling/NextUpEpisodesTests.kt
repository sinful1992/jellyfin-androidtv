package org.jellyfin.androidtv.ui.itemhandling

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import java.io.File
import java.util.UUID

/** Task 293: the Next Up row of a series skipped episodes when a file held two or a number was missing. */
class NextUpEpisodesTests : FunSpec({
	fun episode(id: Int, number: Int?, last: Int? = null) = BaseItemDto(
		id = UUID(0, id.toLong()),
		type = BaseItemKind.EPISODE,
		indexNumber = number,
		indexNumberEnd = last,
	)

	val season = listOf(episode(1, 1, 2), episode(2, 3, 4), episode(3, 5, 6), episode(4, 9), episode(5, null))

	test("every episode after the next one is there, once") {
		for (next in season.indices) {
			startingWith(season[next], season.drop(next)) shouldBe season.drop(next)
			// A server that leaves the first one out
			startingWith(season[next], season.drop(next + 1)) shouldBe season.drop(next)
		}
	}

	test("the last episode stands alone") {
		startingWith(season.last(), emptyList()) shouldBe listOf(season.last())
	}

	// The request needs a server, so this checks that it counts from the episode, not its number.
	test("the server is asked by episode") {
		val source = File("src/main/java/org/jellyfin/androidtv/ui/itemhandling/ItemRowAdapterHelper.kt").readText()
		source.contains("startItemId = firstNextUp.id") shouldBe true
		source.contains("firstNextUp.indexNumber") shouldBe false
	}
})
