package org.jellyfin.androidtv.ui.player.video

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File

private val player = File("src/main/java/org/jellyfin/androidtv/ui/player/video/VideoPlayerFragment.kt").readText()
private val module = File("src/main/java/org/jellyfin/androidtv/di/PlaybackModule.kt").readText()

/** The parts of the HDR10 clip that only exist inside the player page (task 277). */
class HdrClipWiringTests : FunSpec({
	test("the player shows the clip inside the mode switch, before the film") {
		player shouldContain "switcher.switchFor(item, beforeSwitch = { showHdrClip(item) })"
		player shouldContain "HdrClipGate.decide(Build.MODEL, item?.type, range, lastVideo.wasHdr10)"
		player shouldContain "return !leaving && !removed"
	}

	test("a stopped player closes the clip, after it knows whether it is being removed") {
		val onStop = player.substring(player.indexOf("override fun onStop()"))
		val removed = onStop.indexOf("removed = isRemoving")
		val cancel = onStop.indexOf("hdrClip.cancel()")
		(removed in 0 until cancel) shouldBe true
	}

	test("the last video is followed by a player service") {
		module shouldContain "provide(LastVideoPlayerService(get(), ProcessLifecycleOwner.get().lifecycle))"
		module shouldContain "single { LastVideo() }"
	}
})
