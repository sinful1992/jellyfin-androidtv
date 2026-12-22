package org.jellyfin.androidtv.util

import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.VideoRangeType

/** The ranges that go out as HDR10. HLG is not one of them: the fault below was never tested with it. */
fun VideoRangeType?.isHdr10(): Boolean = this == VideoRangeType.HDR10 || this == VideoRangeType.HDR10_PLUS

/**
 * Whether a film needs the short HDR10 clip in front of it (task 277).
 *
 * The Ugoos SK4 keeps Dolby Vision's HDMI colour format (444, 8 bit) after a Dolby Vision film. An
 * HDR10 film then switches to 24 Hz in that format, the box corrects it once HDR10 begins, and
 * everything the app draws over the film has wrong colours. HDR10 shown before the 24 Hz switch makes
 * the box pick the right format (422, 12 bit) from the start.
 */
object HdrClipGate {
	enum class Decision { PLAY, OTHER_DEVICE, LIVE_TV, NOT_HDR10, AFTER_HDR10 }

	/** Only models the fault was seen on and the clip was tested on. */
	private val MODELS = setOf("SK4")

	private val LIVE_TV = setOf(
		BaseItemKind.TV_CHANNEL,
		BaseItemKind.LIVE_TV_CHANNEL,
		BaseItemKind.PROGRAM,
		BaseItemKind.TV_PROGRAM,
		BaseItemKind.LIVE_TV_PROGRAM,
	)

	fun decide(model: String?, type: BaseItemKind?, range: VideoRangeType?, lastVideoWasHdr10: Boolean): Decision = when {
		model !in MODELS -> Decision.OTHER_DEVICE
		type in LIVE_TV -> Decision.LIVE_TV
		!range.isHdr10() -> Decision.NOT_HDR10
		lastVideoWasHdr10 -> Decision.AFTER_HDR10
		else -> Decision.PLAY
	}
}

/**
 * Whether the last video this app played went out as HDR10. Anything not known for certain is a no:
 * a video that never got to play, one the server converts, or anything another app may have played.
 */
class LastVideo {
	private var streamId: String? = null
	private var hdr10 = false

	/** Seen not playing: a new stream can arrive while the player still plays the one before it. */
	private var waited = false

	val wasHdr10: Boolean @Synchronized get() = hdr10

	/** @param hdr10 whether the player receives this stream as HDR10. */
	@Synchronized
	fun onVideo(streamId: String, hdr10: Boolean, playing: Boolean) {
		if (streamId != this.streamId) {
			this.streamId = streamId
			this.hdr10 = false
			waited = false
		}
		if (!playing) waited = true
		else if (waited) this.hdr10 = hdr10
	}

	/** The app left the screen: another app can play a video now. */
	@Synchronized
	fun forget() {
		streamId = null
		hdr10 = false
		waited = false
	}
}
