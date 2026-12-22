package org.jellyfin.androidtv.util

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.androidtv.ui.playback.record
import org.jellyfin.androidtv.util.HdrClipGate.Decision
import org.jellyfin.playback.core.mediastream.BasicMediaStream
import org.jellyfin.playback.core.mediastream.MediaConversionMethod
import org.jellyfin.playback.core.mediastream.MediaStream
import org.jellyfin.playback.core.mediastream.MediaStreamAudioTrack
import org.jellyfin.playback.core.mediastream.MediaStreamContainer
import org.jellyfin.playback.core.mediastream.MediaStreamTrack
import org.jellyfin.playback.core.mediastream.MediaStreamVideoTrack
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.VideoRangeType

private fun stream(
	id: String,
	range: String?,
	conversion: MediaConversionMethod = MediaConversionMethod.None,
) = BasicMediaStream(
	id, conversion, MediaStreamContainer("mkv"),
	listOf<MediaStreamTrack>(MediaStreamVideoTrack(0, "hevc", bitrate = 0, width = 3840, height = 2160, videoRange = range)),
)

private val music = BasicMediaStream(
	"song", MediaConversionMethod.None, MediaStreamContainer("flac"),
	listOf<MediaStreamTrack>(MediaStreamAudioTrack(0, "flac", bitrate = 0, channels = 2, sampleRate = 44100)),
)

/** Loading, then playing, as every normal start goes. */
private fun LastVideo.play(stream: MediaStream) {
	record(stream, playing = false)
	record(stream, playing = true)
}

class HdrClipGateTests : FunSpec({
	test("only HDR10 and HDR10+ get the clip on the SK4, over every range the server knows") {
		val played = VideoRangeType.entries.filter { HdrClipGate.decide("SK4", BaseItemKind.MOVIE, it, false) == Decision.PLAY }
		played.toSet() shouldBe setOf(VideoRangeType.HDR10, VideoRangeType.HDR10_PLUS)
		HdrClipGate.decide("SK4", BaseItemKind.MOVIE, null, false) shouldBe Decision.NOT_HDR10
	}

	test("no other device gets it, also not one whose name only contains SK4") {
		listOf("Chromecast", "BRAVIA 4K VH21", "SHIELD Android TV", "SK4 Pro", "sk4", "", null).forEach {
			HdrClipGate.decide(it, BaseItemKind.MOVIE, VideoRangeType.HDR10, false) shouldBe Decision.OTHER_DEVICE
		}
	}

	test("episodes get it like films, live TV never does") {
		fun decide(type: BaseItemKind) = HdrClipGate.decide("SK4", type, VideoRangeType.HDR10, false)
		decide(BaseItemKind.EPISODE) shouldBe Decision.PLAY
		decide(BaseItemKind.LIVE_TV_CHANNEL) shouldBe Decision.LIVE_TV
		decide(BaseItemKind.TV_CHANNEL) shouldBe Decision.LIVE_TV
		decide(BaseItemKind.LIVE_TV_PROGRAM) shouldBe Decision.LIVE_TV
	}

	test("HDR10 after HDR10 starts without it") {
		HdrClipGate.decide("SK4", BaseItemKind.MOVIE, VideoRangeType.HDR10, true) shouldBe Decision.AFTER_HDR10
	}

	test("a fresh app knows nothing, so the clip plays") {
		LastVideo().wasHdr10 shouldBe false
	}

	test("an HDR10 or HDR10+ film counts once it plays, and still after a pause") {
		for (range in listOf("HDR10", "HDR10_PLUS")) {
			val last = LastVideo()
			last.record(stream("a", range), playing = false)
			last.wasHdr10 shouldBe false
			last.record(stream("a", range), playing = true)
			last.wasHdr10 shouldBe true
			last.record(stream("a", range), playing = false)
			last.wasHdr10 shouldBe true
		}
	}

	test("a Dolby Vision or SDR film after it takes that back, even when it never got to play") {
		for (range in listOf("DOVI", "DOVI_WITH_HDR10", "DOVI_WITH_HDR10_PLUS", "SDR", "HLG", "UNKNOWN", "nonsense", null)) {
			val last = LastVideo()
			last.play(stream("a", "HDR10"))
			last.record(stream("b", range), playing = false)
			last.wasHdr10 shouldBe false
			last.record(stream("b", range), playing = true)
			last.wasHdr10 shouldBe false
		}
	}

	test("a film the server converts is not trusted to be HDR10, a repacked one is") {
		LastVideo().also { it.play(stream("a", "HDR10", MediaConversionMethod.Transcode)) }.wasHdr10 shouldBe false
		LastVideo().also { it.play(stream("a", "HDR10", MediaConversionMethod.Remux)) }.wasHdr10 shouldBe true
	}

	test("music in between changes nothing") {
		val last = LastVideo()
		last.play(stream("a", "HDR10"))
		last.record(music, playing = true)
		last.wasHdr10 shouldBe true
	}

	test("the next film in a queue does not count while the one before it still plays") {
		val last = LastVideo()
		last.play(stream("a", "DOVI"))
		last.record(stream("b", "HDR10"), playing = true)
		last.record(stream("b", "HDR10"), playing = true)
		last.wasHdr10 shouldBe false
		last.play(stream("b", "HDR10"))
		last.wasHdr10 shouldBe true
	}

	test("the app leaving the screen forgets it, until the film really plays again") {
		val last = LastVideo()
		last.play(stream("a", "HDR10"))
		last.forget()
		last.wasHdr10 shouldBe false
		last.record(stream("a", "HDR10"), playing = false)
		last.wasHdr10 shouldBe false
		last.record(stream("a", "HDR10"), playing = true)
		last.wasHdr10 shouldBe true
	}
})
