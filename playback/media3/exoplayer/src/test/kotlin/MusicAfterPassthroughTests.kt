package org.jellyfin.playback.media3.exoplayer

import androidx.media3.common.AudioAttributes
import androidx.media3.common.Format
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper.run
import androidx.test.core.app.ApplicationProvider
import org.jellyfin.playback.core.backend.PlayerBackendEventListener
import org.jellyfin.playback.core.mediastream.MediaConversionMethod
import org.jellyfin.playback.core.mediastream.MediaStreamContainer
import org.jellyfin.playback.core.mediastream.PlayableMediaStream
import org.jellyfin.playback.core.mediastream.mediaStream
import org.jellyfin.playback.core.mediastream.mediatype.MediaType
import org.jellyfin.playback.core.mediastream.mediatype.mediaType
import org.jellyfin.playback.core.model.PlayState
import org.jellyfin.playback.core.queue.QueueEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Behaves like media3's DefaultAudioSink on the SK4 Pro after the remote's Mute during a DTS-HD
 * passthrough episode (task 211): it keeps the last stream's configuration through a reset, and new
 * audio attributes then try that stream's output again, which the output no longer takes.
 */
private class GoneOutputSink(sink: AudioSink) : ForwardingAudioSink(sink) {
	/** The stream format the output no longer takes; null while it takes everything. */
	var goneFormat: Format? = null
	var lastFormat: Format? = null
	var attributesRefused = 0
	private var attributes: AudioAttributes? = null

	override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
		lastFormat = audioSinkConfig.format
		super.configure(audioSinkConfig)
	}

	// As DefaultAudioSink: equal attributes return early; new ones are stored first, then the last
	// stream's output is worked out again, which throws for a format the output no longer takes.
	override fun setAudioAttributes(audioAttributes: AudioAttributes) {
		if (audioAttributes == attributes) return
		attributes = audioAttributes
		val format = lastFormat
		if (format != null && format == goneFormat) {
			attributesRefused++
			throw IllegalStateException(AudioSink.ConfigurationException(Exception("Unable to configure passthrough"), format))
		}
		super.setAudioAttributes(audioAttributes)
	}
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MusicAfterPassthroughTests {
	@get:Rule
	val folder = TemporaryFolder()

	// The player builds one sink per audio renderer (MediaCodec, and FFmpeg when the extension is
	// there), so every one is kept and the one the film played through is found by its format.
	private val sinks = mutableListOf<GoneOutputSink>()
	private lateinit var backend: ExoPlayerBackend
	private val playStates = mutableListOf<PlayState>()

	@Before
	fun setUp() {
		backend = ExoPlayerBackend(ApplicationProvider.getApplicationContext(), ExoPlayerOptions()) { sink ->
			GoneOutputSink(sink).also { sinks += it }
		}
		backend.setListener(object : PlayerBackendEventListener() {
			override fun onPlayStateChange(state: PlayState) {
				playStates += state
			}
		})
	}

	private fun entry(name: String, type: MediaType): QueueEntry {
		val file = wav(folder.newFile("$name.wav"))
		return QueueEntry().apply {
			mediaType = type
			mediaStream = PlayableMediaStream(
				identifier = name,
				conversionMethod = MediaConversionMethod.None,
				container = MediaStreamContainer("wav"),
				tracks = emptyList(),
				queueEntry = this,
				url = file.toURI().toString(),
			)
		}
	}

	private fun runUntilLoaded() = runMainLooperUntil {
		!backend.exoPlayer.currentTracks.isEmpty || backend.exoPlayer.playerError != null
	}

	private fun runUntilSinkConfigured() = runMainLooperUntil {
		sinks.any { it.lastFormat != null } || backend.exoPlayer.playerError != null
	}

	private val refused get() = sinks.sumOf { it.attributesRefused }

	@Test
	fun musicStartsAfterAFilmWhoseOutputWentAway() {
		backend.playItem(entry("film", MediaType.Video))
		backend.play()
		runUntilLoaded()
		runUntilSinkConfigured()
		val sink = sinks.firstOrNull { it.lastFormat != null }
		assertNotNull("the film never reached an audio sink, so this test proves nothing (${sinks.size} sinks)", sink)

		backend.stop()
		run(backend.exoPlayer).untilPendingCommandsAreFullyHandled()
		// The remote's Mute went to the soundbar: the film's passthrough output is no longer offered.
		sink!!.goneFormat = sink.lastFormat
		playStates.clear()

		backend.playItem(entry("song", MediaType.Audio))
		backend.play()
		runUntilLoaded()
		run(backend.exoPlayer).untilPendingCommandsAreFullyHandled()

		assertEquals(null, backend.exoPlayer.playerError)
		assertFalse("play states: $playStates", PlayState.ERROR in playStates)
		assertEquals("music attributes reached the film's sink and were refused once (${sinks.size} sinks)", 1, refused)
		assertEquals("song", (backend.exoPlayer.currentMediaItem?.localConfiguration?.tag as QueueEntry).mediaStream?.identifier)
	}

	@Test
	fun musicAfterAFilmWithTheOutputStillThereNeedsNoHelp() {
		backend.playItem(entry("film", MediaType.Video))
		backend.play()
		runUntilLoaded()
		runUntilSinkConfigured()
		backend.stop()
		run(backend.exoPlayer).untilPendingCommandsAreFullyHandled()

		backend.playItem(entry("song", MediaType.Audio))
		backend.play()
		runUntilLoaded()

		assertEquals(0, refused)
		assertEquals(null, backend.exoPlayer.playerError)
	}

	/** A second of 16-bit mono silence at 8 kHz. */
	private fun wav(file: File): File {
		val sampleRate = 8000
		val data = ByteArray(sampleRate * 2)
		val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
			put("RIFF".toByteArray()); putInt(36 + data.size); put("WAVE".toByteArray())
			put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
			putInt(sampleRate); putInt(sampleRate * 2); putShort(2); putShort(16)
			put("data".toByteArray()); putInt(data.size)
		}
		file.writeBytes(header.array() + data)
		return file
	}
}
