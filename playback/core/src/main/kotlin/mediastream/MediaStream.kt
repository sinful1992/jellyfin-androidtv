package org.jellyfin.playback.core.mediastream

import org.jellyfin.playback.core.queue.QueueEntry

interface MediaStream {
	val identifier: String
	val conversionMethod: MediaConversionMethod
	val container: MediaStreamContainer
	val tracks: Collection<MediaStreamTrack>
}

data class BasicMediaStream(
	override val identifier: String,
	override val conversionMethod: MediaConversionMethod,
	override val container: MediaStreamContainer,
	override val tracks: Collection<MediaStreamTrack>,
) : MediaStream {
	fun toPlayableMediaStream(
		queueEntry: QueueEntry,
		url: String,
	) = PlayableMediaStream(
		identifier = identifier,
		conversionMethod = conversionMethod,
		container = container,
		tracks = tracks,
		queueEntry = queueEntry,
		url = url,
	)
}

data class PlayableMediaStream(
	override val identifier: String,
	override val conversionMethod: MediaConversionMethod,
	override val container: MediaStreamContainer,
	override val tracks: Collection<MediaStreamTrack>,
	val queueEntry: QueueEntry,
	val url: String,
	/**
	 * Language of the audio track the server picked for this user, from their audio language
	 * setting. Blank when that track names no language, null when the server picked none.
	 */
	val defaultAudioLanguage: String? = null,
	/**
	 * The subtitle track the server picked for this user from their subtitle settings,
	 * [MediaStreamSubtitleTrack.INDEX_NONE] for none, or null to leave it to the player.
	 */
	val defaultSubtitleStreamIndex: Int? = null,
) : MediaStream

data class MediaStreamContainer(
	val format: String,
)

sealed interface MediaStreamTrack {
	/**
	 * Index of this track within the media source it belongs to. This is the value the server
	 * expects when requesting a specific audio or subtitle track.
	 */
	val index: Int
	val codec: String
	val title: String?

	/**
	 * The title the container gives this track, without the language, codec and flags the server
	 * adds to [title]. Those differ between the episodes of one series, so this is what tells a
	 * track apart when matching it across files.
	 */
	val name: String?
	val language: String?
	val isDefault: Boolean
}

data class MediaStreamAudioTrack(
	override val index: Int,
	override val codec: String,
	override val title: String? = null,
	override val name: String? = null,
	override val language: String? = null,
	override val isDefault: Boolean = false,
	val bitrate: Int,
	val channels: Int,
	val sampleRate: Int,
) : MediaStreamTrack

data class MediaStreamVideoTrack(
	override val index: Int,
	override val codec: String,
	override val title: String? = null,
	override val name: String? = null,
	override val language: String? = null,
	override val isDefault: Boolean = false,
	val bitrate: Int,
	val width: Int,
	val height: Int,
	val videoRange: String?,
) : MediaStreamTrack

data class MediaStreamSubtitleTrack(
	override val index: Int,
	override val codec: String,
	override val title: String? = null,
	override val name: String? = null,
	override val language: String? = null,
	override val isDefault: Boolean = false,
	/**
	 * Whether the server considers this track forced, meaning it should be shown even when the
	 * user did not ask for subtitles.
	 *
	 * Also what tells a forced track apart from the full one beside it when both carry the same
	 * language and codec, which is the ordinary shape of a subtitle list.
	 */
	val isForced: Boolean = false,
	/**
	 * Whether the server flags this track as written for the hearing impaired (SDH). Tracks often
	 * only say so in their title, so this is not the whole answer on its own.
	 */
	val isHearingImpaired: Boolean = false,
	/**
	 * Whether this track lives outside the media container.
	 *
	 * An external track is listed here but is not in the stream handed to the player, so it can
	 * neither be selected nor counted against what the container holds.
	 */
	val isExternal: Boolean = false,
) : MediaStreamTrack {
	companion object {
		/**
		 * Index used to explicitly request no subtitles at all, matching the value the server
		 * expects. Distinct from a null selection, which means "use the server default".
		 */
		const val INDEX_NONE = -1
	}
}
