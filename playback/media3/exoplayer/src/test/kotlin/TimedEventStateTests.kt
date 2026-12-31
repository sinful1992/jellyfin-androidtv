package org.jellyfin.playback.media3.exoplayer

import androidx.media3.exoplayer.ExoPlayer
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.mockk.mockk
import org.jellyfin.playback.core.timedevent.TimedEvent
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Task 293, upstream 29d134991: Skip Intro lands exactly on the end of the intro. */
class TimedEventStateTests : FunSpec({
	val log = mutableListOf<String>()

	fun block(key: String, start: Int, end: Int) = TimedEvent.Block(
		key = key,
		start = start.seconds,
		end = end.seconds,
		onActivate = { log += "+$key" },
		onDeactivate = { log += "-$key" },
	)

	fun seek(blocks: List<TimedEvent>, from: Int, to: Int): List<String> {
		log.clear()
		val state = TimedEventState()
		state.setTimedEvents(mockk<ExoPlayer>(relaxed = true), blocks)
		state.onSeek(from.seconds, to.seconds, 20.minutes)
		return log.toList()
	}

	val recap = block("recap", 0, 30)
	val intro = block("intro", 30, 90)

	test("a skip to the end of a block leaves it") {
		seek(listOf(intro), 40, 90) shouldContainExactly listOf("-intro")
	}

	test("the block that is left ends before the next one starts, in either order of the list") {
		seek(listOf(recap, intro), 10, 30) shouldContainExactly listOf("-recap", "+intro")
		seek(listOf(intro, recap), 10, 30) shouldContainExactly listOf("-recap", "+intro")
		seek(listOf(recap, intro), 40, 10) shouldContainExactly listOf("-intro", "+recap")
	}

	test("a seek inside a block, or from the end of one, changes nothing") {
		seek(listOf(intro), 40, 50).shouldBeEmpty()
		seek(listOf(intro), 90, 100).shouldBeEmpty()
	}

	test("a seek to the start of a block enters it") {
		seek(listOf(intro), 10, 30) shouldContainExactly listOf("+intro")
	}
})
