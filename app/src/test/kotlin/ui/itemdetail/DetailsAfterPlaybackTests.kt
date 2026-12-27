package org.jellyfin.androidtv.ui.itemdetail

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.sdk.model.api.BaseItemKind
import java.time.Duration
import java.time.Instant
import java.util.UUID

class DetailsAfterPlaybackTests : FunSpec({
	val series = UUID.randomUUID()
	val opened = Instant.parse("2026-12-27T14:57:00Z")
	val ended = Instant.parse("2026-12-27T16:02:04Z")

	fun item(type: BaseItemKind = BaseItemKind.EPISODE, seriesId: UUID? = series) =
		DetailsItem(UUID.randomUUID(), type, seriesId)

	val e3 = item()
	val e4 = item()
	val e7 = item()

	fun decide(
		page: DetailsItem = e3,
		loadedAt: Instant? = opened,
		endedAt: Instant? = ended,
		last: DetailsItem? = e4,
	) = detailsAfterPlayback(page.id, page, loadedAt, endedAt, last)

	fun stays(page: DetailsItem = e3) = DetailsAfterPlayback(page.id, consumeLastPlayed = false)

	test("the page moves on to the episode that played last") {
		decide() shouldBe DetailsAfterPlayback(e4.id, consumeLastPlayed = true)
	}

	listOf(Duration.ofMillis(1), Duration.ofSeconds(10), Duration.ofHours(1), Duration.ofDays(3)).forEach { gap ->
		test("playback that ended $gap after the load moves the page on") {
			decide(loadedAt = ended - gap) shouldBe DetailsAfterPlayback(e4.id, consumeLastPlayed = true)
		}
	}

	test("playback that ended in the millisecond of the load counts as after it") {
		decide(loadedAt = ended) shouldBe DetailsAfterPlayback(e4.id, consumeLastPlayed = true)
	}

	test("playback that ended a millisecond before the load leaves the page alone") {
		decide(loadedAt = ended.plusMillis(1)) shouldBe stays()
	}

	test("the first load shows the item that was asked for") {
		decide(loadedAt = null) shouldBe stays()
		detailsAfterPlayback(e3.id, null, null, ended, e4) shouldBe stays()
	}

	test("a page whose item never arrived keeps asking for its own item") {
		detailsAfterPlayback(e3.id, null, opened, ended, e4) shouldBe stays()
	}

	test("nothing played, or already consumed") {
		decide(endedAt = null) shouldBe stays()
		decide(last = null) shouldBe stays()
		decide(endedAt = null, last = null) shouldBe stays()
	}

	test("the page's own episode played last: it stays and consumes it") {
		decide(last = e3) shouldBe DetailsAfterPlayback(e3.id, consumeLastPlayed = true)
	}

	test("the page's own episode is consumed without a series id too") {
		val lone = item(seriesId = null)
		decide(page = lone, last = lone) shouldBe DetailsAfterPlayback(lone.id, consumeLastPlayed = true)
	}

	test("an episode of another series does not take over the page") {
		decide(last = item(seriesId = UUID.randomUUID())) shouldBe stays()
	}

	test("episodes without a series id are not taken for the same series") {
		decide(last = item(seriesId = null)) shouldBe stays()
		val lone = item(seriesId = null)
		decide(page = lone) shouldBe stays(lone)
		decide(page = lone, last = item(seriesId = null)) shouldBe stays(lone)
	}

	listOf(BaseItemKind.MOVIE, BaseItemKind.AUDIO, BaseItemKind.TRAILER).forEach { type ->
		test("$type played last leaves an episode page alone") {
			decide(last = item(type)) shouldBe stays()
		}
	}

	listOf(BaseItemKind.SERIES, BaseItemKind.SEASON, BaseItemKind.MOVIE, BaseItemKind.MUSIC_ARTIST).forEach { type ->
		test("a $type page is not replaced by an episode") {
			val page = item(type)
			decide(page = page) shouldBe stays(page)
		}
	}

	test("a page further back does not take an episode the page in front already consumed") {
		// E3's page, then E7's page, E7 played, Back to E7's page, Back to E3's page.
		var last: DetailsItem? = e7
		val front = decide(page = e7, last = last)
		if (front.consumeLastPlayed) last = null
		front.itemId shouldBe e7.id
		decide(page = e3, last = last) shouldBe stays()
	}

	test("a page that moved on stays there, and moves on again after more playback") {
		decide(page = e4, loadedAt = ended.plusSeconds(10), last = null) shouldBe stays(e4)
		decide(page = e4, loadedAt = ended.plusSeconds(10), endedAt = ended.plusSeconds(3600), last = e7) shouldBe
			DetailsAfterPlayback(e7.id, consumeLastPlayed = true)
	}
})
