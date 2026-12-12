package org.jellyfin.androidtv.ui.itemdetail

import org.jellyfin.androidtv.R
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.VideoRangeType

/** One tag about a file. [muted] marks what the file offers (subtitles) rather than what it is. */
data class FormatTag(val text: String, val muted: Boolean = false)

/**
 * What a details page shows for [mediaSource]: every format for a show, the same tags as its season
 * page, so no show is left without tags. Anything else (a film) names only its premium formats.
 */
fun detailsFormats(type: BaseItemKind, mediaSource: MediaSourceInfo?, label: (Int) -> String): List<FormatTag> = when (type) {
	BaseItemKind.SERIES, BaseItemKind.EPISODE -> allFormats(mediaSource, label)
	else -> detailsPremiumFormats(mediaSource, label).map(::FormatTag)
}

/**
 * Every format of one version of a title, in the order the info row shows them: subtitles,
 * resolution, 3D, HDR kinds, audio codec and channels. SDR and stereo are left out: they are what
 * a file is unless it says otherwise.
 */
fun allFormats(mediaSource: MediaSourceInfo?, label: (Int) -> String): List<FormatTag> {
	val streams = mediaSource?.mediaStreams ?: return emptyList()
	val video = streams.firstOrNull { it.type == MediaStreamType.VIDEO }
	val audio = streams.defaultAudio(mediaSource.defaultAudioStreamIndex)
	val subtitles = streams.filter { it.type == MediaStreamType.SUBTITLE }

	return buildList {
		if (subtitles.any { it.isHearingImpaired }) add(FormatTag(label(R.string.indicator_subtitles_hearing_impaired), muted = true))
		if (subtitles.any { !it.isHearingImpaired }) add(FormatTag(label(R.string.indicator_subtitles), muted = true))

		video?.let { resolutionName(it, label) }?.let { add(FormatTag(it)) }
		if (mediaSource.video3dFormat != null) add(FormatTag(label(R.string.lbl_3d)))
		rangeNames(video?.videoRangeType).forEach { add(FormatTag(label(it))) }

		audio?.let { audioName(it, label) }?.takeIf { it.isNotBlank() }?.let { add(FormatTag(it)) }
		audio?.channelLayout?.uppercase()?.takeIf { it.isNotBlank() && it != STEREO }?.let { add(FormatTag(it)) }
	}
}

private const val STEREO = "STEREO"

private fun resolutionName(video: MediaStream, label: (Int) -> String): String? {
	// By the long and short side, as in resolutionTag: a portrait clip is judged as if it lay down.
	val width = video.width ?: return null
	val height = video.height ?: return null
	val long = maxOf(width, height)
	val short = minOf(width, height)
	val suffix = if (video.isInterlaced) "i" else "p"
	return resolutionTag(video) ?: when {
		long >= 2500 || short >= 1400 -> "1440$suffix"
		long >= 1800 || short >= 1000 -> "1080$suffix"
		long >= 1200 || short >= 700 -> "720$suffix"
		long >= 600 || short >= 400 -> "480$suffix"
		else -> label(R.string.lbl_sd)
	}
}

/** Dolby Vision is named together with the base layer it falls back to. */
private fun rangeNames(range: VideoRangeType?): List<Int> = when (range) {
	VideoRangeType.HDR10 -> listOf(R.string.hdr10)
	VideoRangeType.HDR10_PLUS -> listOf(R.string.hdr10_plus)
	VideoRangeType.HLG -> listOf(R.string.hlg)
	VideoRangeType.DOVI, VideoRangeType.DOVI_INVALID -> listOf(R.string.dolby_vision)
	VideoRangeType.DOVI_WITH_HDR10 -> listOf(R.string.dolby_vision, R.string.hdr10)
	VideoRangeType.DOVI_WITH_HLG -> listOf(R.string.dolby_vision, R.string.hlg)
	VideoRangeType.DOVI_WITH_SDR -> listOf(R.string.dolby_vision, R.string.sdr)
	VideoRangeType.DOVI_WITH_HDR10_PLUS -> listOf(R.string.dolby_vision, R.string.hdr10_plus)
	VideoRangeType.DOVI_WITH_EL -> listOf(R.string.dolby_vision_with_el)
	VideoRangeType.DOVI_WITH_ELHDR10_PLUS -> listOf(R.string.dolby_vision_with_el, R.string.hdr10_plus)
	else -> emptyList()
}

private fun audioName(audio: MediaStream, label: (Int) -> String): String? {
	val profile = audio.profile.orEmpty()
	val codec = audio.codec?.uppercase()
	return when {
		profile.contains("Dolby Atmos", ignoreCase = true) -> when (codec) {
			"EAC3" -> label(R.string.eac3_atmos)
			"TRUEHD" -> label(R.string.truehd_atmos)
			else -> label(R.string.dolby_atmos)
		}
		profile.contains("DTS:X", ignoreCase = true) -> label(R.string.dts_x)
		profile.contains("DTS:HD", ignoreCase = true) || profile.contains("DTS-HD", ignoreCase = true) -> label(R.string.dts_hd)
		else -> when (codec) {
			"DCA" -> label(R.string.dca)
			"AC3" -> label(R.string.ac3)
			"EAC3" -> label(R.string.eac3)
			"TRUEHD" -> label(R.string.truehd)
			else -> codec
		}
	}
}

/**
 * The premium formats of one version of a title, for the details page's meta line: 4K or 8K, the
 * HDR kind (Dolby Vision before HDR10, one tag only) and lossless or object audio (TrueHD, Atmos,
 * DTS-HD, DTS:X). Ordinary formats (1080p, SDR, AAC, AC3, EAC3, stereo, subtitles) are left out:
 * the line names only what makes this file worth noticing.
 *
 * [label] turns a string resource into its text, so this stays a plain function to test.
 */
fun detailsPremiumFormats(mediaSource: MediaSourceInfo?, label: (Int) -> String): List<String> {
	val streams = mediaSource?.mediaStreams ?: return emptyList()
	val video = streams.firstOrNull { it.type == MediaStreamType.VIDEO }
	val audio = streams.defaultAudio(mediaSource.defaultAudioStreamIndex)

	return listOfNotNull(
		video?.let(::resolutionTag),
		video?.let { rangeTag(it.videoRangeType) }?.let(label),
		audio?.let { audioTag(it) }?.let(label),
	)
}

private fun List<MediaStream>.defaultAudio(defaultIndex: Int?): MediaStream? {
	if (defaultIndex != null) {
		firstOrNull { it.index == defaultIndex && it.type == MediaStreamType.AUDIO }?.let { return it }
	}
	return firstOrNull { it.type == MediaStreamType.AUDIO }
}

private fun resolutionTag(video: MediaStream): String? {
	// By the long and short side, so a portrait phone clip is judged the same as landscape:
	// 2160x3840 is 4K, 1440x2560 is not.
	val width = video.width ?: 0
	val height = video.height ?: 0
	val long = maxOf(width, height)
	val short = minOf(width, height)
	return when {
		long >= 7600 || short >= 4300 -> "8K"
		long >= 3800 || short >= 2000 -> "4K"
		else -> null
	}
}

private fun rangeTag(range: VideoRangeType): Int? = when (range) {
	VideoRangeType.DOVI_WITH_EL,
	VideoRangeType.DOVI_WITH_ELHDR10_PLUS -> R.string.dolby_vision_with_el
	VideoRangeType.DOVI,
	VideoRangeType.DOVI_WITH_HDR10,
	VideoRangeType.DOVI_WITH_HLG,
	VideoRangeType.DOVI_WITH_SDR,
	VideoRangeType.DOVI_WITH_HDR10_PLUS,
	VideoRangeType.DOVI_INVALID -> R.string.dolby_vision
	VideoRangeType.HDR10_PLUS -> R.string.hdr10_plus
	VideoRangeType.HDR10 -> R.string.hdr10
	VideoRangeType.HLG -> R.string.hlg
	else -> null
}

private fun audioTag(audio: MediaStream): Int? {
	val profile = audio.profile.orEmpty()
	val codec = audio.codec?.uppercase()
	return when {
		profile.contains("Dolby Atmos", ignoreCase = true) -> when (codec) {
			"TRUEHD" -> R.string.truehd_atmos
			"EAC3" -> R.string.eac3_atmos
			else -> R.string.dolby_atmos
		}
		profile.contains("DTS:X", ignoreCase = true) -> R.string.dts_x
		// Lossless DTS-HD Master Audio only; DTS-HD High Resolution is lossy and stays out.
		profile.contains("DTS-HD MA", ignoreCase = true) || profile.contains("DTS:HD MA", ignoreCase = true) -> R.string.dts_hd
		codec == "TRUEHD" -> R.string.truehd
		else -> null
	}
}
