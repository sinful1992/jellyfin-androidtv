package org.jellyfin.androidtv.ui.startup

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.CollectionType
import org.w3c.dom.Element
import java.io.File
import java.util.UUID
import javax.xml.parsers.DocumentBuilderFactory

private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
private const val APP_MUSIC = "android.intent.category.APP_MUSIC"

private fun view(name: String, type: CollectionType?) = BaseItemDto(
	id = UUID.randomUUID(),
	type = BaseItemKind.COLLECTION_FOLDER,
	name = name,
	collectionType = type,
)

/** Task 211: the SK4 remote's ♫ key (KEYCODE_MUSIC) opens the music library. */
class MusicLaunchTests : FunSpec({
	test("the alias the music key resolves to is a music launch") {
		MusicLaunch.isMusicLaunch("org.jellyfin.androidtv.startup.MusicStartupActivity", null, null) shouldBe true
	}

	test("a music category on the intent or on its selector is a music launch") {
		MusicLaunch.isMusicLaunch(null, setOf(APP_MUSIC), null) shouldBe true
		MusicLaunch.isMusicLaunch(null, setOf("android.intent.category.LAUNCHER"), setOf(APP_MUSIC)) shouldBe true
	}

	test("a normal launcher start, the old alias and an empty intent are not") {
		MusicLaunch.isMusicLaunch("org.jellyfin.androidtv.ui.startup.StartupActivity", setOf("android.intent.category.LEANBACK_LAUNCHER"), null) shouldBe false
		MusicLaunch.isMusicLaunch("org.jellyfin.androidtv.startup.StartupActivity", null, null) shouldBe false
		MusicLaunch.isMusicLaunch(null, null, null) shouldBe false
		MusicLaunch.isMusicLaunch(null, emptySet(), emptySet()) shouldBe false
	}

	test("a class that only contains the alias name is not a match") {
		MusicLaunch.isMusicLaunch("org.jellyfin.androidtv.startup.MusicStartupActivityOld", null, null) shouldBe false
	}

	test("the first music library is picked, in server order") {
		val music = view("Music", CollectionType.MUSIC)
		val second = view("Music 2", CollectionType.MUSIC)
		MusicLaunch.pickMusicView(listOf(view("Films", CollectionType.MOVIES), music, second)) shouldBe music
	}

	test("no music library, no libraries, or a library without a type picks nothing") {
		MusicLaunch.pickMusicView(listOf(view("Films", CollectionType.MOVIES), view("Mixed", null))) shouldBe null
		MusicLaunch.pickMusicView(emptyList()) shouldBe null
	}

	test("the manifest routes MAIN + APP_MUSIC to the startup activity, exported, through the alias") {
		val document = DocumentBuilderFactory.newInstance()
			.apply { isNamespaceAware = true }
			.newDocumentBuilder()
			.parse(File("src/main/AndroidManifest.xml"))
		val aliases = document.getElementsByTagName("activity-alias")
		val musicAliases = (0 until aliases.length).map { aliases.item(it) as Element }.filter { alias ->
			val categories = alias.getElementsByTagName("category")
			(0 until categories.length).any { (categories.item(it) as Element).getAttributeNS(ANDROID_NS, "name") == APP_MUSIC }
		}
		musicAliases.size shouldBe 1
		val alias = musicAliases.single()
		alias.getAttributeNS(ANDROID_NS, "name").endsWith(MusicLaunch.ALIAS_SUFFIX) shouldBe true
		alias.getAttributeNS(ANDROID_NS, "targetActivity") shouldBe ".ui.startup.StartupActivity"
		alias.getAttributeNS(ANDROID_NS, "exported") shouldBe "true"
		val actions = alias.getElementsByTagName("action")
		(0 until actions.length).map { (actions.item(it) as Element).getAttributeNS(ANDROID_NS, "name") } shouldBe
			listOf("android.intent.action.MAIN")
		val categories = alias.getElementsByTagName("category")
		(0 until categories.length).map { (categories.item(it) as Element).getAttributeNS(ANDROID_NS, "name") }.toSet() shouldBe
			setOf("android.intent.category.DEFAULT", APP_MUSIC)
	}
})
