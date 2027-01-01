package org.jellyfin.playback.core.backend

import org.jellyfin.playback.core.mediastream.PlayableMediaStream
import org.jellyfin.playback.core.model.ConnectionState
import org.jellyfin.playback.core.model.PlayState

abstract class PlayerBackendEventListener {
	open fun onPlayStateChange(state: PlayState) = Unit
	open fun onConnectionChange(state: ConnectionState) = Unit
	open fun onVideoSizeChange(width: Int, height: Int) = Unit
	open fun onMediaStreamEnd(mediaStream: PlayableMediaStream) = Unit

	/**
	 * The player refused [mediaStream] itself - its container could not be read - as opposed to
	 * failing to fetch it. Raised alongside [PlayState.ERROR], for whoever can offer it another way.
	 */
	open fun onMediaStreamUnplayable(mediaStream: PlayableMediaStream) = Unit

	/**
	 * Play was asked for on [mediaStream], a converted stream that has failed, by the viewer or by the
	 * backend once it waits for the network. May be raised again while the first one is answered. The session it belongs
	 * to is over on the server, so it needs a new one rather than the same address again.
	 */
	open fun onMediaStreamExpired(mediaStream: PlayableMediaStream) = Unit
}
