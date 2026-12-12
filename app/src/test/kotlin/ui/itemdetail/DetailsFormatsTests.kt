package org.jellyfin.androidtv.ui.itemdetail

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.jellyfin.androidtv.R
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.VideoRangeType

private val names = mapOf(
	R.string.dolby_vision to "Dolby Vision",
	R.string.dolby_vision_with_el to "Dolby Vision with EL",
	R.string.hdr10 to "HDR10",
	R.string.hdr10_plus to "HDR10+",
	R.string.hlg to "HLG",
	R.string.truehd to "TrueHD",
	R.string.truehd_atmos to "TrueHD Atmos",
	R.string.eac3_atmos to "DD+ Atmos",
	R.string.dolby_atmos to "Dolby Atmos",
	R.string.dts_x to "DTS:X",
	R.string.dts_hd to "DTS-HD",
	R.string.dca to "DTS",
	R.string.ac3 to "DD",
	R.string.eac3 to "DD+",
	R.string.sdr to "SDR",
	R.string.lbl_sd to "SD",
	R.string.lbl_3d to "3D",
	R.string.indicator_subtitles to "CC",
	R.string.indicator_subtitles_hearing_impaired to "SDH",
)
private val label: (Int) -> String = { names.getValue(it) }

private fun video(width: Int = 1920, height: Int = 1080, range: VideoRangeType = VideoRangeType.SDR, interlaced: Boolean = false) = mockk<MediaStream> {
	every { type } returns MediaStreamType.VIDEO
	every { this@mockk.width } returns width
	every { this@mockk.height } returns height
	every { videoRangeType } returns range
	every { isInterlaced } returns interlaced
	every { index } returns 0
}

private fun audio(codec: String?, profile: String? = null, index: Int = 1, channels: String? = "stereo") = mockk<MediaStream> {
	every { type } returns MediaStreamType.AUDIO
	every { this@mockk.codec } returns codec
	every { this@mockk.profile } returns profile
	every { this@mockk.index } returns index
	every { channelLayout } returns channels
}

private fun subtitle(sdh: Boolean = false) = mockk<MediaStream> {
	every { type } returns MediaStreamType.SUBTITLE
	every { isHearingImpaired } returns sdh
	every { index } returns 9
}

private fun source(vararg streams: MediaStream, defaultAudio: Int? = null) = mockk<MediaSourceInfo> {
	every { mediaStreams } returns streams.toList()
	every { defaultAudioStreamIndex } returns defaultAudio
	every { video3dFormat } returns null
}

class DetailsFormatsTests : FunSpec({
	test("4K Dolby Vision with TrueHD Atmos shows all three, in order") {
		detailsPremiumFormats(
			source(video(3840, 2160, VideoRangeType.DOVI_WITH_HDR10), audio("truehd", "Dolby TrueHD + Dolby Atmos")),
			label,
		) shouldBe listOf("4K", "Dolby Vision", "TrueHD Atmos")
	}

	test("a 1080p SDR file with AC3 shows nothing") {
		detailsPremiumFormats(source(video(), audio("ac3")), label).shouldBeEmpty()
	}

	test("plain TrueHD without Atmos") {
		detailsPremiumFormats(source(video(), audio("truehd")), label) shouldBe listOf("TrueHD")
	}

	test("EAC3 Atmos and DTS:X and DTS-HD") {
		detailsPremiumFormats(source(video(), audio("eac3", "Dolby Digital Plus + Dolby Atmos")), label) shouldBe listOf("DD+ Atmos")
		detailsPremiumFormats(source(video(), audio("dts", "DTS:X")), label) shouldBe listOf("DTS:X")
		detailsPremiumFormats(source(video(), audio("dts", "DTS-HD MA")), label) shouldBe listOf("DTS-HD")
		detailsPremiumFormats(source(video(), audio("dts", "DTS-HD MA + DTS:X")), label) shouldBe listOf("DTS:X")
		detailsPremiumFormats(source(video(), audio("dts", "DTS-HD HRA")), label).shouldBeEmpty()
	}

	test("plain DTS core and EAC3 without Atmos are ordinary") {
		detailsPremiumFormats(source(video(), audio("dts", "DTS")), label).shouldBeEmpty()
		detailsPremiumFormats(source(video(), audio("eac3")), label).shouldBeEmpty()
	}

	test("Dolby Vision with an enhancement layer is named as such, one tag only") {
		detailsPremiumFormats(source(video(range = VideoRangeType.DOVI_WITH_ELHDR10_PLUS)), label) shouldBe listOf("Dolby Vision with EL")
	}

	test("HDR10, HDR10+ and HLG") {
		detailsPremiumFormats(source(video(range = VideoRangeType.HDR10)), label) shouldBe listOf("HDR10")
		detailsPremiumFormats(source(video(range = VideoRangeType.HDR10_PLUS)), label) shouldBe listOf("HDR10+")
		detailsPremiumFormats(source(video(range = VideoRangeType.HLG)), label) shouldBe listOf("HLG")
	}

	test("the default audio track is the one described, not the first") {
		detailsPremiumFormats(
			source(video(), audio("ac3", index = 1), audio("truehd", "Dolby TrueHD + Dolby Atmos", index = 2), defaultAudio = 2),
			label,
		) shouldBe listOf("TrueHD Atmos")
	}

	test("a default index that is not an audio track falls back to the first audio") {
		detailsPremiumFormats(source(video(), audio("truehd", index = 1), defaultAudio = 0), label) shouldBe listOf("TrueHD")
	}

	test("no version, no streams, or a vertical 4K phone clip") {
		detailsPremiumFormats(null, label).shouldBeEmpty()
		detailsPremiumFormats(source(), label).shouldBeEmpty()
		detailsPremiumFormats(source(video(2160, 3840, VideoRangeType.UNKNOWN)), label) shouldBe listOf("4K")
		detailsPremiumFormats(source(video(1440, 2560)), label).shouldBeEmpty()
	}

	test("8K") {
		detailsPremiumFormats(source(video(7680, 4320, VideoRangeType.UNKNOWN)), label) shouldBe listOf("8K")
	}

	fun all(source: MediaSourceInfo?) = allFormats(source, label).map { it.text }

	test("a 1080p stereo show is never left without tags on its details pages (task 252)") {
		for (type in listOf(BaseItemKind.SERIES, BaseItemKind.EPISODE)) {
			detailsFormats(type, source(video(), audio("aac")), label).map { it.text } shouldBe listOf("1080p", "AAC")
		}
	}

	test("a film still names only its premium formats (USER #12434)") {
		detailsFormats(BaseItemKind.MOVIE, source(video(), audio("aac")), label).shouldBeEmpty()
		detailsFormats(BaseItemKind.MOVIE, source(video(3840, 2160, VideoRangeType.HDR10), audio("ac3")), label).map { it.text } shouldBe listOf("4K", "HDR10")
	}

	test("the whole set, in the season page's order: Prehistoric Planet S3E1") {
		all(source(video(3840, 2160, VideoRangeType.HDR10_PLUS), audio("eac3", "Dolby Digital Plus + Dolby Atmos", channels = "5.1"), subtitle())) shouldBe
			listOf("CC", "4K", "HDR10+", "DD+ Atmos", "5.1")
	}

	test("Blue Planet III S1E1: 4K HLG, stereo left out") {
		all(source(video(3840, 2160, VideoRangeType.HLG), audio("aac"))) shouldBe listOf("4K", "HLG", "AAC")
	}

	test("only subtitles are muted, SDH before CC") {
		allFormats(source(video(), audio("dca", "DTS", channels = "5.1"), subtitle(), subtitle(sdh = true)), label) shouldBe listOf(
			FormatTag("SDH", muted = true), FormatTag("CC", muted = true), FormatTag("1080p"), FormatTag("DTS"), FormatTag("5.1"),
		)
	}

	test("Dolby Vision is named with its base layer") {
		all(source(video(3840, 2160, VideoRangeType.DOVI_WITH_HDR10_PLUS))) shouldBe listOf("4K", "Dolby Vision", "HDR10+")
		all(source(video(3840, 2160, VideoRangeType.DOVI_WITH_SDR))) shouldBe listOf("4K", "Dolby Vision", "SDR")
	}

	test("every resolution has a name, wide films and interlaced included") {
		fun name(width: Int, height: Int, interlaced: Boolean = false) = all(source(video(width, height, interlaced = interlaced))).single()
		name(7680, 4320) shouldBe "8K"
		name(3840, 1600) shouldBe "4K"
		name(2560, 1440) shouldBe "1440p"
		name(1920, 800) shouldBe "1080p"
		name(1920, 1080, interlaced = true) shouldBe "1080i"
		name(1280, 720) shouldBe "720p"
		name(720, 576) shouldBe "480p"
		name(320, 240) shouldBe "SD"
	}

	test("nothing to name: no episode found, no streams, unknown codec") {
		all(null).shouldBeEmpty()
		all(source()).shouldBeEmpty()
		all(source(audio(null, channels = null))).shouldBeEmpty()
	}

	test("the default audio is found by its stream index, not its place in the list") {
		all(source(audio("ac3", index = 1), audio("eac3", index = 2), defaultAudio = 2)) shouldBe listOf("DD+")
	}
})
