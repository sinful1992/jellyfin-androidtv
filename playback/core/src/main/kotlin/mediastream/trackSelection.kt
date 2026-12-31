package org.jellyfin.playback.core.mediastream

import org.jellyfin.playback.core.PlaybackManager
import org.jellyfin.playback.core.queue.queue

/**
 * The service resolving media streams for this manager.
 */
val PlaybackManager.mediaStreamService: MediaStreamService
	get() = requireNotNull(getService<MediaStreamService>())

/**
 * The audio and subtitle tracks of the stream currently playing, in the order the media source
 * lists them. Empty when nothing is playing or the stream has not been resolved yet.
 */
val PlaybackManager.currentTracks: Collection<MediaStreamTrack>
	get() = queue.entry.value?.mediaStream?.tracks.orEmpty()

/**
 * Play the current entry with a different audio track, keeping the position and play state.
 * Does nothing when that track is already selected. The track is remembered for the entries that
 * follow, so a choice made on one episode carries to the next.
 *
 * The change is applied in the background: on a stream that already carries every track it takes
 * effect without interrupting playback, and otherwise the stream is resolved again, which on a
 * transcode restarts it server side.
 */
fun PlaybackManager.selectAudioStream(index: Int) {
	val entry = queue.entry.value ?: return
	if (entry.selectedAudioStreamIndex == index) return

	entry.selectedAudioStreamIndex = index
	entry.audioStreamIndexPicked = true
	// Carry what the track is, not its index, to the entries that follow: indices differ between
	// files. A track the stream does not list clears the carry-over rather than leaving a stale one.
	mediaStreamService.carriedTracks(entry).audio = entry.mediaStream?.tracks
		.orEmpty()
		.filterIsInstance<MediaStreamAudioTrack>()
		.firstOrNull { it.index == index }
		?.let(TrackPreference::of)
	mediaStreamService.applyAudioTrackSelection(index)
}

/**
 * Play the current entry with a different subtitle track, keeping the position and play state.
 * Pass [MediaStreamSubtitleTrack.INDEX_NONE] to turn subtitles off. Does nothing when that track
 * is already selected. Like the audio track, the choice - off included - carries to the entries
 * that follow.
 *
 * @see selectAudioStream
 */
fun PlaybackManager.selectSubtitleStream(index: Int) {
	val entry = queue.entry.value ?: return
	val shown = entry.shownSubtitleStreamIndex
	if (entry.selectedSubtitleStreamIndex == index && shown == index) return

	// Off leaves the lines a forced track translates, as it does for the entries that follow. Asked
	// for while only those show, it hides them too.
	entry.automaticSubtitleStreamIndex = when {
		index != MediaStreamSubtitleTrack.INDEX_NONE || shown == MediaStreamSubtitleTrack.INDEX_NONE -> null
		else -> mediaStreamService.findForcedSubtitle(entry).takeIf { it != shown }
	}
	entry.selectedSubtitleStreamIndex = index
	entry.subtitleStreamIndexPicked = true
	mediaStreamService.carriedTracks(entry).subtitle = when (index) {
		MediaStreamSubtitleTrack.INDEX_NONE -> TrackPreference.OFF
		else -> entry.mediaStream?.tracks
			.orEmpty()
			.filterIsInstance<MediaStreamSubtitleTrack>()
			.firstOrNull { it.index == index }
			?.let(TrackPreference::of)
	}
	mediaStreamService.applySubtitleTrackSelection()
}
