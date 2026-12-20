package org.jellyfin.playback.media3.exoplayer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.MappingTrackSelector.MappedTrackInfo
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The server copies a Dolby Vision profile 8.1 film into HLS and converts only the sound (Kung Fu Panda 2,
 * 15 Dec). Its master playlist then holds the copied stream, labelled Dolby Vision, and an H.264 SDR entry at
 * the same bandwidth. Picking the H.264 entry makes the server re-encode the whole film. These tests run
 * media3's own video pick on that playlist for three kinds of TV.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DolbyVisionVariantPickTests {
	// Kung Fu Panda 2 from the live server, exact lines (task272/dv-server.md): what p5 and p6 write for a TV that
	// sends the exact range type DOVI, and what p6 writes for an HDR10-only TV (no Dolby Vision label).
	private val labelled = playlistOf(
		"""BANDWIDTH=21854897,AVERAGE-BANDWIDTH=21854897,VIDEO-RANGE=PQ,CODECS="hvc1.2.4.L153.B0,ac-3",SUPPLEMENTAL-CODECS="dvh1.08.06/db1p",RESOLUTION=3840x1632,FRAME-RATE=23.976""",
	)
	private val unlabelled = playlistOf(
		"""BANDWIDTH=21854897,AVERAGE-BANDWIDTH=21854897,VIDEO-RANGE=PQ,CODECS="hvc1.2.4.L153.B0,ac-3",RESOLUTION=3840x1632,FRAME-RATE=23.976""",
	)

	private fun playlistOf(copied: String) = listOf(
		"#EXTM3U",
		"#EXT-X-STREAM-INF:$copied",
		"main.m3u8?VideoCodec=hevc",
		"""#EXT-X-STREAM-INF:BANDWIDTH=21854897,AVERAGE-BANDWIDTH=21854897,VIDEO-RANGE=SDR,CODECS="avc1.640029,ac-3",RESOLUTION=3840x1632,FRAME-RATE=23.976""",
		"main.m3u8?VideoCodec=h264",
	).joinToString("\n")

	private class OpenSelector : DefaultTrackSelector(ApplicationProvider.getApplicationContext<android.content.Context>()) {
		fun pickVideo(group: TrackGroup, supports: IntArray, params: Parameters): IntArray {
			val info = mockk<MappedTrackInfo> {
				every { rendererCount } returns 1
				every { getRendererType(0) } returns C.TRACK_TYPE_VIDEO
				every { getTrackGroups(0) } returns TrackGroupArray(group)
			}
			val picked = selectVideoTrack(
				info,
				arrayOf(arrayOf(supports)),
				intArrayOf(RendererCapabilities.ADAPTIVE_NOT_SEAMLESS),
				params,
				null,
			)
			return requireNotNull(picked).first.tracks
		}
	}

	/** The video formats of the playlist's entries, as HlsMediaPeriod derives them. */
	private fun variantGroup(playlist: String = labelled): TrackGroup {
		val parsed = HlsPlaylistParser().parse(
			Uri.parse("http://server/videos/1/master.m3u8"),
			playlist.byteInputStream(),
		) as HlsMultivariantPlaylist
		val formats = parsed.variants.map { variant ->
			val v = variant.format
			val codecs = Util.getCodecsOfType(v.codecs, C.TRACK_TYPE_VIDEO)
			Format.Builder()
				.setId(v.id)
				.setContainerMimeType(v.containerMimeType)
				.setSampleMimeType(MimeTypes.getMediaMimeType(codecs))
				.setCodecs(codecs)
				.setAverageBitrate(v.averageBitrate)
				.setPeakBitrate(v.peakBitrate)
				.setWidth(v.width)
				.setHeight(v.height)
				.setFrameRate(v.frameRate)
				.setColorInfo(v.colorInfo)
				.build()
		}
		return TrackGroup(*formats.toTypedArray())
	}

	private fun support(format: Int, decoder: Int) = RendererCapabilities.create(
		format,
		RendererCapabilities.ADAPTIVE_SEAMLESS,
		RendererCapabilities.TUNNELING_NOT_SUPPORTED,
		RendererCapabilities.HARDWARE_ACCELERATION_SUPPORTED,
		decoder,
	)

	private val primary = support(C.FORMAT_HANDLED, RendererCapabilities.DECODER_SUPPORT_PRIMARY)
	private val fallback = support(C.FORMAT_HANDLED, RendererCapabilities.DECODER_SUPPORT_FALLBACK_MIMETYPE)
	private val tooBig = support(C.FORMAT_EXCEEDS_CAPABILITIES, RendererCapabilities.DECODER_SUPPORT_PRIMARY)

	private val ours = DefaultTrackSelector.Parameters.Builder(ApplicationProvider.getApplicationContext())
		.applyPlayerDefaults()
		.build()
	private val stock = DefaultTrackSelector.Parameters.Builder(ApplicationProvider.getApplicationContext()).build()

	private val doviEntry = 0
	private val h264Entry = 1

	@Test
	fun `the playlist parses the copied entry as Dolby Vision`() {
		val group = variantGroup()
		assertEquals(MimeTypes.VIDEO_DOLBY_VISION, group.getFormat(doviEntry).sampleMimeType)
		assertEquals("dvh1.08.06", group.getFormat(doviEntry).codecs)
		assertEquals(1632, group.getFormat(doviEntry).height)
		assertEquals(MimeTypes.VIDEO_H264, group.getFormat(h264Entry).sampleMimeType)
	}

	@Test
	fun `our settings put Dolby Vision first`() {
		assertEquals(listOf(MimeTypes.VIDEO_DOLBY_VISION), ours.preferredVideoMimeTypes)
	}

	@Test
	fun `a TV with a Dolby Vision decoder picks the copied entry`() {
		// The Living Room Bravia: OMX.dolby.vision.dvhe.dtr is a primary decoder for video/dolby-vision.
		val picked = OpenSelector().pickVideo(variantGroup(), intArrayOf(primary, primary), ours)
		assertEquals(listOf(doviEntry), picked.toList())
	}

	@Test
	fun `a TV that reaches Dolby Vision only through HEVC picks the copied entry`() {
		val picked = OpenSelector().pickVideo(variantGroup(), intArrayOf(fallback, primary), ours)
		assertEquals(listOf(doviEntry), picked.toList())
	}

	@Test
	fun `a TV whose decoder refuses the copied entry falls back to H264`() {
		val picked = OpenSelector().pickVideo(variantGroup(), intArrayOf(tooBig, primary), ours)
		assertEquals(listOf(h264Entry), picked.toList())
	}

	@Test
	fun `stock settings on a Dolby Vision TV`() {
		val picked = OpenSelector().pickVideo(variantGroup(), intArrayOf(primary, primary), stock)
		assertEquals(listOf(doviEntry), picked.toList())
	}

	@Test
	fun `stock settings on a TV that reaches Dolby Vision only through HEVC`() {
		val picked = OpenSelector().pickVideo(variantGroup(), intArrayOf(fallback, primary), stock)
		assertEquals(listOf(doviEntry), picked.toList())
	}

	@Test
	fun `without the label an HDR10 TV picks the copied HEVC entry`() {
		// p6 for an HDR10-only TV, and every server for hero.91 and older.
		val group = variantGroup(unlabelled)
		assertEquals(MimeTypes.VIDEO_H265, group.getFormat(doviEntry).sampleMimeType)
		val picked = OpenSelector().pickVideo(group, intArrayOf(primary, primary), ours)
		assertEquals(listOf(doviEntry), picked.toList())
	}
}
