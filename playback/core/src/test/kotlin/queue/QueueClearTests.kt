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

	/** The songs before the one playing, by going back to the first and forward again. */
	suspend fun QueueService.playedBefore(album: List<QueueEntry>): List<QueueEntry> {
		val playing = requireNotNull(entry.value)
		val before = buildList { while (true) add(previous() ?: break) }
		(before.reversed() + playing).drop(1).forEach { setIndex(album.indexOf(it), true) }
		entry.value shouldBe playing
		return before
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

	test("removing the song that plays skips no other") {
		val (manager, queue) = playback()
		manager.state.setPlaybackOrder(PlaybackOrder.SHUFFLE)
		delay(200)

		// Every number of songs heard, down to one or none left, often enough to meet every order
		repeat(120) { round ->
			val album = List(6) { QueueEntry() }
			queue.open(album)
			repeat(round % 6) { queue.next(usePlaybackOrder = true, useRepeatMode = false) }
			val before = queue.playedBefore(album)
			val playing = requireNotNull(queue.entry.value)
			queue.removeEntry(playing)

			// With none left there is nothing to go on to
			val after = if (round % 6 == 5) emptyList() else queue.playAll()
			after.shouldBeUnique()
			(before + after) shouldContainExactlyInAnyOrder album - playing
		}
	}

	test("previous after removing the song that plays goes to the one before it") {
		val (_, queue) = playback()
		val album = List(5) { QueueEntry() }
		queue.open(album)
		repeat(2) { queue.next(usePlaybackOrder = true, useRepeatMode = false) }
		queue.removeEntry(album[2])

		queue.entry.value shouldBe album[3]
		queue.previous() shouldBe album[1]
		queue.previous() shouldBe album[0]
		queue.previous() shouldBe null
	}

	test("removing the only song, the first and the last one") {
		val (_, queue) = playback()
		val album = List(3) { QueueEntry() }
		queue.open(album)
		queue.removeEntry(album[0])
		queue.entry.value shouldBe album[1]
		queue.previous() shouldBe null

		queue.open(album)
		repeat(2) { queue.next(usePlaybackOrder = true, useRepeatMode = false) }
		queue.removeEntry(album[2])
		queue.estimatedSize shouldBe 2

		queue.open(album.take(1))
		queue.removeEntry(album[0])
		queue.estimatedSize shouldBe 0
	}
})
