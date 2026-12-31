package org.jellyfin.androidtv.ui.player.base

import androidx.media3.ui.SubtitleView
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import org.jellyfin.androidtv.preference.UserPreferences

/** Task 293: in dp the text was 36 px on the SK4 and 48 px on the Bravia; without a setting it is 58 px on both. */
class SubtitleTextSizeTests : FunSpec({
	test("the default size is the player's own, and the others follow in proportion") {
		val normal = SubtitleView.DEFAULT_TEXT_SIZE_FRACTION
		subtitleTextSizeFraction(UserPreferences.subtitlesTextSize.defaultValue) shouldBe (normal plusOrMinus 0.0001f)
		subtitleTextSizeFraction(48f) shouldBe (normal * 2 plusOrMinus 0.0001f)
		subtitleTextSizeFraction(8f) shouldBe (normal / 3 plusOrMinus 0.0001f)
	}
})
