package org.jellyfin.androidtv.ui.player.video

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaStream
import java.io.File
import java.util.UUID
import kotlin.time.Duration

private fun film(range: String?, type: BaseItemKind = BaseItemKind.MOVIE) = BaseItemDto(
	id = UUID.randomUUID(),
	type = type,
	mediaStreams = listOfNotNull(
		stream("Audio", 0, null),
		range?.let { stream("Video", 1, it) },
	),
)

private fun stream(type: String, index: Int, range: String?) = Json.decodeFromString<MediaStream>(
	"""
	{"Type":"$type","Index":$index,"VideoRangeType":"${range ?: "Unknown"}",
	"IsInterlaced":false,"IsDefault":true,"IsForced":false,"IsHearingImpaired":false,"IsExternal":false,
	"IsTextSubtitleStream":false,"SupportsExternalStream":false}
	"""
)

/** When the player page shows the HDR10 clip, and whether the display switches after it (task 277). */
class HdrClipWiringTests : FunSpec({
	class Page(val model: String = "SK4", var wasHdr10: Boolean = false, private val firstFrame: suspend () -> Unit = {}) {
		var clips = 0
		var leaving = false
		private val clip = HdrClip(
			openPlayer = {
				clips++
				object : ClipPlayer {
					override suspend fun awaitFirstFrame() = firstFrame()
					override fun release() = Unit
				}
			},
			hold = Duration.ZERO, afterClose = Duration.ZERO, log = {},
		)
		val start = HdrClipStart(clip, model, { wasHdr10 }, { leaving }, log = {})
	}

	test("an HDR10 film on the SK4 gets the clip, and then the switch") {
		for (range in listOf("HDR10", "HDR10Plus")) Page().run {
			start.beforeSwitch(film(range)) shouldBe true
			clips shouldBe 1
		}
	}

	test("other films, live TV, other devices and unknown items get no clip, but do get the switch") {
		for ((page, item) in listOf(
			Page() to film("DOVI"),
			Page() to film("SDR"),
			Page() to film(null),
			Page() to null,
			Page() to film("HDR10", BaseItemKind.TV_CHANNEL),
			Page(model = "BRAVIA 4K VH21") to film("HDR10"),
		)) page.run {
			start.beforeSwitch(item) shouldBe true
			clips shouldBe 0
		}
	}

	test("what played last is asked for each film, not once") {
		Page(wasHdr10 = true).run {
			start.beforeSwitch(film("HDR10"))
			clips shouldBe 0
			wasHdr10 = false
			start.beforeSwitch(film("HDR10"))
			clips shouldBe 1
		}
	}

	test("a page out of sight shows no clip but still switches; back in sight it shows it") {
		Page().run {
			start.onStop(removing = false)
			start.stopped shouldBe true
			start.beforeSwitch(film("HDR10")) shouldBe true
			clips shouldBe 0
			start.onStart()
			start.stopped shouldBe false
			start.beforeSwitch(film("HDR10")) shouldBe true
			clips shouldBe 1
		}
	}

	/** Runs [during] while the clip waits for its picture. Unconfined, as on the main thread: closing it goes on at once. */
	suspend fun Page.whileClipRuns(during: Page.() -> Unit): Boolean = coroutineScope {
		val switch = async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { start.beforeSwitch(film("HDR10")) }
		clips shouldBe 1
		switch.isCompleted shouldBe false
		during()
		// Closed by the page, not by the clip giving up after its own limit.
		switch.isCompleted shouldBe true
		switch.await()
	}

	test("a page removed during the clip closes it and does not switch") {
		Page { awaitCancellation() }.whileClipRuns { start.onStop(removing = true) } shouldBe false
	}

	test("a page only hidden during the clip closes it and still switches") {
		Page { awaitCancellation() }.whileClipRuns { start.onStop(removing = false) } shouldBe true
	}

	test("a player left during the clip does not switch") {
		Page { awaitCancellation() }.whileClipRuns {
			leaving = true
			start.onStop(removing = false)
		} shouldBe false
	}

	// What is left is the page and the module calling it, which needs the whole app to run.
	test("the page and the app's module use it") {
		val page = File("src/main/java/org/jellyfin/androidtv/ui/player/video/VideoPlayerFragment.kt").readText()
		val calls = listOf(
			"switcher.switchFor(item, beforeSwitch = { hdrClipStart.beforeSwitch(item) })",
			"hdrClipStart.onStart()",
			"hdrClipStart.onStop(removing = isRemoving)",
			"HdrClipStart(hdrClip, Build.MODEL, wasHdr10 = { lastVideo.wasHdr10 }, isLeaving = { leaving })",
		)
		calls.filter { it in page }.shouldContainExactly(calls)

		val module = File("src/main/java/org/jellyfin/androidtv/di/PlaybackModule.kt").readText()
		module shouldContain "provide(LastVideoPlayerService(get(), ProcessLifecycleOwner.get().lifecycle))"
		module shouldContain "single { LastVideo() }"
	}
})
