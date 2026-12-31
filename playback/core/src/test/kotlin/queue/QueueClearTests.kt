package org.jellyfin.playback.core.queue

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeUnique
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import org.jellyfin.playback.core.NoOpPlayerVolumeState
import org.jellyfin.playback.core.PlaybackManager
import org.jellyfin.playback.core.PlaybackManagerOptions
import org.jellyfin.playback.core.model.PlaybackOrder
import org.jellyfin.playback.core.queue.supplier.QueueSupplier
import kotlin.time.Duration.Companion.seconds

private class Album(private val entries: List<QueueEntry>) : QueueSupplier {
	override val size = entries.size
	override suspend fun getItem(index: Int) = entries.getOrNull(index)
}

/** The queue outlives what is played in it, so what one album left behind reaches the next. */
@OptIn(ExperimentalCoroutinesApi::class)
class QueueClearTests : FunSpec({
	beforeTest { Dispatchers.setMain(UnconfinedTestDispatcher()) }
	afterTest { Dispatchers.resetMain() }

	fun playback(): Pair<PlaybackManager, QueueService> {
		val queue = QueueService()
		val manager = PlaybackManager(
			backend = mockk(relaxed = true),
			services = mutableListOf(queue),
			options = PlaybackManagerOptions(NoOpPlayerVolumeState(), { 10.seconds }, { 10.seconds }),
		)
		return manager to queue
	}

	suspend fun QueueService.open(entries: List<QueueEntry>) {
		clear()
		addSupplier(Album(entries))
		withTimeout(5.seconds) { while (entry.value == null) delay(5) }
	}

	suspend fun QueueService.playAll() = buildList {
		add(requireNotNull(entry.value))
		while (true) add(next(usePlaybackOrder = true, useRepeatMode = false) ?: break)
	}

	test("a shuffled album plays every song once, and so does the next one") {
		val (manager, queue) = playback()
		manager.state.setPlaybackOrder(PlaybackOrder.SHUFFLE)
		delay(200)

		for (size in listOf(50, 7, 1, 200)) {
			val album = List(size) { QueueEntry() }
			queue.open(album)
			// As the player does while a song plays
			queue.peekNext(15, usePlaybackOrder = true, useRepeatMode = false)

			val played = queue.playAll()

			played.shouldBeUnique()
			played shouldContainExactlyInAnyOrder album
		}
	}

	test("the songs an album had lined up are not the next album's") {
		val (manager, queue) = playback()
		manager.state.setPlaybackOrder(PlaybackOrder.SHUFFLE)
		delay(200)
		val first = List(40) { QueueEntry() }
		val firsts = (1..12).map {
			queue.open(first)
			first.indexOf(queue.peekNext(usePlaybackOrder = true, useRepeatMode = false))
		}

		// Kept over the clear, all twelve would be the same song.
		(firsts.toSet().size > 1) shouldBe true
	}

	test("a song removed from one album does not shorten the next") {
		val (_, queue) = playback()
		val first = List(5) { QueueEntry() }
		queue.open(first)
		queue.peekNext(4, usePlaybackOrder = true, useRepeatMode = false)
		queue.removeEntry(first[3])

		val second = List(5) { QueueEntry() }
		queue.open(second)

		queue.estimatedSize shouldBe 5
		queue.playAll() shouldBe second
	}
})
