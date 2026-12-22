package org.jellyfin.androidtv.ui.player.video

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.util.switchThenStart
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

private class FakePlayer(
	private val events: MutableList<String>,
	private val firstFrame: suspend () -> Unit = {},
	private val onRelease: () -> Unit = {},
) : ClipPlayer {
	override suspend fun awaitFirstFrame() {
		firstFrame()
		events += "frame"
	}

	override fun release() {
		events += "release"
		onRelease()
	}
}

private fun clip(
	hold: Duration = 20.milliseconds,
	afterClose: Duration = 20.milliseconds,
	limit: Duration = 200.milliseconds,
	open: suspend () -> ClipPlayer,
) = HdrClip(open, hold, afterClose, limit, log = {})

class HdrClipTests : FunSpec({
	val events = mutableListOf<String>()
	beforeTest { events.clear() }

	/** As VideoPlayerFragment does it: clip, then the mode switch, then the film. */
	suspend fun start(clip: HdrClip, isGone: () -> Boolean = { false }) = switchThenStart(
		switch = { clip.play(); if (!isGone()) events += "switch" },
		isGone = isGone,
		start = { events += "film" },
	)

	test("the clip is shown and closed before the switch, and the film comes last") {
		start(clip { FakePlayer(events) })
		events.shouldContainExactly("frame", "release", "switch", "film")
	}

	test("the first picture is held, and the box gets time after the close") {
		measureTime { clip(hold = 100.milliseconds, afterClose = 150.milliseconds, limit = 5.seconds) { FakePlayer(events) }.play() }
			.shouldBeGreaterThanOrEqualTo(240.milliseconds)
	}

	test("the surface is asked for only while the clip runs") {
		lateinit var clip: HdrClip
		var during = false
		clip = clip { FakePlayer(events, firstFrame = { during = clip.active }) }
		clip.active shouldBe false
		clip.play() shouldBe true
		during shouldBe true
		clip.active shouldBe false
	}

	test("a clip that can't be opened still gives the switch and the film") {
		start(clip { error("no decoder") })
		events.shouldContainExactly("switch", "film")
	}

	test("a clip that fails while playing is released and the film starts") {
		start(clip { FakePlayer(events, firstFrame = { error("decoder died") }) })
		events.shouldContainExactly("release", "switch", "film")
	}

	test("a release that throws does not stop the film") {
		start(clip { FakePlayer(events, onRelease = { error("stuck") }) })
		events.shouldContainExactly("frame", "release", "switch", "film")
	}

	test("a clip that never shows a picture is given up at the limit, without the wait after it") {
		val took = measureTime {
			start(clip(afterClose = 5.seconds) { FakePlayer(events, firstFrame = { awaitCancellation() }) })
		}
		events.shouldContainExactly("release", "switch", "film")
		took shouldBeLessThan 2.seconds
	}

	test("a surface that never comes is given up at the limit") {
		start(clip { awaitCancellation() })
		events.shouldContainExactly("switch", "film")
	}

	test("a first picture too late for the whole hold drops the clip instead of showing it briefly") {
		val took = measureTime {
			clip(hold = 1.seconds, limit = 1100.milliseconds) { FakePlayer(events, firstFrame = { delay(600) }) }.play() shouldBe false
		}
		took shouldBeLessThan 900.milliseconds
		events.shouldContainExactly("release")
	}

	test("a clip that is shown is always held in full") {
		val took = measureTime {
			clip(hold = 300.milliseconds, limit = 2.seconds, afterClose = Duration.ZERO) {
				FakePlayer(events, firstFrame = { delay(100) })
			}.play() shouldBe true
		}
		took shouldBeGreaterThanOrEqualTo 390.milliseconds
	}

	test("Back during the clip closes it at once, with no switch and no film") {
		var gone = false
		val clip = clip(limit = 20.seconds, hold = 10.seconds) { FakePlayer(events) }
		coroutineScope {
			val started = async(start = CoroutineStart.UNDISPATCHED) { start(clip) { gone } }
			delay(50)
			gone = true
			clip.cancel()
			started.await() shouldBe false
		}
		events.shouldContainExactly("frame", "release")
		clip.active shouldBe false
	}

	test("the app going to the background closes the clip, and the switch goes on as today") {
		val clip = clip(limit = 20.seconds, hold = 10.seconds, afterClose = 10.seconds) { FakePlayer(events) }
		val took = measureTime {
			coroutineScope {
				val started = async(start = CoroutineStart.UNDISPATCHED) { start(clip) }
				delay(50)
				clip.cancel()
				started.await() shouldBe true
			}
		}
		took shouldBeLessThan 2.seconds
		events.shouldContainExactly("frame", "release", "switch", "film")
	}

	test("the player destroyed during the clip releases it and starts nothing") {
		val clip = clip(limit = 20.seconds, hold = 10.seconds) { FakePlayer(events) }
		coroutineScope {
			val job = launch(start = CoroutineStart.UNDISPATCHED) { start(clip) }
			delay(50)
			job.cancelAndJoin()
		}
		events.shouldContainExactly("frame", "release")
		events shouldNotContain "film"
	}

	test("cancelling with no clip running does nothing, and it can play twice") {
		val clip = clip { FakePlayer(events) }
		clip.cancel()
		clip.play() shouldBe true
		clip.cancel()
		clip.play() shouldBe true
	}

	test("the default waits stay inside the contract: clip 3 s, whole delay 5 s") {
		val source = File("src/main/java/org/jellyfin/androidtv/ui/player/video/HdrClip.kt").readText()
		source shouldContain "limit: Duration = 3.seconds"
		source shouldContain "afterClose: Duration = 1900.milliseconds"
	}

	test("the bundled file is HDR10 (BT.2020, PQ) and has no sound") {
		val file = File("src/main/res/raw/hdr10_black.mp4").readBytes().toString(Charsets.ISO_8859_1)
		val colr = file.indexOf("colrnclx")
		(colr > 0) shouldBe true
		// primaries 9 = BT.2020, transfer 16 = PQ, matrix 9 = BT.2020 non-constant
		file.substring(colr + 8, colr + 14).map { it.code } shouldContainExactly listOf(0, 9, 0, 16, 0, 9)
		file shouldContain "hvc1"
		file shouldNotContain "soun"
	}
})
