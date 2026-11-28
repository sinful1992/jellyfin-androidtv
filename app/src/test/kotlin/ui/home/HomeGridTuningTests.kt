package org.jellyfin.androidtv.ui.home

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** Task 203: homeGridTuning and its test-build switch (debug.jellyfin.home), contract r3. */
class HomeGridTuningTests : FunSpec({
	val sk4 = 1080
	val default = HomeGridTuning(itemViewCacheSize = 12, extraLayoutSpacePx = 540, itemPrefetch = null, staggerBody = false)
	val off = HomeGridTuning(null, null, null, false)

	test("unset or empty = candidate A: 12 rows kept, half a screen beyond each edge, prefetch and stagger left alone") {
		homeGridTuning(sk4) shouldBe default
		homeGridTuning(sk4, null) shouldBe default
		homeGridTuning(sk4, "") shouldBe default
		homeGridTuning(sk4, "   ") shouldBe default
	}

	test("off = hero.84: no setter called") {
		homeGridTuning(sk4, "off") shouldBe off
		homeGridTuning(sk4, " off ") shouldBe off
	}

	test("off is case-sensitive: OFF is an unreadable entry, so the default") {
		homeGridTuning(sk4, "OFF") shouldBe default
		homeGridTuning(sk4, "Off") shouldBe default
	}

	test("off only alone: inside a list it is an unreadable entry") {
		homeGridTuning(sk4, "off,cache=3") shouldBe default.copy(itemViewCacheSize = 3)
	}

	test("each key on top of the default, whitespace trimmed") {
		homeGridTuning(sk4, " cache=8 ") shouldBe default.copy(itemViewCacheSize = 8)
		homeGridTuning(sk4, "cache = 8") shouldBe default.copy(itemViewCacheSize = 8)
		homeGridTuning(sk4, "extra=2160") shouldBe default.copy(extraLayoutSpacePx = 2160)
		homeGridTuning(sk4, "prefetch=0") shouldBe default.copy(itemPrefetch = false)
		homeGridTuning(sk4, "prefetch=1") shouldBe default.copy(itemPrefetch = true)
		homeGridTuning(sk4, "stagger=1") shouldBe default.copy(staggerBody = true)
		homeGridTuning(sk4, "stagger=0") shouldBe default
	}

	test("extra in tenths of a screen") {
		homeGridTuning(sk4, "extra=5s").extraLayoutSpacePx shouldBe 540
		homeGridTuning(sk4, "extra=20s").extraLayoutSpacePx shouldBe 2160
		homeGridTuning(sk4, "extra=0s").extraLayoutSpacePx shouldBe 0
		homeGridTuning(720, "extra=5s").extraLayoutSpacePx shouldBe 360
	}

	test("a combined spec, any order") {
		homeGridTuning(sk4, "stagger=1,cache=4,extra=10s,prefetch=0") shouldBe
			HomeGridTuning(itemViewCacheSize = 4, extraLayoutSpacePx = 1080, itemPrefetch = false, staggerBody = true)
	}

	test("duplicates: last readable one wins") {
		homeGridTuning(sk4, "cache=3,cache=7").itemViewCacheSize shouldBe 7
		homeGridTuning(sk4, "cache=3,cache=x").itemViewCacheSize shouldBe 3
	}

	test("unreadable entries keep the previous value") {
		homeGridTuning(sk4, "cache=-1") shouldBe default
		homeGridTuning(sk4, "cache=") shouldBe default
		homeGridTuning(sk4, "cache") shouldBe default
		homeGridTuning(sk4, "extra=abc") shouldBe default
		homeGridTuning(sk4, "extra=-2s") shouldBe default
		homeGridTuning(sk4, "extra=s") shouldBe default
		homeGridTuning(sk4, "extra=-1") shouldBe default
		homeGridTuning(sk4, "stagger=2") shouldBe default
		homeGridTuning(sk4, "prefetch=true") shouldBe default
		homeGridTuning(sk4, "speed=9") shouldBe default
		homeGridTuning(sk4, ",,,") shouldBe default
		homeGridTuning(sk4, "=") shouldBe default
		homeGridTuning(sk4, "cache=1=2") shouldBe default
	}

	test("never a negative extra space, whatever the spec (leanback rejects < 0)") {
		for (spec in listOf("extra=99999999s", "extra=2147483647s", "extra=2147483647", "extra=99999999999")) {
			val extra = homeGridTuning(sk4, spec).extraLayoutSpacePx!!
			(extra >= 0) shouldBe true
		}
	}

	test("a bad screen height gives no negative space") {
		homeGridTuning(-1).extraLayoutSpacePx shouldBe 0
		homeGridTuning(0).extraLayoutSpacePx shouldBe 0
		homeGridTuning(-1, "extra=5s").extraLayoutSpacePx shouldBe 0
	}
})
