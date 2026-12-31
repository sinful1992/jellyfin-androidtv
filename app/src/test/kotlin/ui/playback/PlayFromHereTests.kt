package org.jellyfin.androidtv.ui.playback

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.jellyfin.androidtv.ui.playback.rewrite.startShuffled
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaType
import java.io.File
import java.util.UUID

/** Task 293: "Play from here" in a list of videos started at the first one. */
class PlayFromHereTests : FunSpec({
	fun video(number: Int) = BaseItemDto(
		id = UUID(0, number.toLong()),
		type = BaseItemKind.MOVIE,
		mediaType = MediaType.VIDEO,
	)

	val videos = (1..5).map(::video)

	test("a position outside the list plays all of it") {
		for (position in listOf(-1, 5, 6)) {
			val queue = VideoQueueManager()
			queue.setCurrentVideoQueue(videos)
			queue.setCurrentMediaPosition(position)
			queue.getRemainingVideoQueue() shouldBe videos
		}
		VideoQueueManager().getRemainingVideoQueue() shouldBe emptyList()
	}

	// The fragment needs Koin, a player and a server, so this checks its wiring in the source.
	test("the player page takes its queue from the chosen video on") {
		val source = File("src/main/java/org/jellyfin/androidtv/ui/player/video/VideoPlayerFragment.kt").readText()
		source.contains("videoQueueManager.getRemainingVideoQueue()") shouldBe true
		source.contains("getCurrentVideoQueue()") shouldBe false
	}

	test("shuffled music opens with a random song and keeps them all") {
		val firsts = (1..200).map {
			val songs = startShuffled(videos, 0)
			songs shouldContainExactlyInAnyOrder videos
			songs.first()
		}
		firsts.toSet().size shouldBe videos.size
		startShuffled(videos, 2).first() shouldBe videos[2]
		startShuffled(videos, 9) shouldContainExactlyInAnyOrder videos
		startShuffled(emptyList(), 0) shouldBe emptyList()
	}
})
