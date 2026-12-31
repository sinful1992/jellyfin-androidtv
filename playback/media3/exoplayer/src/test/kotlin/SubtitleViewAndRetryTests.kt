package org.jellyfin.playback.media3.exoplayer

import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import androidx.media3.common.Player
import androidx.media3.common.text.Cue
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import androidx.test.core.app.ApplicationProvider
import org.jellyfin.playback.core.backend.PlayerBackendEventListener
import org.jellyfin.playback.core.mediastream.MediaConversionMethod
import org.jellyfin.playback.core.mediastream.MediaStreamContainer
import org.jellyfin.playback.core.mediastream.PlayableMediaStream
import org.jellyfin.playback.core.mediastream.mediaStream
import org.jellyfin.playback.core.model.SubtitleAppearance
import org.jellyfin.playback.core.queue.QueueEntry
import org.jellyfin.playback.core.ui.PlayerSubtitleView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** Task 293: the subtitle settings reach the view that draws, and Play after a failure asks anew. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SubtitleViewAndRetryTests {
	private lateinit var backend: ExoPlayerBackend
	private val expired = mutableListOf<PlayableMediaStream>()

	@Before
	fun setUp() {
		backend = ExoPlayerBackend(ApplicationProvider.getApplicationContext(), ExoPlayerOptions())
		backend.setListener(object : PlayerBackendEventListener() {
			override fun onMediaStreamExpired(mediaStream: PlayableMediaStream) {
				expired += mediaStream
			}
		})
	}

	private fun attached(appearance: SubtitleAppearance?): SubtitleView {
		val host = PlayerSubtitleView(ApplicationProvider.getApplicationContext())
		host.appearance = appearance
		backend.setSubtitleView(host)
		return host.getChildAt(0) as SubtitleView
	}

	private inline fun <reified T> View.read(name: String): T =
		SubtitleView::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this) as T

	private val look = SubtitleAppearance(Color.YELLOW, Color.BLUE, Color.RED, 700, 0.08f, 0.2f)

	@Test
	fun theSettingsReachTheView() {
		val view = attached(look)
		val style = view.read<CaptionStyleCompat>("style")
		assertEquals(Color.YELLOW, style.foregroundColor)
		assertEquals(Color.BLUE, style.backgroundColor)
		assertEquals(Color.RED, style.edgeColor)
		assertEquals(CaptionStyleCompat.EDGE_TYPE_OUTLINE, style.edgeType)
		// Robolectric has no fonts, so the weight itself is only seen on a TV
		assertNotSame(CaptionStyleCompat.DEFAULT.typeface, style.typeface)
		assertEquals(0.2f, view.read<Float>("bottomPaddingFraction"))
		assertEquals(0.08f, view.read<Float>("defaultTextSize"))
		// A part of the height, so a box that reports a low density does not get small text
		assertEquals(Cue.TEXT_SIZE_TYPE_FRACTIONAL, view.read<Int>("defaultTextSizeType"))
	}

	@Test
	fun aTransparentOutlineIsNone() =
		assertEquals(CaptionStyleCompat.EDGE_TYPE_NONE, attached(look.copy(outlineColor = 0x00FFFFFF)).read<CaptionStyleCompat>("style").edgeType)

	@Test
	fun aNewPlayerPageTakesTheChangedSettings() {
		val first = attached(look)
		backend.setSubtitleView(null)
		assertEquals(null, first.parent as ViewGroup?)
		assertEquals(Color.GREEN, attached(look.copy(textColor = Color.GREEN)).read<CaptionStyleCompat>("style").foregroundColor)
	}

	@Test
	fun withoutSettingsTheViewIsLeftAlone() =
		assertSame(CaptionStyleCompat.DEFAULT, attached(null).read<CaptionStyleCompat>("style"))

	private fun failed(conversion: MediaConversionMethod): PlayableMediaStream {
		val stream = QueueEntry().run {
			PlayableMediaStream("x", conversion, MediaStreamContainer("ts"), emptyList(), this, "file:///nowhere/$conversion.ts").also { mediaStream = it }
		}
		backend.playItem(stream.queueEntry)
		// The player's own thread waits on Robolectric's clock, which only this moves
		repeat(500) {
			if (backend.exoPlayer.playerError != null) return@repeat
			ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
			Thread.sleep(10)
		}
		assertNotNull(backend.exoPlayer.playerError)
		assertEquals(Player.STATE_IDLE, backend.exoPlayer.playbackState)
		return stream
	}

	@Test
	fun playAfterAFailedConversionAsksForANewStream() {
		for (conversion in listOf(MediaConversionMethod.Transcode, MediaConversionMethod.Remux)) {
			expired.clear()
			val stream = failed(conversion)
			assertEquals(emptyList<PlayableMediaStream>(), expired)
			backend.play()
			assertEquals(listOf(stream), expired)
			assertEquals(Player.STATE_IDLE, backend.exoPlayer.playbackState)
		}
	}

	@Test
	fun playAfterAFailedDirectPlayPreparesTheFileAgain() {
		failed(MediaConversionMethod.None)
		backend.play()
		assertEquals(emptyList<PlayableMediaStream>(), expired)
		assertEquals(Player.STATE_BUFFERING, backend.exoPlayer.playbackState)
	}

	@Test
	fun playWithNothingLoadedAsksForNothing() {
		backend.play()
		assertEquals(emptyList<PlayableMediaStream>(), expired)
	}

	@Test
	fun aSoundWithoutALanguagePrefersNone() {
		for ((language, preferred) in listOf("" to emptyList(), "eng" to listOf("en"), null to emptyList())) {
			val stream = QueueEntry().run {
				PlayableMediaStream(
					"x", MediaConversionMethod.None, MediaStreamContainer("mkv"), emptyList(), this, "file:///nowhere",
					defaultAudioLanguage = language,
				).also { mediaStream = it }
			}
			backend.playItem(stream.queueEntry)
			assertEquals(preferred, backend.exoPlayer.trackSelectionParameters.preferredAudioLanguages.toList())
		}
	}
}
