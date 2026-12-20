package org.jellyfin.playback.media3.exoplayer

import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector

/**
 * The track selector settings every player starts with.
 *
 * Dolby Vision comes first among video types: when the server copies a Dolby Vision film into HLS, the
 * master playlist holds the copied stream labelled Dolby Vision and an H.264 SDR entry next to it, and
 * the H.264 entry means a full re-encode on the server. A track that only decodes through its HEVC
 * fallback is ranked as HEVC by media3 1.11.1, so this setting only acts where a Dolby Vision decoder
 * is the primary one (androidx/media#3135).
 */
@OptIn(UnstableApi::class)
internal fun DefaultTrackSelector.Parameters.Builder.applyPlayerDefaults(): DefaultTrackSelector.Parameters.Builder = apply {
	setAudioOffloadPreferences(
		TrackSelectionParameters.AudioOffloadPreferences.DEFAULT.buildUpon().apply {
			setAudioOffloadMode(TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
		}.build()
	)
	setAllowInvalidateSelectionsOnRendererCapabilitiesChange(true)
	setPreferredVideoMimeTypes(MimeTypes.VIDEO_DOLBY_VISION)
}
