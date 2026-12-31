package org.jellyfin.androidtv.ui.player.video

import androidx.compose.ui.unit.IntSize
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import java.io.File

/** Task 293: Zoom mode and three more settings did nothing, left over from the old player. */
class VideoZoomTests : FunSpec({
	val tv = IntSize(1920, 1080)

	test("a cropped picture covers the screen in its own shape") {
		coveringSize(tv, 2.4f) shouldBe IntSize(2592, 1080)
		coveringSize(tv, 4f / 3f) shouldBe IntSize(1920, 1440)
		coveringSize(tv, 16f / 9f) shouldBe tv
		// An upright phone video
		coveringSize(tv, 9f / 16f) shouldBe IntSize(1920, 3413)
		coveringSize(IntSize.Zero, 2.4f) shouldBe IntSize.Zero
	}

	test("every setting on a settings screen is used somewhere else") {
		val root = File("src/main/java/org/jellyfin/androidtv")
		val preferences = File(root, "preference/UserPreferences.kt").readText()
		val names = Regex("""\tva[rl] (\w+) = \w*[pP]reference""").findAll(preferences).map { it.groupValues[1] }.toList()
		(names.size > 40) shouldBe true

		val (screens, rest) = root.walk().filter { it.extension == "kt" || it.extension == "java" }
			.filterNot { it.parentFile.name == "preference" }
			.partition { "/ui/settings/" in it.invariantSeparatorsPath }
			.let { (a, b) -> a.map(File::readText) to b.map(File::readText) }
		fun List<String>.mention(name: String) = any { Regex("UserPreferences\\.(Companion\\.)?(get)?$name\\b", RegexOption.IGNORE_CASE).containsMatchIn(it) }

		names.filter { screens.mention(it) && !rest.mention(it) }.shouldBeEmpty()
	}
})
