package org.jellyfin.playback.core.mediastream

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import org.jellyfin.playback.core.PlaybackEvent
import org.jellyfin.playback.core.backend.PlayerBackendEventListener
import org.jellyfin.playback.core.model.PlayState
import org.jellyfin.playback.core.plugin.PlayerService
import org.jellyfin.playback.core.queue.QueueEntry
import org.jellyfin.playback.core.queue.queue
import org.jellyfin.playback.core.queue.startPosition
import org.jellyfin.playback.core.timedevent.TimedEvent
import org.jellyfin.playback.core.timedevent.addTimedEvent
import org.jellyfin.playback.core.timedevent.timedEvents
import timber.log.Timber
import kotlin.time.Duration

class MediaStreamService internal constructor(
	private val mediaStreamResolvers: Collection<MediaStreamResolver>,
	private val preloadDuration: Duration,
	private val trackCarryStore: TrackCarryStore? = null,
	private val currentUser: () -> String? = { null },
) : PlayerService() {
	private companion object {
		private const val TIMED_EVENT_PRELOAD = "MediaStreamServicePreloadNext"
	}

	/**
	 * The audio and subtitle tracks the user last picked, applied to every entry played after them.
	 * Null until a choice is made, leaving the server default in place.
	 */
	class CarriedTracks(
		audio: TrackPreference? = null,
		subtitle: TrackPreference? = null,
		private val onChange: (CarriedTracks) -> Unit = {},
	) {
		var audio = audio
			set(value) {
				field = value
				onChange(this)
			}

		var subtitle = subtitle
			set(value) {
				field = value
				onChange(this)
			}
	}

	/**
	 * Choices made in a [trackCarryGroup], kept in [trackCarryStore] so they outlive the app. An
	 * episode is usually started on its own from its details page, which replaces the queue, and
	 * the TV closes an idle app, so a choice kept any shorter never reached the next episode.
	 *
	 * Keyed by user as well as group: the users of one TV switch without the app restarting.
	 */
	private val groupCarriedTracks = mutableMapOf<Pair<String?, String>, CarriedTracks>()

	/**
	 * Choices made on entries in no group, reset when the queue ends so they cannot carry into
	 * unrelated playback.
	 */
	private var queueCarriedTracks = CarriedTracks()

	/**
	 * The carried choices that apply to [entry]: those of its group, or of the queue when it has none.
	 */
	fun carriedTracks(entry: QueueEntry): CarriedTracks = entry.trackCarryGroup
		?.let { group ->
			val user = currentUser()
			groupCarriedTracks.getOrPut(user to group) { loadCarriedTracks(user, group) }
		}
		?: queueCarriedTracks

	/** Without a user the choices are kept in memory only, as there is nobody to keep them for. */
	private fun loadCarriedTracks(user: String?, group: String): CarriedTracks {
		val store = trackCarryStore?.takeIf { user != null } ?: return CarriedTracks()
		return CarriedTracks(
			audio = store.read(user!!, group, TrackCarryStore.Kind.AUDIO),
			subtitle = store.read(user, group, TrackCarryStore.Kind.SUBTITLE),
			onChange = { tracks ->
				store.write(user, group, TrackCarryStore.Kind.AUDIO, tracks.audio)
				store.write(user, group, TrackCarryStore.Kind.SUBTITLE, tracks.subtitle)
			},
		)
	}

	/**
	 * Forget every audio and subtitle choice the current user made, saved or not.
	 */
	fun forgetCarriedTracks() {
		val user = currentUser()
		groupCarriedTracks.keys.removeAll { it.first == user }
		queueCarriedTracks = CarriedTracks()
		if (user != null) trackCarryStore?.clear(user)
	}

	override suspend fun onInitialize() {
		manager.queue.entry.onEach { entry ->
			Timber.d("Queue entry changed to $entry")

			if (entry == null) {
				// The queue ended or was cleared, so the choices made within it no longer apply.
				queueCarriedTracks = CarriedTracks()

				val backend = requireNotNull(manager.backend)
				backend.stop()
			} else {
				playEntry(entry)
				entry.ensurePreloadTimedEvent()
			}
		}.launchIn(coroutineScope + Dispatchers.Main)

		manager.backendService.addListener(object : PlayerBackendEventListener() {
			override fun onMediaStreamUnplayable(mediaStream: PlayableMediaStream) {
				coroutineScope.launch(Dispatchers.Main) { fallBackFromDirectPlay(mediaStream) }
			}

			override fun onMediaStreamExpired(mediaStream: PlayableMediaStream) {
				coroutineScope.launch(Dispatchers.Main) { renewStream(mediaStream) }
			}
		})
	}

	/**
	 * Ask the server to convert a file the player refused to read, resuming where it was meant to
	 * be. Once per entry: a converted stream that fails too is left to the error it raised.
	 */
	private suspend fun fallBackFromDirectPlay(mediaStream: PlayableMediaStream) {
		val entry = mediaStream.queueEntry
		if (mediaStream.conversionMethod != MediaConversionMethod.None) return
		if (entry.directPlayFailed == true || manager.queue.entry.value !== entry) return
		if (entry.mediaStream !== mediaStream) return

		Timber.w("Direct play of $entry was refused by the player, asking the server to convert it")
		entry.directPlayFailed = true
		reloadCurrentStream()
	}

	private var renewing: PlayableMediaStream? = null

	/**
	 * Ask the server for a new session in place of a failed one, once however often play is pressed
	 * meanwhile. Asked for by a press of play, and every few seconds for a limited time after a network fault.
	 */
	private suspend fun renewStream(mediaStream: PlayableMediaStream) {
		if (renewing === mediaStream || manager.queue.entry.value?.mediaStream !== mediaStream) return

		Timber.i("Play requested on a failed converted stream, asking the server for a new one")
		renewing = mediaStream
		try {
			// First, so that the server never converts the same film twice at once.
			for (resolver in mediaStreamResolvers) runCatching { withContext(Dispatchers.IO) { resolver.release(mediaStream) } }
				.onFailure { Timber.w(it, "Unable to release the failed stream") }

			// Without a network that took a while, and another film may be playing by now.
			if (manager.queue.entry.value?.mediaStream !== mediaStream) return
			reloadCurrentStream()
		} finally {
			renewing = null
		}
	}

	/**
	 * Apply the audio track the current entry has selected. The backend gets first refusal, because
	 * it can switch between the tracks of a stream it is already playing without interrupting it.
	 * Only when it cannot is the stream resolved again, which is what a transcode needs since the
	 * server bakes the chosen track into it.
	 *
	 * Runs on this service's scope rather than the caller's, so a caller that goes away while the
	 * change is in flight cannot cancel it.
	 */
	fun applyAudioTrackSelection(index: Int) = coroutineScope.launch(Dispatchers.Main) {
		if (manager.backend.selectAudioTrack(index)) {
			val entry = manager.queue.entry.value ?: return@launch
			val before = entry.automaticSubtitleStreamIndex
			entry.pickAutomaticSubtitle()
			if (entry.automaticSubtitleStreamIndex != before) showSubtitle(entry)
			return@launch
		}
		reloadCurrentStream()
	}

	/**
	 * Apply the subtitle track the current entry has to show, see [shownSubtitleStreamIndex].
	 * @see applyAudioTrackSelection
	 */
	fun applySubtitleTrackSelection() = coroutineScope.launch(Dispatchers.Main) {
		manager.queue.entry.value?.let { showSubtitle(it) }
	}

	private suspend fun showSubtitle(entry: QueueEntry) {
		if (manager.backend.selectSubtitleTrack(entry.shownSubtitleStreamIndex ?: MediaStreamSubtitleTrack.INDEX_NONE)) return

		// Not worth another stream, which would come without it anyway.
		if (entry.automaticSubtitleStreamIndex != null) {
			entry.automaticSubtitleStreamIndex = null
			if (manager.backend.selectSubtitleTrack(MediaStreamSubtitleTrack.INDEX_NONE)) return
		}
		reloadCurrentStream()
	}

	/**
	 * The forced track in the language of the audio [entry] plays, or null when there is none or it
	 * cannot be shown: only a file that plays directly still has its tracks to choose from. In a
	 * converted one the server would have to burn it in, converting video it could have copied.
	 */
	fun findForcedSubtitle(entry: QueueEntry): Int? {
		val stream = entry.mediaStream ?: return null
		if (stream.conversionMethod != MediaConversionMethod.None) return null

		return TrackPreference.OFF.pick(
			tracks = stream.tracks.filterIsInstance<MediaStreamSubtitleTrack>().filter { it.isForeignLinesOnly && !it.isExternal },
			audioLanguage = playingAudioLanguage(stream.tracks, entry.selectedAudioStreamIndex, stream.defaultAudioLanguage),
		)?.takeIf { it != MediaStreamSubtitleTrack.INDEX_NONE }
	}

	/** Show the forced track when nothing else is shown. A choice made on this entry stands. */
	private fun QueueEntry.pickAutomaticSubtitle() {
		val isOff = when (selectedSubtitleStreamIndex) {
			null -> mediaStream?.defaultSubtitleStreamIndex == MediaStreamSubtitleTrack.INDEX_NONE
			// Turned off here with the forced track left on. Without one it was hidden as well.
			MediaStreamSubtitleTrack.INDEX_NONE -> automaticSubtitleStreamIndex != null
			else -> false
		}
		automaticSubtitleStreamIndex = if (isOff) findForcedSubtitle(this) else null
	}

	/**
	 * The language of the selected audio, else of the one the server picked, else of the file's default.
	 * Null or blank when that track names none: another track's language says nothing about it.
	 */
	private fun playingAudioLanguage(
		tracks: Collection<MediaStreamTrack>,
		selectedIndex: Int?,
		defaultLanguage: String?,
	): String? {
		val audioTracks = tracks.filterIsInstance<MediaStreamAudioTrack>()
		audioTracks.firstOrNull { it.index == selectedIndex }?.let { return it.language }
		return defaultLanguage
			?: (audioTracks.firstOrNull { it.isDefault } ?: audioTracks.firstOrNull())?.language
	}

	/**
	 * Resolve the current stream again after something the resolvers read from outside the queue
	 * entry changed, such as the device profile the server is asked to match.
	 *
	 * @see applyAudioTrackSelection
	 */
	fun applyStreamOptionsChange() = coroutineScope.launch(Dispatchers.Main) {
		reloadCurrentStream()
	}

	private var reloadGeneration = 0

	/**
	 * Resolve the stream for the current entry again and resume where playback was, keeping the
	 * play state it had. Call this after changing something the resolvers read from the entry,
	 * such as the selected audio or subtitle track.
	 *
	 * Does nothing when there is no current entry. The current stream is only replaced once the
	 * new one resolves, so a failure leaves playback alone instead of stranding the entry without
	 * a stream.
	 */
	suspend fun reloadCurrentStream(keepPosition: Boolean = true) = withContext(Dispatchers.Main) {
		val entry = manager.queue.entry.value ?: return@withContext
		val backend = requireNotNull(manager.backend)

		val position = if (keepPosition) state.positionInfo.active else Duration.ZERO

		// Resolves run in parallel and can finish out of order, so two quick track changes on a
		// transcode could end on the first one. Only the latest reload may replace the stream.
		val generation = ++reloadGeneration
		val stream = resolveMediaStream(entry)
		if (generation != reloadGeneration || manager.queue.entry.value !== entry) {
			Timber.d("Dropping a stale re-resolve for entry $entry")
			return@withContext
		}

		if (stream == null) {
			Timber.e("Unable to re-resolve stream for entry $entry, keeping the current one")
			return@withContext
		}

		entry.mediaStream = stream
		entry.pickAutomaticSubtitle()

		// Read now and not before the resolve: a pause or a play pressed while the server was
		// being asked is the state to keep.
		val wasPaused = state.playState.value == PlayState.PAUSED

		backend.playItem(entry)
		if (position > Duration.ZERO) backend.seekTo(position)
		if (wasPaused) backend.pause()
	}

	private suspend fun resolveMediaStream(entry: QueueEntry): PlayableMediaStream? =
		mediaStreamResolvers.firstNotNullOfOrNull { resolver ->
			runCatching {
				withContext(Dispatchers.IO) {
					resolver.getStream(entry)
				}
			}.onFailure {
				Timber.e(it, "Media stream resolver failed for $entry")
			}.getOrNull()
		}

	private suspend fun QueueEntry.ensureMediaStream(): Boolean {
		if (mediaStream == null) {
			this.preferredAudioLanguage = carriedTracks(this).audio?.language
			// Known ahead, the carried audio goes into this request: a converted stream asked for
			// with the server default would otherwise be asked for again once the choice is applied.
			// A subtitle only when it is none at all. Asked for up front, a subtitle the device
			// cannot draw is burnt in by the server, converting a file that plays directly, while
			// left to [applyCarriedTracks] a direct stream selects it on the client.
			mediaStreamResolvers.firstNotNullOfOrNull { it.getKnownTracks(this) }
				?.let { selectCarriedTracks(it, subtitleOnlyIfNone = true) }
			mediaStream = resolveMediaStream(this)
		}

		return mediaStream != null
	}

	/**
	 * Select the carried tracks on this entry. Done as it starts playing rather than when its stream
	 * is resolved: the next entry is resolved ahead of time, and a choice made after that would
	 * otherwise miss it.
	 *
	 * A stream that already holds every track gets the selection applied by the backend. One the
	 * server converted has the old choice baked in, so it is resolved again with the new one.
	 */
	private suspend fun QueueEntry.applyCarriedTracks() {
		val stream = mediaStream ?: return
		this.preferredAudioLanguage = carriedTracks(this).audio?.language

		val changed = selectCarriedTracks(stream.tracks, stream.defaultAudioLanguage)
		touchCarriedTracks()

		if (changed && stream.conversionMethod != MediaConversionMethod.None) {
			resolveMediaStream(this)?.let { mediaStream = it }
		}

		pickAutomaticSubtitle()
	}

	/**
	 * Select the carried choices among [tracks] on this entry.
	 *
	 * @param subtitleOnlyIfNone select a carried subtitle only when it resolves to no subtitle
	 * @return whether the selection changed
	 */
	private fun QueueEntry.selectCarriedTracks(
		tracks: Collection<MediaStreamTrack>,
		defaultAudioLanguage: String? = null,
		subtitleOnlyIfNone: Boolean = false,
	): Boolean {
		val carried = carriedTracks(this)
		val audioTracks = tracks.filterIsInstance<MediaStreamAudioTrack>()

		val audioIndex = carried.audio?.pick(audioTracks)
		val subtitleIndex = carried.subtitle?.pick(
			tracks.filterIsInstance<MediaStreamSubtitleTrack>(),
			// Turning subtitles off keeps the forced ones for the audio that will actually play.
			audioLanguage = playingAudioLanguage(tracks, audioIndex ?: selectedAudioStreamIndex, defaultAudioLanguage),
		)?.takeIf { !subtitleOnlyIfNone || it == MediaStreamSubtitleTrack.INDEX_NONE }

		var changed = false
		if (audioIndex != null && audioIndex != selectedAudioStreamIndex) {
			selectedAudioStreamIndex = audioIndex
			changed = true
		}
		if (subtitleIndex != null && subtitleIndex != selectedSubtitleStreamIndex) {
			selectedSubtitleStreamIndex = subtitleIndex
			changed = true
		}
		return changed
	}

	/** A saved choice that keeps being applied stays saved, however long ago it was made. */
	private fun QueueEntry.touchCarriedTracks() {
		val group = trackCarryGroup ?: return
		val user = currentUser() ?: return
		val carried = carriedTracks(this)
		if (carried.audio != null || carried.subtitle != null) trackCarryStore?.touch(user, group)
	}

	private fun QueueEntry.ensurePreloadTimedEvent() {
		if (preloadDuration <= Duration.ZERO) return

		val hasEvent = timedEvents?.any { it.key == TIMED_EVENT_PRELOAD } == true
		if (hasEvent) return

		addTimedEvent(
			TimedEvent.Block(
				key = TIMED_EVENT_PRELOAD,
				start = -preloadDuration,
				end = Duration.INFINITE,
				onActivate = { preloadNextEntry() }
			)
		)
	}

	private suspend fun playEntry(entry: QueueEntry) {
		val backend = requireNotNull(manager.backend)
		val hasMediaStream = entry.ensureMediaStream()
		if (entry.isStale()) return

		if (hasMediaStream) {
			entry.applyCarriedTracks()
			if (entry.isStale()) return

			// Taken rather than read, so replaying the same entry later starts at its beginning.
			val startPosition = entry.startPosition ?: Duration.ZERO
			entry.startPosition = null

			backend.playItem(entry, startPosition)
		} else {
			Timber.e("Unable to resolve stream for entry $entry")
			manager.emitEvent(PlaybackEvent.EntryUnplayable(entry))

			if (manager.queue.peekNext() != null) {
				manager.queue.next(usePlaybackOrder = true, useRepeatMode = false)
			} else {
				backend.stop()
			}
		}
	}

	/**
	 * Whether the queue moved off this entry while the server was being asked for its stream.
	 * Entries are handled one at a time, so without this an entry the user had already skipped or
	 * stopped was still started when its stream arrived, and one with no stream skipped the entry
	 * the user had moved to. The stream it got stays on the entry for when it is played after all.
	 */
	private fun QueueEntry.isStale(): Boolean {
		if (manager.queue.entry.value === this) return false

		Timber.d("Not starting $this, the queue moved on while its stream was resolved")
		return true
	}

	private fun preloadNextEntry() = coroutineScope.launch(Dispatchers.Main) {
		// Peek into the next item to preload
		val nextItem = manager.queue.peekNext() ?: return@launch

		// Preload media stream information
		val hasMediaStream = nextItem.ensureMediaStream()

		if (hasMediaStream) {
			// Preload media in backend
			val backend = requireNotNull(manager.backend)
			backend.prepareItem(nextItem)
		}
	}
}
