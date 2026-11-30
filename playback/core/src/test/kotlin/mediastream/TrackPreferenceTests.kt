package org.jellyfin.playback.core.mediastream

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

private fun audio(index: Int, language: String?, name: String? = null) = MediaStreamAudioTrack(
	index = index,
	codec = "ac3",
	title = listOfNotNull(name, language, "AC3").joinToString(" - "),
	name = name,
	language = language,
	bitrate = 0,
	channels = 2,
	sampleRate = 48000,
)

private fun sub(
	index: Int,
	language: String?,
	name: String? = null,
	forced: Boolean = false,
	default: Boolean = false,
	hearingImpaired: Boolean = false,
) =
	MediaStreamSubtitleTrack(
		index = index,
		codec = "subrip",
		// The server's display title, which moves with the flags: what [name] exists to avoid.
		title = listOfNotNull(name, language, "Default".takeIf { default }, "Forced".takeIf { forced }, "SUBRIP")
			.joinToString(" - "),
		name = name,
		language = language,
		isDefault = default,
		isForced = forced,
		isHearingImpaired = hearingImpaired,
	)

// Tom and Jerry Kids Show S03E49-51 "Stunt Cat" and S03E52-54 "Scrapheap", as the server lists them.
private val stuntCatAudio = listOf(audio(1, "zho", "Taiwan"), audio(2, "eng"), audio(3, "tha"))
private val stuntCatSubs = listOf(sub(4, "eng", "SDH"), sub(5, "zho", "Traditional, Taiwan"))
private val scrapheapAudio = listOf(audio(1, "eng"), audio(2, "spa", "Latin American"), audio(3, "por", "Brazilian"))
private val scrapheapSubs = listOf(
	sub(4, "spa", forced = true),
	sub(5, "por", forced = true),
	sub(6, "eng", "SDH"),
	sub(7, "spa"),
	sub(8, "por"),
)

class TrackPreferenceTests : FunSpec({
	test("a tie in the carried language goes to the file's default track, not the first one (task 208)") {
		// Carried from an episode whose English track had no title; here two untitled English tracks.
		val carried = TrackPreference(language = "eng", codec = "subrip")
		val subs = listOf(sub(3, "eng"), sub(4, "eng", default = true), sub(5, "spa"))
		carried.pick(subs) shouldBe 4
	}

	test("with no default among the tied tracks the file's order still decides") {
		val carried = TrackPreference(language = "eng", codec = "subrip")
		carried.pick(listOf(sub(3, "eng"), sub(4, "eng"))) shouldBe 3
	}

	test("the default flag never beats a better title, SDH or codec match") {
		val sdh = TrackPreference.of(sub(9, "eng", "SDH"))
		sdh.pick(listOf(sub(3, "eng", default = true), sub(4, "eng", "SDH"))) shouldBe 4

		val full = TrackPreference.of(sub(9, "eng", "Full"))
		full.pick(listOf(sub(3, "eng", "Signs", default = true), sub(4, "eng", "Full"))) shouldBe 4
	}

	test("a default track in another language is not picked") {
		val carried = TrackPreference(language = "eng", codec = "subrip")
		carried.pick(listOf(sub(3, "spa", default = true), sub(4, "eng"))) shouldBe 4
	}

	test("eng SDH picked in Stunt Cat lands on index 6 in Scrapheap") {
		TrackPreference.of(stuntCatSubs[0]).pick(scrapheapSubs) shouldBe 6
	}

	test("subtitles off stay off") {
		TrackPreference.OFF.pick(scrapheapSubs) shouldBe MediaStreamSubtitleTrack.INDEX_NONE
		TrackPreference.OFF.pick(scrapheapSubs, audioLanguage = "eng") shouldBe MediaStreamSubtitleTrack.INDEX_NONE
	}

	test("subtitles off keep the forced track in the language of the audio") {
		TrackPreference.OFF.pick(scrapheapSubs, audioLanguage = "spa") shouldBe 4
		TrackPreference.OFF.pick(scrapheapSubs, audioLanguage = "POR") shouldBe 5
		TrackPreference.OFF.pick(scrapheapSubs, audioLanguage = "und") shouldBe MediaStreamSubtitleTrack.INDEX_NONE
	}

	test("subtitles off pick the forced track of a same-language, same-codec pair, not the full one") {
		val pair = listOf(sub(3, "eng", "English"), sub(4, "eng", "English", forced = true))
		TrackPreference.OFF.pick(pair, audioLanguage = "eng") shouldBe 4
	}

	test("a forced track carries to the forced track, a full one to the full one") {
		TrackPreference.of(scrapheapSubs[0]).pick(scrapheapSubs) shouldBe 4
		TrackPreference.of(scrapheapSubs[3]).pick(scrapheapSubs) shouldBe 7
	}

	test("forced and full never stand in for each other") {
		val onlyForced = listOf(sub(3, "eng"), sub(4, "spa", forced = true))
		TrackPreference.of(scrapheapSubs[3]).pick(onlyForced) shouldBe null

		val onlyFull = listOf(sub(3, "eng"), sub(4, "spa"))
		TrackPreference.of(scrapheapSubs[0]).pick(onlyFull) shouldBe null
	}

	test("a language the next file lacks leaves the server default") {
		TrackPreference.of(stuntCatSubs[1]).pick(scrapheapSubs) shouldBe null
		TrackPreference.of(stuntCatAudio[0]).pick(scrapheapAudio) shouldBe null
	}

	test("audio carries by language") {
		TrackPreference.of(stuntCatAudio[1]).pick(scrapheapAudio) shouldBe 1
		TrackPreference.of(scrapheapAudio[0]).pick(stuntCatAudio) shouldBe 2
	}

	test("audio sharing a language is told apart by title") {
		val next = listOf(audio(1, "eng"), audio(2, "eng", "Commentary"), audio(3, "eng", "Director's Commentary"))
		TrackPreference.of(audio(5, "eng", "Commentary")).pick(next) shouldBe 2
		TrackPreference.of(audio(5, "eng", "Commentary by the director")).pick(next) shouldBe 3
		TrackPreference.of(audio(5, "eng")).pick(next) shouldBe 1
	}

	test("the default flag moving between files does not break the title match") {
		val next = listOf(sub(2, "eng"), sub(3, "eng", "SDH", default = true))
		TrackPreference.of(sub(9, "eng", "SDH")).pick(next) shouldBe 3
	}

	test("SDH and plain stay apart when the titles say nothing else") {
		val next = listOf(sub(2, "eng", "English SDH"), sub(3, "eng", "English"))
		TrackPreference.of(sub(9, "eng")).pick(next) shouldBe 3
		TrackPreference.of(sub(9, "eng", "SDH")).pick(next) shouldBe 2
		TrackPreference.of(sub(9, "eng", "Hearing impaired")).pick(next) shouldBe 2
	}

	test("the hearing impaired flag tells untitled tracks apart") {
		val next = listOf(sub(2, "eng", hearingImpaired = true), sub(3, "eng"))
		TrackPreference.of(sub(9, "eng")).pick(next) shouldBe 3
		TrackPreference.of(sub(9, "eng", hearingImpaired = true)).pick(next) shouldBe 2
		TrackPreference.of(sub(9, "eng", "SDH")).pick(next) shouldBe 2
	}

	test("languages compare without case") {
		TrackPreference(language = "ENG", title = "sdh").pick(scrapheapSubs) shouldBe 6
	}

	test("an untagged track carries by title only") {
		val next = listOf(sub(2, null, "Signs"), sub(3, null, "Full"))
		TrackPreference.of(sub(9, "und", "Full")).pick(next) shouldBe 3
		TrackPreference.of(sub(9, "", "full")).pick(next) shouldBe 3
		TrackPreference.of(sub(9, null)).pick(next) shouldBe null
		TrackPreference.of(sub(9, null, "Other")).pick(next) shouldBe null
	}

	test("an untagged track in the next file does not match a tagged choice") {
		TrackPreference.of(sub(9, "eng", "SDH")).pick(listOf(sub(2, "und", "SDH"))) shouldBe null
	}
})
