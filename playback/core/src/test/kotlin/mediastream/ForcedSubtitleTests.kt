package org.jellyfin.playback.core.mediastream

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.jellyfin.playback.core.NoOpPlayerVolumeState
import org.jellyfin.playback.core.PlaybackManager
import org.jellyfin.playback.core.PlaybackManagerOptions
import org.jellyfin.playback.core.backend.PlayerBackend
import org.jellyfin.playback.core.backend.PlayerBackendEventListener
import org.jellyfin.playback.core.queue.QueueEntry
import org.jellyfin.playback.core.queue.QueueService
import org.jellyfin.playback.core.queue.supplier.QueueSupplier
import java.util.Collections
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val NONE = MediaStreamSubtitleTrack.INDEX_NONE

private fun audio(index: Int, language: String?, isDefault: Boolean = false) =
	MediaStreamAudioTrack(index, "truehd", language = language, isDefault = isDefault, bitrate = 0, channels = 8, sampleRate = 48000)

private fun sub(
	index: Int,
	language: String,
	forced: Boolean = false,
	isDefault: Boolean = false,
	external: Boolean = false,
	name: String? = if (forced) "Forced only" else null,
	hearingImpaired: Boolean = false,
) = MediaStreamSubtitleTrack(
	index, "pgssub",
	name = name, language = language, isForced = forced, isDefault = isDefault, isExternal = external, isHearingImpaired = hearingImpaired,
)

/** The tracks of Spies in Disguise as the server lists them (#20850), with a French dub added. */
private val spies = listOf(
	audio(1, "eng", isDefault = true),
	audio(2, "fre"),
	sub(3, "eng", forced = true, isDefault = true),
	sub(4, "eng"),
	sub(5, "fre"),
	sub(6, "spa", forced = true),
)

private class Film(
	private val tracks: List<MediaStreamTrack> = spies,
	private val serverSubtitle: Int? = NONE,
	private val serverAudioLanguage: String? = "eng",
	@Volatile var conversion: MediaConversionMethod = MediaConversionMethod.None,
) {
	/** The subtitle each stream was asked for with. */
	val asked: MutableList<Int?> = Collections.synchronizedList(mutableListOf())
	private var listener: PlayerBackendEventListener? = null
	val backend = mockk<PlayerBackend>(relaxed = true) {
		every { setListener(any()) } answers { listener = firstArg() }
		every { selectSubtitleTrack(any()) } answers { conversion == MediaConversionMethod.None }
		every { selectAudioTrack(any()) } answers { conversion == MediaConversionMethod.None }
	}
	private val resolver = object : MediaStreamResolver {
		override suspend fun getStream(queueEntry: QueueEntry): PlayableMediaStream {
			asked += queueEntry.selectedSubtitleStreamIndex
			return PlayableMediaStream(
				identifier = "session-${asked.size}",
				conversionMethod = conversion,
				container = MediaStreamContainer("mkv"),
				tracks = tracks,
				queueEntry = queueEntry,
				url = "http://server/stream",
				defaultAudioLanguage = serverAudioLanguage,
				defaultSubtitleStreamIndex = serverSubtitle,
			)
		}

		override fun getKnownTracks(queueEntry: QueueEntry) = tracks
	}
	val queue = QueueService()
	val entries = List(2) { QueueEntry().apply { trackCarryGroup = "group" } }
	val entry = entries.first()
	val service = MediaStreamService(listOf(resolver), Duration.ZERO, null) { "alice" }
	val manager = PlaybackManager(
		backend = backend,
		services = mutableListOf(queue, service),
		options = PlaybackManagerOptions(NoOpPlayerVolumeState(), { 10.seconds }, { 10.seconds }),
	)

	suspend fun play(): Film = apply {
		queue.addSupplier(object : QueueSupplier {
			override val size = entries.size
			override suspend fun getItem(index: Int) = entries.getOrNull(index)
		})
		verify(timeout = 5_000) { backend.playItem(entry, any()) }
	}

	fun refuseDirectPlay() {
		conversion = MediaConversionMethod.Remux
		requireNotNull(listener).onMediaStreamUnplayable(requireNotNull(entry.mediaStream))
		// The server is asked in the background
		verify(timeout = 5_000, exactly = 2) { backend.playItem(entry, any()) }
	}
}

/**
 * Task 293, USER: the subtitles that belong to the original film were not shown with subtitles off.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ForcedSubtitleTests : FunSpec({
	beforeTest { Dispatchers.setMain(UnconfinedTestDispatcher()) }
	afterTest { Dispatchers.resetMain() }

	test("a film opened with subtitles off shows its forced track") {
		val film = Film().play()
		film.entry.shownSubtitleStreamIndex shouldBe 3
		// Nobody chose it, so nothing is reported or sent as a choice.
		film.entry.selectedSubtitleStreamIndex shouldBe null
		film.asked shouldContainExactly listOf(null)
	}

	test("a film without a forced track in the language of its sound shows none") {
		// The Terminator: forced tracks in other languages only
		Film(tracks = listOf(audio(1, "eng", true), sub(3, "spa", forced = true), sub(4, "eng"))).play()
			.entry.shownSubtitleStreamIndex shouldBe NONE
		Film(tracks = listOf(audio(1, "eng", true), sub(4, "eng", isDefault = true))).play()
			.entry.shownSubtitleStreamIndex shouldBe NONE
		Film(tracks = listOf(audio(1, null, true), sub(3, "eng", forced = true)), serverAudioLanguage = null).play()
			.entry.shownSubtitleStreamIndex shouldBe NONE
	}

	test("a full track that is only flagged forced stays off") {
		// Die Hard 2, Supernatural; The Green Mile; the flag the server can set
		val full = listOf(
			sub(3, "eng", forced = true, name = null),
			sub(3, "eng", forced = true, name = " "),
			sub(3, "eng", forced = true, name = "English SRT [SDH Stripped]"),
			sub(3, "eng", forced = true, hearingImpaired = true),
		)
		for (track in full) {
			val sound = audio(1, "eng", true)
			Film(tracks = listOf(sound, track)).play().entry.shownSubtitleStreamIndex shouldBe NONE

			// Nor does it stand in the way of a real one behind it
			Film(tracks = listOf(sound, track, sub(4, "eng", forced = true))).play().entry.shownSubtitleStreamIndex shouldBe 4

			// "None" over another track hides everything, and it can still be picked by hand
			val film = Film(tracks = listOf(sound, track, sub(4, "eng")), serverSubtitle = 4).play()
			film.manager.selectSubtitleStream(NONE)
			film.entry.shownSubtitleStreamIndex shouldBe NONE
			film.manager.selectSubtitleStream(3)
			film.entry.shownSubtitleStreamIndex shouldBe 3
		}
	}

	test("a sound without a language shows none, not the lines for the default sound") {
		val tracks = listOf(audio(1, "eng", true), audio(2, null), sub(3, "eng", forced = true))
		val film = Film(tracks).play()
		film.entry.shownSubtitleStreamIndex shouldBe 3
		film.manager.selectAudioStream(2)
		film.entry.shownSubtitleStreamIndex shouldBe NONE

		// Picked by the server: a blank language, which is not the same as no pick
		Film(tracks, serverAudioLanguage = "").play().entry.shownSubtitleStreamIndex shouldBe NONE
	}

	test("a subtitle the server picked stands") {
		Film(serverSubtitle = 4).play().entry.shownSubtitleStreamIndex shouldBe 4
	}

	test("the sound the server picked counts, not the file's default") {
		val tracks = listOf(audio(1, "jpn", isDefault = true), audio(2, "eng"), sub(3, "eng", forced = true))
		Film(tracks, serverAudioLanguage = "eng").play().entry.shownSubtitleStreamIndex shouldBe 3
		Film(tracks, serverAudioLanguage = "jpn").play().entry.shownSubtitleStreamIndex shouldBe NONE
	}

	test("a converted film is left alone, and the server is not asked to burn anything in") {
		for (conversion in listOf(MediaConversionMethod.Remux, MediaConversionMethod.Transcode)) {
			val film = Film(conversion = conversion).play()
			film.entry.shownSubtitleStreamIndex shouldBe NONE
			film.asked shouldContainExactly listOf(null)
		}
	}

	test("a forced track outside the file is not picked, it would need another stream") {
		Film(tracks = listOf(audio(1, "eng", true), sub(3, "eng", forced = true, external = true))).play()
			.entry.shownSubtitleStreamIndex shouldBe NONE
	}

	test("falling back to a converted stream in the middle of the film drops it") {
		val film = Film().play()
		film.refuseDirectPlay()
		film.entry.automaticSubtitleStreamIndex shouldBe null
		film.entry.shownSubtitleStreamIndex shouldBe NONE
		film.asked shouldContainExactly listOf(null, null)
	}

	test("None while a full track shows leaves the forced one") {
		val film = Film(serverSubtitle = 4).play()
		film.manager.selectSubtitleStream(NONE)
		film.entry.shownSubtitleStreamIndex shouldBe 3
		film.entry.selectedSubtitleStreamIndex shouldBe NONE
		verify { film.backend.selectSubtitleTrack(3) }
	}

	test("None while the forced track shows hides it, however it came to show") {
		val opened = Film().play()
		opened.manager.selectSubtitleStream(NONE)
		opened.entry.shownSubtitleStreamIndex shouldBe NONE
		verify { opened.backend.selectSubtitleTrack(NONE) }

		val turnedOff = Film(serverSubtitle = 4).play()
		repeat(2) { turnedOff.manager.selectSubtitleStream(NONE) }
		turnedOff.entry.shownSubtitleStreamIndex shouldBe NONE

		val picked = Film(serverSubtitle = 4).play()
		picked.manager.selectSubtitleStream(3)
		picked.manager.selectSubtitleStream(NONE)
		picked.entry.shownSubtitleStreamIndex shouldBe NONE

		// And once more changes nothing
		picked.manager.selectSubtitleStream(NONE)
		picked.entry.shownSubtitleStreamIndex shouldBe NONE
	}

	test("another track can be picked over it, and the forced one itself") {
		val film = Film().play()
		film.manager.selectSubtitleStream(4)
		film.entry.shownSubtitleStreamIndex shouldBe 4
		film.entry.automaticSubtitleStreamIndex shouldBe null
		film.manager.selectSubtitleStream(3)
		film.entry.selectedSubtitleStreamIndex shouldBe 3
	}

	test("another sound picks again") {
		val film = Film().play()
		film.manager.selectAudioStream(2)
		film.entry.shownSubtitleStreamIndex shouldBe NONE
		verify { film.backend.selectSubtitleTrack(NONE) }
		film.manager.selectAudioStream(1)
		film.entry.shownSubtitleStreamIndex shouldBe 3
	}

	test("another sound does not bring back what was hidden, nor replace a picked track") {
		val hidden = Film().play()
		hidden.manager.selectSubtitleStream(NONE)
		hidden.manager.selectAudioStream(2)
		hidden.manager.selectAudioStream(1)
		hidden.entry.shownSubtitleStreamIndex shouldBe NONE

		val picked = Film().play()
		picked.manager.selectSubtitleStream(4)
		picked.manager.selectAudioStream(2)
		picked.entry.shownSubtitleStreamIndex shouldBe 4
	}

	test("the next episode shows its forced track again") {
		val film = Film().play()
		film.manager.selectSubtitleStream(NONE)
		film.queue.next(usePlaybackOrder = true, useRepeatMode = false)
		verify(timeout = 5_000) { film.backend.playItem(film.entries[1], any()) }
		film.entries[1].shownSubtitleStreamIndex shouldBe 3
	}

	test("a player that cannot show it goes on without, on the same stream") {
		val film = Film(serverSubtitle = 4).play()
		every { film.backend.selectSubtitleTrack(3) } returns false
		film.manager.selectSubtitleStream(NONE)
		film.entry.shownSubtitleStreamIndex shouldBe NONE
		film.asked.size shouldBe 1
	}
})
