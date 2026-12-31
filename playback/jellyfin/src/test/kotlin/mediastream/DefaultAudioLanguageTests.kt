package org.jellyfin.playback.jellyfin.mediastream

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType

/** A track without a language is not the same as no track: the first must not borrow another's. */
class DefaultAudioLanguageTests : FunSpec({
	fun stream(index: Int, type: MediaStreamType, language: String?) = mockk<MediaStream> {
		every { this@mockk.index } returns index
		every { this@mockk.type } returns type
		every { this@mockk.language } returns language
	}

	fun language(default: Int?) = MediaInfo("session", mockk<MediaSourceInfo> {
		every { defaultAudioStreamIndex } returns default
		every { mediaStreams } returns listOf(
			stream(0, MediaStreamType.VIDEO, "fre"),
			stream(1, MediaStreamType.AUDIO, "eng"),
			stream(2, MediaStreamType.AUDIO, null),
		)
	}).getDefaultAudioLanguage()

	test("the language of the track the server picked") { language(1) shouldBe "eng" }
	test("blank for a track without one") { language(2) shouldBe "" }
	test("null when the server picked none, or no sound of this file") {
		language(null) shouldBe null
		language(0) shouldBe null
		language(9) shouldBe null
	}
})
