package org.jellyfin.androidtv.ui.player.video

import android.util.Log
import org.jellyfin.androidtv.util.HdrClipGate
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.MediaStreamType

/**
 * When the player page shows the HDR10 clip, and whether the display may still switch after it (task 277).
 * The page tells it when it starts and stops.
 *
 * @param wasHdr10 whether the app's last video went out as HDR10, asked anew for every film.
 * @param isLeaving whether the player is being left.
 */
class HdrClipStart(
	private val clip: HdrClip,
	private val model: String?,
	private val wasHdr10: () -> Boolean,
	private val isLeaving: () -> Boolean,
	// Release builds plant no Timber tree; the box's log is where this is checked.
	private val log: (String) -> Unit = { Log.i("VideoPlayerFragment", it) },
) {
	/** The page is out of sight. */
	var stopped = false
		private set

	private var removed = false

	/**
	 * Show the HDR10 clip when [item] needs it. Returns false when the player was left meanwhile: its
	 * display mode has been handed back by then, and asking for the film's mode would undo that.
	 */
	suspend fun beforeSwitch(item: BaseItemDto?): Boolean {
		val range = item?.mediaStreams?.firstOrNull { it.type == MediaStreamType.VIDEO }?.videoRangeType
		val decision = HdrClipGate.decide(model, item?.type, range, wasHdr10())
		log("HDR10 clip: $decision ($range)")
		if (decision == HdrClipGate.Decision.PLAY && !stopped) clip.play()
		return !isLeaving() && !removed
	}

	fun onStart() {
		stopped = false
	}

	/** @param removing the page is going away for good, not only out of sight. */
	fun onStop(removing: Boolean) {
		// Before the clip is closed: that can carry [beforeSwitch] on at once.
		removed = removing
		stopped = true
		clip.cancel()
	}
}
