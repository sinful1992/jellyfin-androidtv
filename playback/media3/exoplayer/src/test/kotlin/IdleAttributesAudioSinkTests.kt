package org.jellyfin.playback.media3.exoplayer

import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.verify

private val music = AudioAttributes.Builder().setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
private val dtsHd = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_DTS_HD).setChannelCount(6).setSampleRate(48000).build()

private fun refused() = IllegalStateException(AudioSink.ConfigurationException(Exception("Unable to configure passthrough"), dtsHd))

/** Task 211: music after a DTS-HD passthrough film on the SK4 Pro, muted on the soundbar. */
class IdleAttributesAudioSinkTests : FunSpec({
	mockkStatic(Log::class)
	every { Log.w(any<String>(), any<String>(), any()) } returns 0

	fun inner(): AudioSink = mockk(relaxed = true)
	val config = mockk<AudioSink.AudioSinkConfig>(relaxed = true)

	test("attributes pass through to the sink") {
		val sink = inner()
		IdleAttributesAudioSink(sink).setAudioAttributes(music)
		verify { sink.setAudioAttributes(music) }
	}

	test("a refused output after a reset is dropped: nothing is configured, the next stream configures afresh") {
		val sink = inner()
		every { sink.setAudioAttributes(any()) } throws refused()
		val guard = IdleAttributesAudioSink(sink)
		guard.configure(config)
		guard.reset()

		guard.setAudioAttributes(music)

		verify { sink.reset() }
	}

	test("a refused output before any stream is dropped too") {
		val sink = inner()
		every { sink.setAudioAttributes(any()) } throws refused()
		IdleAttributesAudioSink(sink).setAudioAttributes(music)
	}

	test("a refused output while a stream is configured is still thrown") {
		val sink = inner()
		val error = refused()
		every { sink.setAudioAttributes(any()) } throws error
		val guard = IdleAttributesAudioSink(sink)
		guard.configure(config)

		shouldThrow<IllegalStateException> { guard.setAudioAttributes(music) } shouldBeSameInstanceAs error
	}

	test("configured again after the reset, a refusal is thrown again") {
		val sink = inner()
		every { sink.setAudioAttributes(any()) } throws refused()
		val guard = IdleAttributesAudioSink(sink)
		guard.configure(config)
		guard.reset()
		guard.configure(config)

		shouldThrow<IllegalStateException> { guard.setAudioAttributes(music) }
	}

	test("any other failure is thrown even while idle") {
		val sink = inner()
		every { sink.setAudioAttributes(any()) } throws IllegalStateException("something else")
		shouldThrow<IllegalStateException> { IdleAttributesAudioSink(sink).setAudioAttributes(music) }.message shouldBe "something else"
	}

	test("a configure that fails leaves the sink counted as configured, so a refusal is not hidden") {
		val sink = inner()
		every { sink.configure(any()) } throws AudioSink.ConfigurationException(Exception("no"), dtsHd)
		every { sink.setAudioAttributes(any()) } throws refused()
		val guard = IdleAttributesAudioSink(sink)

		shouldThrow<AudioSink.ConfigurationException> { guard.configure(config) }
		shouldThrow<IllegalStateException> { guard.setAudioAttributes(music) }
	}

	test("reset, configure and the rest still reach the sink") {
		val sink = inner()
		every { sink.reset() } just runs
		val guard = IdleAttributesAudioSink(sink)
		guard.configure(config)
		guard.play()
		guard.reset()
		verify { sink.configure(config); sink.play(); sink.reset() }
	}

	test("the other calls that rework the output are covered the same way: dropped while idle, thrown while configured") {
		val calls: List<Pair<String, (AudioSink) -> Unit>> = listOf(
			"session" to { it.setAudioSessionId(7) },
			"virtual device" to { it.setVirtualDeviceId(3) },
			"tunneling on" to { it.enableTunnelingV21() },
			"tunneling off" to { it.disableTunneling() },
			"output provider" to { it.setAudioOutputProvider(mockk(relaxed = true)) },
		)
		for ((name, call) in calls) {
			val sink = inner()
			every { sink.setAudioSessionId(any()) } throws refused()
			every { sink.setVirtualDeviceId(any()) } throws refused()
			every { sink.enableTunnelingV21() } throws refused()
			every { sink.disableTunneling() } throws refused()
			every { sink.setAudioOutputProvider(any()) } throws refused()
			val guard = IdleAttributesAudioSink(sink)

			call(guard)
			guard.configure(config)
			shouldThrow<IllegalStateException> { call(guard) }
			guard.reset()
			call(guard)
			println("covered: $name")
		}
	}
})
