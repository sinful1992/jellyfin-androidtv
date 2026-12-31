package org.jellyfin.playback.core.mediastream

import org.jellyfin.playback.core.element.ElementKey
import org.jellyfin.playback.core.element.element
import org.jellyfin.playback.core.element.elementFlow
import org.jellyfin.playback.core.queue.QueueEntry

private val selectedAudioStreamIndexKey = ElementKey<Int>("SelectedAudioStreamIndex")
private val preferredAudioLanguageKey = ElementKey<String>("PreferredAudioLanguage")
private val selectedSubtitleStreamIndexKey = ElementKey<Int>("SelectedSubtitleStreamIndex")
private val automaticSubtitleStreamIndexKey = ElementKey<Int>("AutomaticSubtitleStreamIndex")
private val trackCarryGroupKey = ElementKey<String>("TrackCarryGroup")
private val audioStreamIndexPickedKey = ElementKey<Boolean>("AudioStreamIndexPicked")
private val subtitleStreamIndexPickedKey = ElementKey<Boolean>("SubtitleStreamIndexPicked")

/**
 * Get or set the audio track the user picked for this [QueueEntry], as a media source index. A null
 * value means no explicit choice was made and the server default applies.
 *
 * Setting this does not change what is playing. The stream has to be resolved again for the change
 * to take effect.
 */
var QueueEntry.selectedAudioStreamIndex by element(selectedAudioStreamIndexKey)

/**
 * Get the flow of [selectedAudioStreamIndex].
 * @see selectedAudioStreamIndex
 */
val QueueEntry.selectedAudioStreamIndexFlow by elementFlow(selectedAudioStreamIndexKey)

/**
 * Get or set the subtitle track the user picked for this [QueueEntry], as a media source index.
 * A null value means no explicit choice was made and the server default applies;
 * [MediaStreamSubtitleTrack.INDEX_NONE] means subtitles were explicitly turned off.
 *
 * Setting this does not change what is playing. The stream has to be resolved again for the change
 * to take effect.
 */
var QueueEntry.selectedSubtitleStreamIndex by element(selectedSubtitleStreamIndexKey)

/**
 * Get the flow of [selectedSubtitleStreamIndex].
 * @see selectedSubtitleStreamIndex
 */
val QueueEntry.selectedSubtitleStreamIndexFlow by elementFlow(selectedSubtitleStreamIndexKey)

/**
 * The forced track the app shows by itself while subtitles are off, as a media source index, or null
 * for none. Kept apart from [selectedSubtitleStreamIndex] because that is sent to the server, which
 * would burn the track into a converted stream.
 */
var QueueEntry.automaticSubtitleStreamIndex by element(automaticSubtitleStreamIndexKey)

/**
 * Get the flow of [automaticSubtitleStreamIndex].
 * @see automaticSubtitleStreamIndex
 */
val QueueEntry.automaticSubtitleStreamIndexFlow by elementFlow(automaticSubtitleStreamIndexKey)

/**
 * The subtitle track to show for this [QueueEntry]: the selected one, else the one the app picked
 * while subtitles are off, else the server's default. [MediaStreamSubtitleTrack.INDEX_NONE] for
 * none, or null when nothing says so and it is left to the player.
 */
val QueueEntry.shownSubtitleStreamIndex: Int?
	get() = selectedSubtitleStreamIndex?.takeUnless { it == MediaStreamSubtitleTrack.INDEX_NONE }
		?: automaticSubtitleStreamIndex
		?: selectedSubtitleStreamIndex
		?: mediaStream?.defaultSubtitleStreamIndex

/**
 * The language the audio track should be in for this [QueueEntry], as the ISO code the server uses.
 * Set from the choice the user made on an earlier entry, because track indices differ between files
 * while languages do not. Only consulted when [selectedAudioStreamIndex] is null, so an explicit
 * choice for this entry always wins.
 */
var QueueEntry.preferredAudioLanguage by element(preferredAudioLanguageKey)

/**
 * The group this [QueueEntry] shares its track choices with, such as the series of an episode. A
 * choice made in a group carries to every later entry of that group, however it was started, and
 * to no other. Null for an entry that belongs to no group, whose choices last as long as the queue.
 */
var QueueEntry.trackCarryGroup by element(trackCarryGroupKey)

/**
 * Whether [selectedAudioStreamIndex] was picked by the user on this [QueueEntry], as opposed to
 * carried over from an earlier one. Only a pick made here is reported to the server, which keeps
 * it as the item's default audio track for every client.
 */
var QueueEntry.audioStreamIndexPicked by element(audioStreamIndexPickedKey)

/**
 * Whether [selectedSubtitleStreamIndex] was picked by the user on this [QueueEntry].
 * @see audioStreamIndexPicked
 */
var QueueEntry.subtitleStreamIndexPicked by element(subtitleStreamIndexPickedKey)
