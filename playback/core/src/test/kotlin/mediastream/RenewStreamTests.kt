package org.jellyfin.playback.core.mediastream

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.jellyfin.playback.core.NoOpPlayerVolumeState
import org.jellyfin.playback.core.PlaybackManager
import org.jellyfin.playback.core.PlaybackManagerOptions
import org.jellyfin.playback.core.backend.PlayerBackend
import org.jellyfin.playback.core.backend.PlayerBackendEventListener
import org.jellyfin.playback.core.model.PlayState
import org.jellyfin.playback.core.model.PositionInfo
import org.jellyfin.playback.core.queue.QueueEntry
import org.jellyfin.playback.core.queue.QueueService
import org.jellyfin.playback.core.queue.supplier.QueueSupplier
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private class Converted {
	val requests = AtomicInteger()
	@Volatile var answer: CompletableDeferred<Unit>? = null
	@Volatile var refuse = false
	val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
	@Volatile var releaseFails = false
	@Volatile var released: CompletableDeferred<Unit>? = null
	private var listener: PlayerBackendEventListener? = null
	val backend = mockk<PlayerBackend>(relaxed = true) {
		every { setListener(any()) } answers { listener = firstArg() }
		every { getPositionInfo() } returns PositionInfo(42.minutes, 42.minutes, 90.minutes)
	}
	private val resolver = object : MediaStreamResolver {
		override suspend fun release(stream: PlayableMediaStream) {
			calls += "release ${stream.identifier}"
			released?.await()
			if (releaseFails) error("no network")
		}

		override suspend fun getStream(queueEntry: QueueEntry): PlayableMediaStream? {
			val number = requests.incrementAndGet()
			calls += "ask $number"
			answer?.await()
			if (refuse) return null
			return PlayableMediaStream("session-$number", MediaConversionMethod.Transcode, MediaStreamContainer("ts"), emptyList(), queueEntry, "http://server/$number")
		}
	}
	val entry = QueueEntry()
	val queue = QueueService()
	val manager = PlaybackManager(
		backend = backend,
		services = mutableListOf(queue, MediaStreamService(listOf(resolver), Duration.ZERO)),
		options = PlaybackManagerOptions(NoOpPlayerVolumeState(), { 10.seconds }, { 10.seconds }),
	)

	suspend fun play() = apply {
		queue.addSupplier(object : QueueSupplier {
			override val size = 1
			override suspend fun getItem(index: Int) = entry.takeIf { index == 0 }
		})
		verify(timeout = 5_000) { backend.playItem(entry, any()) }
	}

	/** What the backend says when play is pressed on [stream] after it failed. */
	fun pressPlay(stream: PlayableMediaStream = requireNotNull(entry.mediaStream)) {
		requireNotNull(listener).onPlayStateChange(PlayState.ERROR)
		requireNotNull(listener).onMediaStreamExpired(stream)
	}

	suspend fun waitFor(what: () -> Boolean) = withTimeout(5.seconds) { while (!what()) delay(5) }
}

/** Task 293: Play after a failed conversion asked for the same session, which the server never answers. */
@OptIn(ExperimentalCoroutinesApi::class)
class RenewStreamTests : FunSpec({
	beforeTest { Dispatchers.setMain(UnconfinedTestDispatcher()) }
	afterTest { Dispatchers.resetMain() }

	test("Play on a failed conversion gets a new session, at the same place") {
		val film = Converted().play()
		val failed = film.entry.mediaStream
		film.pressPlay()
		film.waitFor { film.entry.mediaStream !== failed }
		film.entry.mediaStream?.identifier shouldNotBe failed?.identifier
		verify(timeout = 5_000) { film.backend.seekTo(42.minutes) }
		verify(exactly = 0) { film.backend.pause() }
	}

	test("Play pressed again while the server is asked makes no second session") {
		val film = Converted().play()
		film.answer = CompletableDeferred()
		repeat(3) { film.pressPlay() }
		film.waitFor { film.requests.get() == 2 }
		delay(100)
		film.requests.get() shouldBe 2
		film.answer?.complete(Unit)
		film.waitFor { film.entry.mediaStream?.identifier == "session-2" }
	}

	test("one that keeps failing is asked for once each time the backend says so") {
		val film = Converted().play()
		for (press in 1..3) {
			film.pressPlay()
			film.waitFor { film.entry.mediaStream?.identifier == "session-${press + 1}" }
			delay(50)
			film.requests.get() shouldBe press + 1
		}
	}

	test("a server that refuses leaves Play working for the next press") {
		val film = Converted().play()
		film.refuse = true
		film.pressPlay()
		film.waitFor { film.requests.get() == 2 }
		delay(100)
		film.refuse = false
		film.pressPlay()
		film.waitFor { film.entry.mediaStream?.identifier == "session-3" }
	}

	test("the failed session ends before a new one is asked for, also when ending it fails") {
		for (fails in listOf(false, true)) {
			val film = Converted().play()
			film.releaseFails = fails
			film.pressPlay()
			film.waitFor { film.entry.mediaStream?.identifier == "session-2" }
			film.calls.toList() shouldBe listOf("ask 1", "release session-1", "ask 2")
		}
	}

	test("a film left while its failed session ends is not asked for, nor is the next one again") {
		val film = Converted().play()
		film.released = CompletableDeferred()
		film.pressPlay()
		film.waitFor { film.calls.size == 2 }
		// What the queue holds now is no longer the stream that failed
		film.entry.mediaStream = PlayableMediaStream("next", MediaConversionMethod.Transcode, MediaStreamContainer("ts"), emptyList(), film.entry, "http://server/next")
		film.released?.complete(Unit)
		delay(200)
		film.requests.get() shouldBe 1
		film.entry.mediaStream?.identifier shouldBe "next"
	}

	test("a stream that is no longer the current one is not renewed") {
		val film = Converted().play()
		val old = requireNotNull(film.entry.mediaStream)
		film.pressPlay()
		film.waitFor { film.entry.mediaStream !== old }
		film.pressPlay(old)
		delay(100)
		film.requests.get() shouldBe 2
	}
})
