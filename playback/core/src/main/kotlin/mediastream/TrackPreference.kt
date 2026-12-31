package org.jellyfin.playback.core.mediastream

/**
 * A track choice carried from one entry to the next. Indices differ between the files of one
 * series - a forced track can sit in front of the full one in one episode and not the next - so the
 * choice is kept as what the track is rather than where it sits.
 */
data class TrackPreference(
	/** Subtitles were turned off. Only meaningful for subtitles. */
	val off: Boolean = false,
	val language: String? = null,
	/** The container title of the track, see [MediaStreamTrack.name]. */
	val title: String? = null,
	val forced: Boolean = false,
	/** Written for the hearing impaired, by the server's flag or the title. */
	val sdh: Boolean = false,
	val codec: String? = null,
) {
	companion object {
		val OFF = TrackPreference(off = true)

		fun of(track: MediaStreamTrack) = TrackPreference(
			language = track.normalizedLanguage,
			title = track.name?.takeIf { it.isNotBlank() },
			forced = track.isForced,
			sdh = track.isSdh,
			codec = track.codec,
		)
	}
}

/**
 * The index of the track in [tracks] that best fits this preference, or null when none does and the
 * server default should stand.
 *
 * Subtitles turned off resolve to the forced track in [audioLanguage], the language of the audio that
 * will play, and to [MediaStreamSubtitleTrack.INDEX_NONE] when there is none. Off is a choice against
 * reading along, not against the lines in another language that a forced track exists to translate.
 *
 * Only tracks of the type the preference was taken from should be passed in.
 */
fun TrackPreference.pick(tracks: Collection<MediaStreamTrack>, audioLanguage: String? = null): Int? {
	if (off) {
		val language = audioLanguage?.takeUnless { it.isBlank() || it.equals("und", ignoreCase = true) }
			?: return MediaStreamSubtitleTrack.INDEX_NONE
		return tracks.firstOrNull { it.isForced && it.normalizedLanguage.equals(language, ignoreCase = true) }?.index
			?: MediaStreamSubtitleTrack.INDEX_NONE
	}

	// Without a language the title is all there is to go on, and a loose title match on an
	// untagged file is as likely to be wrong as right.
	if (language == null) {
		if (title == null) return null
		return tracks.firstOrNull { it.name.equals(title, ignoreCase = true) }?.index
	}

	val sameLanguage = tracks.filter { it.normalizedLanguage.equals(language, ignoreCase = true) }
	// A forced track only covers the lines in another language, so it never stands in for a full
	// one, nor a full one for it: the next file without the same kind falls to the server default.
	val sameForced = sameLanguage.filter { it.isForced == forced }

	sameForced.filter { it.name.orEmpty().equals(title.orEmpty(), ignoreCase = true) && it.isSdh == sdh }
		.let { exact -> exact.firstOrNull { it.isDefault } ?: exact.firstOrNull() }
		?.let { return it.index }

	val wanted = title.titleWords()
	// The file's default flag breaks a tie before the file's order does (upstream 8284f5da7 prefers
	// the server default among same-language subtitles; task 208). maxWithOrNull keeps the first of
	// equal candidates, so the file's own order breaks what is left.
	return sameForced.maxWithOrNull(
		compareBy<MediaStreamTrack>(
			{ track -> track.name.titleWords().count { it in wanted } },
			{ track -> track.isSdh == sdh },
			{ track -> track.codec.equals(codec, ignoreCase = true) },
			{ track -> track.isDefault },
		)
	)?.index
}

private val MediaStreamTrack.isForced
	get() = this is MediaStreamSubtitleTrack && isForced

/** Old rips often tag a track with a blank or undetermined language, which says nothing. */
private val MediaStreamTrack.normalizedLanguage
	get() = language?.takeUnless { it.isBlank() || it.equals("und", ignoreCase = true) }

private val MediaStreamTrack.isSdh
	get() = (this is MediaStreamSubtitleTrack && isHearingImpaired) || name.titleWords().let { words ->
		"sdh" in words || "cc" in words || "hearing" in words
	}

/**
 * Whether this forced track holds only the lines in another language. Files also flag their full
 * dialogue as forced. The server knows no size to tell them apart, but those have no title, or one
 * for the hearing impaired.
 */
internal val MediaStreamSubtitleTrack.isForeignLinesOnly
	get() = isForced && !name.isNullOrBlank() && !isSdh

private fun String?.titleWords() = orEmpty()
	.lowercase()
	.split(Regex("[^\\p{L}\\p{N}]+"))
	.filter { it.isNotEmpty() }
	.toSet()
