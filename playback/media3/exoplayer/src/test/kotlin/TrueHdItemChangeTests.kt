package org.jellyfin.playback.media3.exoplayer

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil
import androidx.test.core.app.ApplicationProvider
import org.jellyfin.playback.core.backend.PlayerBackendEventListener
import org.jellyfin.playback.core.mediastream.MediaConversionMethod
import org.jellyfin.playback.core.mediastream.MediaStreamContainer
import org.jellyfin.playback.core.mediastream.PlayableMediaStream
import org.jellyfin.playback.core.mediastream.mediaStream
import org.jellyfin.playback.core.queue.QueueEntry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowSystemClock
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.time.Duration

/**
 * What [TrueHdMatAudioSink] gets from the real player when an item ends inside a damaged run and the queue starts the
 * next one (task 283). The sink forgets held units on a new configuration and takes a fixed offset off the logged time;
 * both are right only because the player ends every item on its own ([ExoPlayerBackend] pauses at the end of items).
 *
 * item-ends-held.mka is join-hole-0229 cut one unit before the sync that ends its damaged run, item-with-hole.mka is
 * all of it. Both made with: ffmpeg -f truehd -i in.thd -c copy out.mka
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrueHdItemChangeTests {
	/** Stands in for the audio track: takes everything at once and has played it by the next look. */
	private class PlayedSink(sink: AudioSink) : ForwardingAudioSink(sink) {
		val calls = mutableListOf<String>()
		val offsets = mutableListOf<Long>()
		val items = mutableListOf<ByteArrayOutputStream>()

		@Volatile
		private var playedToUs = AudioSink.CURRENT_POSITION_NOT_SET
		private var ended = false

		override fun supportsFormat(format: Format) = true
		override fun getFormatSupport(format: Format) = AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
		override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) = synchronized(calls) {
			calls += "configure"
			items += ByteArrayOutputStream()
			ended = false
		}

		override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
			val data = ByteArray(buffer.remaining())
			buffer.get(data)
			synchronized(calls) { items.last().write(data) }
			// A little past its end: the player waits for the item's whole length, which is rounded up.
			playedToUs = presentationTimeUs + 60_000
			return true
		}

		override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
			synchronized(calls) { offsets += outputStreamOffsetUs }
		}

		override fun playToEndOfStream() {
			synchronized(calls) { if (!ended) calls += "end" }
			ended = true
		}

		override fun getCurrentPositionUs(sourceEnded: Boolean) = playedToUs
		override fun hasPendingData() = !ended
		override fun isEnded() = ended
		override fun flush() {
			playedToUs = AudioSink.CURRENT_POSITION_NOT_SET
			ended = false
		}

		override fun reset() = flush()
		override fun handleDiscontinuity() = Unit
		override fun play() = Unit
		override fun pause() = Unit
	}

	@get:Rule
	val folder = TemporaryFolder()

	private val context get() = ApplicationProvider.getApplicationContext<Context>()
	private lateinit var backend: ExoPlayerBackend
	private lateinit var inner: PlayedSink
	private val endedStreams = mutableListOf<String>()

	@Before
	fun setUp() {
		backend = ExoPlayerBackend(context, ExoPlayerOptions(), audioSinkWrapper = { sink ->
			inner = PlayedSink(sink)
			TrueHdMatAudioSink(inner, TrueHdMatOutput { true }, silences = TrueHdMatAudioSink.loadSilences(context))
		})
		backend.setListener(object : PlayerBackendEventListener() {
			override fun onMediaStreamEnd(mediaStream: PlayableMediaStream) {
				endedStreams += mediaStream.identifier
			}
		})
	}

	private fun resource(name: String) = checkNotNull(javaClass.getResourceAsStream("/$name")).use { it.readBytes() }

	private fun entry(name: String) = QueueEntry().apply {
		mediaStream = PlayableMediaStream(
			identifier = name,
			conversionMethod = MediaConversionMethod.None,
			container = MediaStreamContainer("mka"),
			tracks = emptyList(),
			queueEntry = this,
			url = folder.newFile("$name.mka").apply { writeBytes(resource("$name.mka")) }.toURI().toString(),
		)
	}

	private fun runUntil(done: () -> Boolean) {
		runMainLooperUntil {
			// The file is read in real time: a clock running far ahead makes the player think it is stuck.
			Thread.sleep(1)
			ShadowSystemClock.advanceBy(Duration.ofMillis(10))
			done() || backend.exoPlayer.playerError != null
		}
		backend.exoPlayer.playerError?.let { throw AssertionError("the player failed", it) }
	}

	/** Both items queued as the app does it: the second one is loaded behind the first and played once that has ended. */
	private fun playBoth() {
		val second = entry("item-with-hole")
		backend.playItem(entry("item-ends-held"))
		backend.prepareItem(second)
		backend.play()
		// Or the player went on by itself, which it must not: the calls then show it.
		runUntil { endedStreams.size == 1 || inner.items.size > 1 }
		backend.playItem(second)
		backend.play()
		runUntil { endedStreams.size == 2 || backend.exoPlayer.playbackState == Player.STATE_ENDED }
	}

	/** What the inner sink should get for [film]: a silent burst first, then the packed units. */
	private fun packed(film: ByteArray) = ByteArray(TrueHdMatPacker.MAT_SIZE) + packAll(TrueHdMatPacker(), film).second

	@Test
	fun `held units of an item that ends in a damaged run are played before the next item starts`() {
		playBoth()

		assertEquals(listOf("item-ends-held", "item-with-hole"), endedStreams)
		assertEquals(listOf("configure", "end", "configure", "end"), inner.calls)
		val film = resource("join-hole-0229.thd")
		val cut = Thd.units(film).elementAt(255).first
		assertArrayEquals(packed(film.copyOf(cut)), inner.items[0].toByteArray())
	}

	@Test
	fun `the time in the join log is the film's own for the second item too`() {
		playBoth()

		assertEquals("every item starts at the same offset: ${inner.offsets}", 1, inner.offsets.distinct().size)
		// Unit 132 of 40 samples at 48 kHz.
		val logged = ShadowLog.getLogsForTag("TrueHdMatAudioSink").mapNotNull { Regex("join at (\\d+) ms").find(it.msg) }
		val ms = logged.single().groupValues[1].toInt()
		assertTrue("$ms ms", ms in 105..115)
	}
}
