package org.jellyfin.androidtv.ui.playback

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.util.LastVideo
import org.jellyfin.androidtv.util.isHdr10
import org.jellyfin.playback.core.mediastream.MediaConversionMethod
import org.jellyfin.playback.core.mediastream.MediaStream
import org.jellyfin.playback.core.mediastream.MediaStreamVideoTrack
import org.jellyfin.playback.core.mediastream.mediaStreamFlow
import org.jellyfin.playback.core.model.PlayState
import org.jellyfin.playback.core.plugin.PlayerService
import org.jellyfin.playback.core.queue.queue
import org.jellyfin.sdk.model.api.VideoRangeType

/** Keeps [LastVideo] up to date with what the player plays, and forgets it when the app leaves the screen. */
class LastVideoPlayerService(
	private val lastVideo: LastVideo,
	private val lifecycle: Lifecycle,
) : PlayerService() {
	@OptIn(ExperimentalCoroutinesApi::class)
	override suspend fun onInitialize() {
		combine(
			manager.queue.entry.flatMapLatest { entry -> entry?.mediaStreamFlow ?: flowOf(null) },
			state.playState,
		) { stream, playState ->
			if (stream != null) lastVideo.record(stream, playing = playState == PlayState.PLAYING)
		}.launchIn(coroutineScope)

		coroutineScope.launch(Dispatchers.Main) {
			lifecycle.addObserver(LifecycleEventObserver { _, event ->
				if (event == Lifecycle.Event.ON_STOP) lastVideo.forget()
			})
		}
	}
}

/** Music has no video track and changes nothing. A converted stream may not be HDR10 any more. */
internal fun LastVideo.record(stream: MediaStream, playing: Boolean) {
	val video = stream.tracks.filterIsInstance<MediaStreamVideoTrack>().firstOrNull() ?: return
	val range = VideoRangeType.entries.firstOrNull { it.name == video.videoRange }
	val converted = stream.conversionMethod == MediaConversionMethod.Transcode
	onVideo(stream.identifier, hdr10 = !converted && range.isHdr10(), playing = playing)
}
