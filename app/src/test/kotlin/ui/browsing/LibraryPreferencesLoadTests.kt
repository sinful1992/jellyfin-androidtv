package org.jellyfin.androidtv.ui.browsing

import android.app.Application
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import org.jellyfin.androidtv.preference.LibraryPreferences
import org.jellyfin.androidtv.preference.PreferencesRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** A library's settings are read from the server without holding up the screen (task 271). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LibraryPreferencesLoadTests {
	private val screen = object : LifecycleOwner {
		override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.CREATED }
	}
	private val page = mockk<BrowseGridFragment> { every { viewLifecycleOwner } returns screen }
	private val settings = mockk<LibraryPreferences>()
	private val answer = CompletableDeferred<LibraryPreferences>()
	private val repository = mockk<PreferencesRepository> { coEvery { loadLibraryPreferences("shows") } coAnswers { answer.await() } }
	private val loaded = mutableListOf<LibraryPreferences>()

	private fun load() = page.loadLibraryPreferences(repository, "shows") { loaded += it }
	private fun idle() = shadowOf(Looper.getMainLooper()).idle()

	@Test
	fun `a slow server does not hold up the screen, the grid comes with the answer`() {
		load()
		idle()
		assertTrue(loaded.isEmpty())
		answer.complete(settings)
		idle()
		assertEquals(listOf(settings), loaded)
	}

	@Test
	fun `settings already read are there at once, so the page does not flash`() {
		answer.complete(settings)
		load()
		assertEquals(listOf(settings), loaded)
	}

	@Test
	fun `an answer after the page closed is dropped`() {
		load()
		screen.lifecycle.currentState = Lifecycle.State.DESTROYED
		answer.complete(settings)
		idle()
		assertTrue(loaded.isEmpty())
	}

	// The page needs Koin and the server, so this checks its wiring in the source
	@Test
	fun `the page waits for the settings before it builds or rebuilds a grid`() {
		val root = "src/main/java/org/jellyfin/androidtv"
		assertFalse(File("$root/preference/PreferencesRepository.kt").readText().contains("runBlocking"))
		val page = File("$root/ui/browsing/BrowseGridFragment.java").readText()
		fun body(start: String) = page.substringAfter(start).substringBefore("\n    }\n")
		assertFalse(body("public void onCreate(").contains("libraryPreferences"))
		body("public void onResume()").let { assertTrue(it.indexOf("libraryPreferences == null") in 0 until it.indexOf("libraryPreferences.get(")) }
		assertTrue(body("private void onLibraryPreferencesLoaded(").contains("showGrid();"))
	}
}
