package org.jellyfin.playback.media3.exoplayer

import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import androidx.annotation.VisibleForTesting
import android.os.Handler
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.core.content.getSystemService
import androidx.core.graphics.TypefaceCompat
import androidx.core.graphics.alpha
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.util.EventLogger
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.factory.AssRenderersFactory
import io.github.peerless2012.ass.media.kt.withAssMkvSupport
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import io.github.peerless2012.ass.media.type.AssRenderType
import io.github.peerless2012.ass.media.widget.AssSubtitleView
import org.jellyfin.playback.core.backend.BasePlayerBackend
import org.jellyfin.playback.core.mediastream.MediaConversionMethod
import org.jellyfin.playback.core.mediastream.MediaStream
import org.jellyfin.playback.core.mediastream.MediaStreamAudioTrack
import org.jellyfin.playback.core.mediastream.MediaStreamSubtitleTrack
import org.jellyfin.playback.core.mediastream.MediaStreamTrack
import org.jellyfin.playback.core.mediastream.PlayableMediaStream
import org.jellyfin.playback.core.mediastream.audioStreamIndexPicked
import org.jellyfin.playback.core.mediastream.automaticSubtitleStreamIndex
import org.jellyfin.playback.core.mediastream.mediaStream
import org.jellyfin.playback.core.mediastream.mediatype.MediaType
import org.jellyfin.playback.core.mediastream.mediatype.mediaType
import org.jellyfin.playback.core.mediastream.normalizationGain
import org.jellyfin.playback.core.mediastream.preferredAudioLanguage
import org.jellyfin.playback.core.mediastream.selectedAudioStreamIndex
import org.jellyfin.playback.core.mediastream.selectedSubtitleStreamIndex
import org.jellyfin.playback.core.mediastream.shownSubtitleStreamIndex
import org.jellyfin.playback.core.mediastream.subtitleStreamIndexPicked
import org.jellyfin.playback.core.model.ConnectionState
import org.jellyfin.playback.core.model.PlayState
import org.jellyfin.playback.core.model.PositionInfo
import org.jellyfin.playback.core.model.SubtitleAppearance
import org.jellyfin.playback.core.queue.QueueEntry
import org.jellyfin.playback.core.support.PlaySupportReport
import org.jellyfin.playback.core.timedevent.TimedEvent
import org.jellyfin.playback.core.ui.PlayerSubtitleView
import org.jellyfin.playback.core.ui.PlayerSurfaceView
import org.jellyfin.playback.media3.exoplayer.mapping.getFfmpegAudioMimeType
import org.jellyfin.playback.media3.exoplayer.mapping.getFfmpegSubtitleMimeType
import org.jellyfin.playback.media3.exoplayer.support.getPlaySupportReport
import org.jellyfin.playback.media3.exoplayer.support.toFormats
import timber.log.Timber
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(UnstableApi::class)
class ExoPlayerBackend(
	private val context: Context,
	private val exoPlayerOptions: ExoPlayerOptions,
	/** Tests only: wraps the audio sink the player gets. */
	@VisibleForTesting
	internal val audioSinkWrapper: (AudioSink) -> AudioSink = { it },
) : BasePlayerBackend() {
	companion object {
		const val TS_SEARCH_BYTES_LM = TsExtractor.TS_PACKET_SIZE * 1800
		const val TS_SEARCH_BYTES_HM = TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES
		const val MEDIA_ITEM_COUNT_MAX = 10

		private val containerRejections = setOf(
			PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
			PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
		)
	}

	private var currentStream: PlayableMediaStream? = null
	private var subtitleView: SubtitleView? = null
	private val audioPipeline = ExoPlayerAudioPipeline()
	private val audioAttributeState = AudioAttributeState()
	private val timedEventState = TimedEventState()
	private var lastKnownDuration: Duration? = null

	/**
	 * How long playback may sit in [Player.STATE_BUFFERING] while still being reported as playing.
	 *
	 * Buffering with the intent to play is normally a moment of waiting, but a renderer that never
	 * recovers stays in that state forever, and reporting it as playing leaves a frozen picture the
	 * controls insist is playing. Past this point the truth is more useful than the smoothing.
	 *
	 * Only counted once the stream has produced a picture, so this is the bound on a stall rather
	 * than on opening a stream, which legitimately takes longer. Still generous: rebuffering mid
	 * playback is normal, and calling that paused brings back the flashing pause icon this
	 * smoothing exists to prevent.
	 */
	private val stallTimeout = 15.seconds

	private val stallHandler by lazy { Handler(exoPlayer.applicationLooper) }

	private val connectionRetry = ConnectionRetry(
		handler = { stallHandler },
		retry = { playAgain() },
		onChange = { listener?.onConnectionChange(it) },
	)

	/** How far the stream was loaded when a request for it last failed for want of a network. */
	private var loadFailedAt: Long? = null

	/** Playback standing still is the network's doing only when nothing was loaded since a request failed. */
	private fun checkConnection() {
		val failedAt = loadFailedAt ?: return
		val isStalled = exoPlayer.playbackState == Player.STATE_BUFFERING && exoPlayer.playWhenReady && hasPlayedCurrentStream
		if (isStalled && exoPlayer.bufferedPosition <= failedAt) connectionRetry.stalled()
	}

	/**
	 * Whether the stream being played has produced a picture yet.
	 *
	 * Opening a stream can wait far longer than a stall mid-playback ever should: a large direct
	 * play took sixteen seconds to hand over its first frame on the hardware this was measured on,
	 * which any bound tight enough to be useful later would have called stalled. Nothing is stuck
	 * until something has run.
	 */
	private var hasPlayedCurrentStream = false

	/**
	 * Where playback had reached when it was stopped, reported in place of the player's own
	 * position until playback starts again. See [stop].
	 */
	private var stoppedPosition: Duration? = null

	/**
	 * The stream the player last left, by identifier, and where it had reached when it was left.
	 *
	 * Taken at every point the player stops answering for a stream: the end of an entry, a stream
	 * being replaced by another, and a stop. Kept by identifier rather than by stream so nothing
	 * of the entry that owned it is held on to afterwards.
	 *
	 * @see getFinalPosition
	 */
	private var endedStream: Pair<String, Duration>? = null

	/**
	 * Tracks the entry had chosen, to apply to [stream] once the player knows its tracks. Applied
	 * once, through the backend's own selection only: a choice that cannot be made client side
	 * leaves the default track rather than resolving the stream again, which would come back here.
	 */
	private class PendingTrackSelection(
		val stream: PlayableMediaStream,
		val audioIndex: Int?,
		val subtitleIndex: Int?,
	)

	private var pendingTrackSelection: PendingTrackSelection? = null

	private fun applyPendingTrackSelection(tracks: Tracks) {
		val pending = pendingTrackSelection ?: return
		if (pending.stream !== currentStream || (pending.audioIndex == null && pending.subtitleIndex == null)) {
			pendingTrackSelection = null
			return
		}

		// Also reached during the switch, with the previous item's tracks or none at all.
		if (exoPlayer.currentMediaItem?.mediaId != pending.stream.hashCode().toString()) return
		if (tracks.groups.isEmpty()) return

		// Cleared first: applying an override calls back into this.
		pendingTrackSelection = null
		val entry = pending.stream.queueEntry
		val isDirectPlay = pending.stream.conversionMethod == MediaConversionMethod.None

		// A direct-played file the player could not select the track in keeps playing its default.
		// Drop the choice from the entry then, so the track menu and the reports to the server show
		// what is actually playing. A converted stream has the choice baked in and keeps it.
		pending.audioIndex?.let { index ->
			if (!selectAudioTrack(index) && isDirectPlay) {
				Timber.w("Audio track $index could not be selected, keeping the default")
				entry.selectedAudioStreamIndex = null
				entry.audioStreamIndexPicked = null
			}
		}
		pending.subtitleIndex?.let { index ->
			if (!selectSubtitleTrack(index) && isDirectPlay) {
				Timber.w("Subtitle track $index could not be selected, keeping the default")
				if (entry.automaticSubtitleStreamIndex != null) {
					// Subtitles are off, so without the forced track there is none to show.
					entry.automaticSubtitleStreamIndex = null
					selectSubtitleTrack(MediaStreamSubtitleTrack.INDEX_NONE)
				} else {
					entry.selectedSubtitleStreamIndex = null
					entry.subtitleStreamIndexPicked = null
				}
			}
		}
	}

	private val reportStalled = Runnable {
		// The viewer is told why it stands still, and it goes on by itself.
		if (connectionRetry.state != ConnectionState.CONNECTED) return@Runnable

		Timber.w("Still buffering after $stallTimeout with playback requested, reporting it as paused")
		listener?.onPlayStateChange(PlayState.PAUSED)
	}

	private val assHandler by lazy {
		AssHandler(AssRenderType.OVERLAY_OPEN_GL)
	}

	private val trackSelector by lazy { PassthroughFirstTrackSelector(context) }

	@VisibleForTesting
	internal val exoPlayer by lazy {
		val dataSourceFactory = DefaultDataSource.Factory(
			context,
			exoPlayerOptions.baseDataSourceFactory,
		)
		val extractorsFactory = DefaultExtractorsFactory().apply {
			val isLowRamDevice = context.getSystemService<ActivityManager>()?.isLowRamDevice == true
			setTsExtractorTimestampSearchBytes(
				when (isLowRamDevice) {
					true -> TS_SEARCH_BYTES_LM
					false -> TS_SEARCH_BYTES_HM
				}
			)
			setConstantBitrateSeekingEnabled(true)
			setConstantBitrateSeekingAlwaysEnabled(true)
		}

		val mediaSourceFactory = if (exoPlayerOptions.enableLibass) {
			val assSubtitleParserFactory = AssSubtitleParserFactory(assHandler)
			val assExtractorsFactory = extractorsFactory.withAssMkvSupport(assSubtitleParserFactory, assHandler)
			DefaultMediaSourceFactory(dataSourceFactory, assExtractorsFactory).apply {
				setSubtitleParserFactory(assSubtitleParserFactory)
			}
		} else DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)

		val renderersFactory = object : DefaultRenderersFactory(context) {
			// A new Dolby Vision profile 7 decoder gets the enhancement layer only from that layer's
			// own start: NVIDIA's decoder crashed on every resume of a file whose layers start apart.
			override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory =
				DolbyVisionElJoinAdapterFactory(super.getCodecAdapterFactory())

			@Suppress("DEPRECATION")
			override fun buildAudioSink(
				context: Context,
				enableFloatOutput: Boolean,
				enableAudioOutputPlaybackParams: Boolean,
			): AudioSink? {
				// Amlogic boxes: TrueHD is packed into MAT here, since the box's own encoder drops out at splices.
				// Every other device builds exactly the sink it always had.
				val sink = if (TrueHdMatOutput.isAmlogic()) {
					val matOutput = TrueHdMatOutput()
					TrueHdMatAudioSink(
						DefaultAudioSink.Builder(context)
							.setEnableFloatOutput(enableFloatOutput)
							.setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
							.setAudioOutputProvider(matOutput.provider(context))
							.build(),
						matOutput,
						silences = TrueHdMatAudioSink.loadSilences(context),
					)
				} else {
					super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParams)
				}
				val formatSink = when {
					sink == null || exoPlayerOptions.dtsHdOutput == DtsHdOutput.FULL -> sink
					else -> DtsCoreAudioSink(sink, exoPlayerOptions.dtsHdOutput, DtsHdFallback(context))
				}
				// Outermost, so every sink below it is covered: music after a passthrough film (task 211).
				return formatSink?.let { IdleAttributesAudioSink(audioSinkWrapper(it)) }
			}
		}.apply {
			setEnableDecoderFallback(true)
			setExtensionRendererMode(
				when (exoPlayerOptions.preferFfmpeg) {
					true -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
					false -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
				}
			)
		}.let { renderersFactory ->
			if (exoPlayerOptions.enableLibass) AssRenderersFactory(assHandler, renderersFactory)
			else renderersFactory
		}

		val loadControl = DefaultLoadControl.Builder()
			.setBufferDurationsMs(
				exoPlayerOptions.minBufferDuration?.inWholeMilliseconds?.toInt() ?: DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
				exoPlayerOptions.maxBufferDuration?.inWholeMilliseconds?.toInt() ?: DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
				exoPlayerOptions.bufferForPlaybackDuration?.inWholeMilliseconds?.toInt() ?: DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
				exoPlayerOptions.bufferForPlaybackAfterRebufferDuration?.inWholeMilliseconds?.toInt() ?: DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
			)
			.build()

		ExoPlayer.Builder(context)
			.setLoadControl(loadControl)
			.setRenderersFactory(renderersFactory)
			.setTrackSelector(trackSelector.apply {
				setParameters(buildUponParameters().applyPlayerDefaults())
			})
			.setMediaSourceFactory(mediaSourceFactory)
			.setPauseAtEndOfMediaItems(true)
			.build()
			.also { player ->
				player.addListener(PlayerListener())
				player.addAnalyticsListener(LoadErrorListener())

				if (exoPlayerOptions.enableDebugLogging) {
					player.addAnalyticsListener(EventLogger())
				}

				if (exoPlayerOptions.enableLibass) {
					assHandler.init(player)
				}
			}
	}

	private inner class LoadErrorListener : AnalyticsListener {
		override fun onLoadError(
			eventTime: AnalyticsListener.EventTime,
			loadEventInfo: LoadEventInfo,
			mediaLoadData: MediaLoadData,
			error: IOException,
			wasCanceled: Boolean,
		) {
			// The next item is loaded ahead, and its trouble is not that of the one playing.
			if (eventTime.windowIndex != exoPlayer.currentMediaItemIndex || !error.isNetworkFault()) return

			loadFailedAt = exoPlayer.bufferedPosition
			checkConnection()
		}
	}

	inner class PlayerListener : Player.Listener {
		override fun onIsPlayingChanged(isPlaying: Boolean) {
			// Every path below decides afresh whether playback is stalled, so drop the pending verdict
			// from the previous one before arming a new one.
			stallHandler.removeCallbacks(reportStalled)
			if (isPlaying) {
				hasPlayedCurrentStream = true
				// Playing again, so the player's own position is the truthful one once more.
				stoppedPosition = null
				connectionRetry.reset()
				loadFailedAt = null

				// A stream being played again is not one the player has left, and repeating an
				// entry does exactly that: the end is read as it ends, and playback then carries on
				// in the same stream. Left in place, the next report about it would say it ended
				// however long ago rather than where the viewer is now.
				if (endedStream?.first == currentStream?.identifier) endedStream = null
			}

			// Each attempt buffers and fails again. Told as it happens, the controls would flicker and the
			// server be sent a start and a stop every time, so it stays the failure it is until it plays.
			if (connectionRetry.hasFailed) {
				if (exoPlayer.playbackState != Player.STATE_ENDED) return
				connectionRetry.reset()
			}
			checkConnection()

			val state = when {
				isPlaying -> PlayState.PLAYING

				exoPlayer.playbackState == Player.STATE_IDLE || exoPlayer.playbackState == Player.STATE_ENDED -> PlayState.STOPPED

				// Waiting for data is not the same as being stopped, and the difference shows:
				// a pause icon is flashed over the picture and the controls come up and stay,
				// every time playback has to buffer. Loading the next entry buffers, which is
				// why taking the next up card's offer looked like it paused first.
				//
				// The intent to play is what separates the two. Anything that really did stop
				// playback clears it, so a genuine pause and a loss of audio focus both still
				// report as paused.
				exoPlayer.playbackState == Player.STATE_BUFFERING && exoPlayer.playWhenReady -> {
					if (hasPlayedCurrentStream) stallHandler.postDelayed(reportStalled, stallTimeout.inWholeMilliseconds)
					PlayState.PLAYING
				}

				else -> PlayState.PAUSED
			}
			listener?.onPlayStateChange(state)
		}

		override fun onPlayerError(error: PlaybackException) {
			stallHandler.removeCallbacks(reportStalled)

			// After a stop the playlist is empty, and a track reselection the TV triggers as its audio
			// output goes away (every stop and power-off on the Bravia) makes media3 fail on the missing
			// playing period. Nothing is playing, so it is no playback's error: reported, it sent a
			// second stop to the server. The next play prepares the player again either way.
			if (currentStream == null) {
				Timber.w(error, "Player error with nothing playing, ignored (${error.errorCodeName})")
				return
			}

			Timber.w(error, "Playback failed (${error.errorCodeName})")
			if (!connectionRetry.hasFailed) listener?.onPlayStateChange(PlayState.ERROR)

			// media3 raises a timeout of its own on a player that buffers for too long. During the wait that
			// is still the missing network, and must not take the warning away.
			val isStillWaiting = connectionRetry.state != ConnectionState.CONNECTED && error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT
			if ((error.isNetworkFault() || isStillWaiting) && exoPlayer.playWhenReady) connectionRetry.failed() else connectionRetry.reset()

			// A container the extractor will not read is a property of the file, so retrying it as
			// is cannot help, while the server's own conversion reads it fine. Measured: a film whose
			// subtitle tracks were zlib compressed, which media3's Matroska extractor rejects outright
			// whichever tracks are selected, died ~60 ms into every start.
			val stream = currentStream
			if (stream != null && error.errorCode in containerRejections) listener?.onMediaStreamUnplayable(stream)
		}

		override fun onVideoSizeChanged(size: VideoSize) {
			if (size != VideoSize.UNKNOWN) {
				listener?.onVideoSizeChange(size.width, size.height)
			}
		}

		override fun onCues(cueGroup: CueGroup) {
			subtitleView?.setCues(cueGroup.cues)
		}

		override fun onPlaybackStateChanged(playbackState: Int) {
			onIsPlayingChanged(exoPlayer.isPlaying)
		}

		override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
			if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
				// The player pauses itself at the end of an item and says so in a message to this
				// thread. A stop that got in first (Back in the last moment of an episode) has
				// already taken the final position and nothing is playing: there is no end to report.
				val stream = currentStream
				if (stream == null) {
					Timber.w("End of an item reported with nothing playing, ignored")
					return
				}

				// Read before anything is told the entry ended, because what they do about it is
				// advance the queue, and the player's position answers for the next entry from the
				// moment it does.
				endedStream = stream.identifier to exoPlayer.currentPosition.milliseconds

				listener?.onMediaStreamEnd(stream)
			} else if (playWhenReady) {
				checkConnection()
			} else if (connectionRetry.state != ConnectionState.CONNECTED) {
				// Paused, left, or another app took the sound: it must not start again by itself.
				connectionRetry.reset()
				listener?.onPlayStateChange(PlayState.PAUSED)
			}
		}

		override fun onTracksChanged(tracks: Tracks) = applyPendingTrackSelection(tracks)

		override fun onAudioSessionIdChanged(audioSessionId: Int) {
			audioPipeline.setAudioSessionId(audioSessionId)
		}

		override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
			val queueEntry = mediaItem?.localConfiguration?.tag as? QueueEntry
			audioPipeline.normalizationGain = queueEntry?.normalizationGain

			// The next item is prepared behind the playing one, so moving to it changes no timeline.
			refreshDuration()
		}

		override fun onTimelineChanged(timeline: Timeline, reason: Int) = refreshDuration()

		override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
			if (reason == Player.DISCONTINUITY_REASON_SEEK) loadFailedAt = null
			timedEventState.onSeek(oldPosition.positionMs.milliseconds, newPosition.positionMs.milliseconds, lastKnownDuration ?: Duration.ZERO)
		}
	}

	/** The duration of the current item, read again whenever the current item or its timeline changes. */
	private fun refreshDuration() {
		val duration = exoPlayer.duration.takeUnless { it == C.TIME_UNSET }?.milliseconds
		if (duration == lastKnownDuration) return
		timedEventState.onDurationChange(exoPlayer, duration)
		lastKnownDuration = duration
	}

	override fun supportsStream(
		stream: MediaStream
	): PlaySupportReport = exoPlayer.getPlaySupportReport(stream.toFormats())

	override fun setSurfaceView(surfaceView: PlayerSurfaceView?) {
		exoPlayer.setVideoSurfaceView(surfaceView?.surface)
	}

	override fun setSubtitleView(surfaceView: PlayerSubtitleView?) {
		if (surfaceView != null) {
			if (subtitleView == null) {
				subtitleView = SubtitleView(surfaceView.context).apply {
					surfaceView.appearance?.let { applyAppearance(it) }

					if (exoPlayerOptions.enableLibass) {
						addView(AssSubtitleView(surfaceView.context, assHandler))
					}
				}
			}

			surfaceView.addView(subtitleView)
		} else {
			(subtitleView?.parent as? ViewGroup)?.removeView(subtitleView)
			subtitleView = null
		}
	}

	private fun SubtitleView.applyAppearance(appearance: SubtitleAppearance) {
		setStyle(
			CaptionStyleCompat(
				appearance.textColor,
				appearance.backgroundColor,
				Color.TRANSPARENT,
				if (appearance.outlineColor.alpha == 0) CaptionStyleCompat.EDGE_TYPE_NONE else CaptionStyleCompat.EDGE_TYPE_OUTLINE,
				appearance.outlineColor,
				TypefaceCompat.create(context, Typeface.DEFAULT, appearance.textWeight, false),
			)
		)
		setFractionalTextSize(appearance.textSizeFraction)
		setBottomPaddingFraction(appearance.bottomPaddingFraction)
	}

	override fun prepareItem(item: QueueEntry) {
		addMediaItem(item)

		// Instruct exoplayer to prepare
		exoPlayer.prepare()
	}

	private fun addMediaItem(item: QueueEntry) {
		val stream = requireNotNull(item.mediaStream)
		val mediaItem = MediaItem.Builder().apply {
			setTag(item)
			setMediaId(stream.hashCode().toString())
			setUri(stream.url)
		}.build()

		// Remove any excessive items from the start
		while (exoPlayer.mediaItemCount > MEDIA_ITEM_COUNT_MAX - 1) exoPlayer.removeMediaItem(0)

		// Add new item to the end of the media item list
		exoPlayer.addMediaItem(mediaItem)
	}

	override fun playItem(item: QueueEntry, startPosition: Duration) {
		val stream = requireNotNull(item.mediaStream)
		if (currentStream == stream) return

		// The stream being replaced stops being the one the player's position answers for as soon
		// as the seek below happens, so take where it reached while it still is. Skipped when its
		// end was already read, which is the more accurate of the two.
		currentStream?.let { previous ->
			if (endedStream?.first != previous.identifier) {
				endedStream = previous.identifier to exoPlayer.currentPosition.milliseconds
			}
		}

		// A new stream for the same entry is what a converted one waits for; another entry ends the wait.
		if (currentStream?.queueEntry !== item) connectionRetry.reset()
		loadFailedAt = null

		currentStream = stream
		hasPlayedCurrentStream = false
		trackSelector.forgetAudioPick()

		// Where the previous stream was stopped says nothing about this one. Left in place, the
		// position reported while this stream opens - its start, and its stop if it fails before a
		// frame - was the previous item's: every try of a film that would not start was reported
		// stopped at the minute an unrelated episode had been left at.
		stoppedPosition = null

		// Track overrides belong to the stream they were chosen for, and the player keeps them
		// across items, so drop them before playing a different one.
		exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
			.clearOverridesOfType(C.TRACK_TYPE_AUDIO)
			.clearOverridesOfType(C.TRACK_TYPE_TEXT)
			.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
			// The language carried over from an earlier entry, for when the carried track cannot be
			// selected by identity below. Without one, the language of the track the server picked
			// from the user's audio language setting: the file's default flag ranks below it, so a
			// film whose default track is a dub still starts in the user's language. Set on every
			// item so a stale one never lingers.
			// Never blank: that would fit the language of every track.
			.setPreferredAudioLanguage((item.preferredAudioLanguage ?: stream.defaultAudioLanguage)?.ifBlank { null })
			.build()

		// Clearing the overrides also drops the tracks chosen for this entry when its stream was
		// resolved again (another track change, a profile change). Put them back once the new
		// stream's tracks are known.
		// Without a choice of the user's, the subtitle the server picked from their subtitle settings:
		// left to the player, a subtitle flagged default in the file shows whatever its language.
		pendingTrackSelection = PendingTrackSelection(
			stream,
			item.selectedAudioStreamIndex,
			item.shownSubtitleStreamIndex,
		)

		var preparedItemIndex = (0 until exoPlayer.mediaItemCount).firstOrNull { index ->
			exoPlayer.getMediaItemAt(index).mediaId == stream.hashCode().toString()
		}

		// Add the item now if it doesn't exist yet. Prepared only after the seek below: preparing
		// first loads whichever item is current, which is the one being left, not this one.
		if (preparedItemIndex == null) {
			addMediaItem(item)
			preparedItemIndex = exoPlayer.mediaItemCount - 1
		}

		// Seek to prepared media item. A start position is applied here, in the same seek that
		// selects the item, so playback begins there instead of at zero. The adjacent-item shorthand
		// is skipped in that case because it cannot carry a position.
		if (startPosition > Duration.ZERO) {
			exoPlayer.seekTo(preparedItemIndex, startPosition.inWholeMilliseconds)
		} else when (preparedItemIndex) {
			exoPlayer.currentMediaItemIndex - 1 -> exoPlayer.seekToPreviousMediaItem()
			exoPlayer.currentMediaItemIndex + 1 -> exoPlayer.seekToNextMediaItem()
			exoPlayer.currentMediaItemIndex -> Unit
			else -> exoPlayer.seekTo(preparedItemIndex, 0)
		}

		// Idle after a stop or an error, and only then; an item queued up behind a playing one is
		// already prepared along with it.
		if (exoPlayer.playbackState == Player.STATE_IDLE) exoPlayer.prepare()

		// Update audio attributes
		val contentType = when (item.mediaType) {
			MediaType.Video -> C.AUDIO_CONTENT_TYPE_MOVIE
			MediaType.Audio -> C.AUDIO_CONTENT_TYPE_MUSIC
			MediaType.Unknown -> C.AUDIO_CONTENT_TYPE_UNKNOWN
		}

		audioAttributeState.updateAudioAttributes(
			builder = {
				setContentType(contentType)
				setUsage(C.USAGE_MEDIA)
			},
			onChange = { audioAttributes ->
				exoPlayer.setAudioAttributes(audioAttributes, true)
			}
		)

		// An item prepared ahead may already have its tracks, and then no change is announced.
		applyPendingTrackSelection(exoPlayer.currentTracks)

		// Enjoy!
		Timber.i("Playing ${item.mediaStream?.url}")
		exoPlayer.play()
	}

	override fun selectAudioTrack(index: Int): Boolean {
		val tracks = currentStream?.tracks.orEmpty().filterIsInstance<MediaStreamAudioTrack>()

		val group = findTrackGroup<MediaStreamAudioTrack>(
			trackType = C.TRACK_TYPE_AUDIO,
			index = index,
			mediaSourceTracks = tracks,
			discriminators = listOf(
				{ track, format -> format.sampleMimeType == getFfmpegAudioMimeType(track.codec) },
				sameTitle(),
			),
		) ?: return false

		exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
			.setOverrideForType(TrackSelectionOverride(group, 0))
			.build()

		// Switching the audio track mid-stream creates a new audio output without a flush. On the
		// Chromecast's DD+ passthrough the new output reported the old one's played time as its own
		// ("startup glitch", +22 s at 22 s in), the clock jumped 12 s past the buffered video and
		// playback stayed stuck until the next seek. Seeking to where playback is gives the new
		// output the same clean start a seek does.
		val state = exoPlayer.playbackState
		val started = state == Player.STATE_READY || state == Player.STATE_BUFFERING
		if (started && exoPlayer.isCurrentMediaItemSeekable) exoPlayer.seekTo(exoPlayer.currentPosition)

		Timber.i("Selected audio track $index client side (${group.getFormat(0).language}, ${group.getFormat(0).sampleMimeType})")
		return true
	}

	override fun selectSubtitleTrack(index: Int): Boolean {
		// Only the tracks inside the container reach the player. The media source lists external
		// subtitles alongside them, and counting those against the container made every file that
		// has one refuse client-side selection - including turning subtitles off.
		val embedded = currentStream?.tracks.orEmpty()
			.filterIsInstance<MediaStreamSubtitleTrack>()
			.filterNot { it.isExternal }

		if (index == MediaStreamSubtitleTrack.INDEX_NONE) {
			if (!isDirectPlay()) return false
			if (!containerMatchesMediaSource(C.TRACK_TYPE_TEXT, embedded.size)) return false

			exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
				.clearOverridesOfType(C.TRACK_TYPE_TEXT)
				.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
				.build()

			Timber.i("Disabled subtitles client side")
			return true
		}

		// An external track is not in the container at all, so there is nothing to select. Say so
		// here rather than letting the matcher report it as an ambiguity it is not.
		val isExternal = currentStream?.tracks.orEmpty()
			.filterIsInstance<MediaStreamSubtitleTrack>()
			.any { it.index == index && it.isExternal }

		if (isExternal) {
			Timber.d("Cannot select subtitle track $index client side: it lives outside the container")
			return false
		}

		val group = findTrackGroup<MediaStreamSubtitleTrack>(
			trackType = C.TRACK_TYPE_TEXT,
			index = index,
			mediaSourceTracks = embedded,
			discriminators = listOf(
				{ track, format -> format.sampleMimeType == getFfmpegSubtitleMimeType(track.codec) },
				sameTitle(),
				// Several tracks of one language is the normal case for subtitles - a forced
				// track beside a full one, or SDH beside plain - so the flags the container
				// carries are what tells them apart once the codec cannot.
				{ track, format -> format.hasSelectionFlag(C.SELECTION_FLAG_FORCED) == track.isForced },
				{ track, format -> format.hasSelectionFlag(C.SELECTION_FLAG_DEFAULT) == track.isDefault },
			),
		) ?: return false

		exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
			.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
			.setOverrideForType(TrackSelectionOverride(group, 0))
			.build()

		Timber.i("Selected subtitle track $index client side (${group.getFormat(0).language})")
		return true
	}

	/**
	 * Whether the container being played holds [mediaSourceTrackCount] tracks of [trackType],
	 * meaning a track can be picked without resolving the stream again.
	 *
	 * A differing count means the stream is not the one the media source describes - a transcode
	 * collapses the tracks to the single one it baked in - and is the signal to leave the change to
	 * the caller instead of guessing. The count passed in must only cover tracks that can reach the
	 * player, which for subtitles excludes the external ones.
	 */
	private fun containerMatchesMediaSource(trackType: Int, mediaSourceTrackCount: Int): Boolean {
		val groups = exoPlayer.currentTracks.groups.count { it.type == trackType }

		if (groups != mediaSourceTrackCount) {
			Timber.d(
				"Cannot select tracks of type $trackType client side: $mediaSourceTrackCount in the " +
					"media source but $groups in the container"
			)
			return false
		}

		return true
	}

	/**
	 * Only a direct-played file carries the tracks its media source lists. A remux or transcode
	 * holds what the server chose to put in it, which can include an external subtitle delivered
	 * in the HLS manifest, so a matching count there is a coincidence and not proof the groups
	 * line up. Those streams switch tracks by resolving again.
	 */
	private fun isDirectPlay(): Boolean {
		val method = currentStream?.conversionMethod
		if (method != MediaConversionMethod.None) {
			Timber.d("Cannot select tracks client side on a $method stream")
			return false
		}

		return true
	}

	/**
	 * Whether this format carries one of the container's selection flags, such as
	 * [C.SELECTION_FLAG_FORCED].
	 */
	private fun Format.hasSelectionFlag(flag: Int) = (selectionFlags and flag) != 0

	/**
	 * Find the track group holding the track the media source lists at [index], or null when the
	 * two cannot be matched up with certainty.
	 *
	 * Matching is by identity, not by position. The container was assumed to expose its tracks in
	 * the order the media source lists them, and it does not: resolving the stream again can hand
	 * back a differently ordered list, so the same index selected a different language depending on
	 * what had happened earlier in the session.
	 *
	 * @see matchTrackFormat
	 */
	private fun <T : MediaStreamTrack> findTrackGroup(
		trackType: Int,
		index: Int,
		mediaSourceTracks: List<T>,
		discriminators: List<TrackDiscriminator<T>>,
	): TrackGroup? {
		if (!isDirectPlay()) return null
		if (!containerMatchesMediaSource(trackType, mediaSourceTracks.size)) return null

		val track = mediaSourceTracks.firstOrNull { it.index == index }

		if (track == null) {
			Timber.d("Cannot select track $index client side: the media source does not list it")
			return null
		}

		val groups = exoPlayer.currentTracks.groups.filter { it.type == trackType }
		val group = matchTrackFormat(track, groups.map { it.getTrackFormat(0) }, discriminators)?.let(groups::get)

		if (group == null) {
			Timber.d(
				"Cannot select track $index client side: no single one of ${groups.size} groups in " +
					"the container is a match for language ${track.language}, codec ${track.codec} " +
					"and title ${track.name}"
			)
			return null
		}

		if (!group.isSupported) {
			Timber.d("Cannot select track $index client side: the player cannot decode ${group.getTrackFormat(0).sampleMimeType}")
			return null
		}

		return group.mediaTrackGroup
	}

	override fun play() {
		// Pressed while there is no connection: try now, and for the whole time again.
		// Also during a try: one can hang for longer than the wait had left.
		val isStoppedByNetwork = exoPlayer.playbackState == Player.STATE_IDLE && exoPlayer.playerError?.isNetworkFault() == true
		if (currentStream != null && (connectionRetry.hasFailed || isStoppedByNetwork)) {
			listener?.onPlayStateChange(PlayState.ERROR)
			connectionRetry.restart()
		}

		playAgain()
	}

	private fun playAgain() {
		// If the item has ended, revert first so the item will start over again
		if (exoPlayer.playbackState == Player.STATE_ENDED) exoPlayer.seekTo(0)

		// An error leaves the player idle, and play() alone does nothing there. The controls offer
		// play as the action for a failed item — pressing it did nothing at all, which is a dead
		// end on exactly the titles most likely to fail, and leaves restarting playback from the
		// beginning as the only way out. Preparing again retries from the current position.
		if (exoPlayer.playbackState == Player.STATE_IDLE) {
			// A conversion that failed once never answers that session again: preparing the same
			// address only brings back the wait.
			val stream = currentStream
			if (stream != null && exoPlayer.playerError != null && stream.conversionMethod != MediaConversionMethod.None) {
				listener?.onMediaStreamExpired(stream)
				return
			}

			Timber.i("Play requested while idle, preparing again to retry")
			exoPlayer.prepare()
		}

		exoPlayer.play()
	}

	override fun pause() {
		exoPlayer.pause()
	}

	override fun stop() {
		stallHandler.removeCallbacks(reportStalled)
		connectionRetry.reset()
		loadFailedAt = null

		// The player says nothing when it was idle already, after a failure.
		val wasIdle = currentStream != null && exoPlayer.playbackState == Player.STATE_IDLE

		// Read before stopping, so a stop cannot be what loses it. Everything that asks where the
		// viewer got to asks after the player has stopped: the media session, and the report that
		// tells the server where to resume from.
		//
		// This does NOT close the whole gap. Measured on a Chromecast: 795128 ms sampled a second
		// before leaving the player, 781371 ms reported afterwards even with this in place, and the
		// server stored the same 13:01 - so about fourteen seconds are already gone by the time
		// stop() is called, and the fallback happens earlier, most likely at the pause that
		// precedes it. Always behind, never ahead, so the cost is re-watching a few seconds rather
		// than losing them. Settling it needs the position logged at each transition in a debug
		// build.
		// Only while a stream is current. Stopping is asked twice - the player state stops, then the
		// queue it clears stops again - and the second time the items are gone and the position
		// reads 0, which would overwrite the one taken here.
		currentStream?.let { stream ->
			val position = exoPlayer.currentPosition.milliseconds
			stoppedPosition = position
			endedStream = stream.identifier to position
		}

		exoPlayer.stop()
		// The player outlives playback, and stop keeps its media items. The next play then
		// prepared with the item stopped here still current, so it fetched that item's stream
		// again before its own - on every play, and fatally when that request was refused: the
		// error was taken as the new item's and it never started.
		exoPlayer.clearMediaItems()
		currentStream = null
		hasPlayedCurrentStream = false
		if (wasIdle) listener?.onPlayStateChange(PlayState.STOPPED)
	}

	override fun seekTo(position: Duration) {
		if (!exoPlayer.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) || !exoPlayer.isCurrentMediaItemSeekable) {
			Timber.w("Trying to seek but ExoPlayer doesn't support it for the current item")
		}

		// The seek is now where playback is, so a position remembered from a stop is stale.
		stoppedPosition = null

		exoPlayer.seekTo(position.inWholeMilliseconds)
	}

	override fun setScrubbing(scrubbing: Boolean) {
		exoPlayer.isScrubbingModeEnabled = scrubbing
	}

	override fun setSpeed(speed: Float) {
		if (!exoPlayer.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) {
			Timber.w("Trying to change speed but ExoPlayer doesn't support it for the current item")
		}

		exoPlayer.setPlaybackSpeed(speed)
	}

	override fun getFinalPosition(stream: MediaStream): Duration? =
		endedStream?.takeIf { (identifier, _) -> identifier == stream.identifier }?.second

	override fun getPositionInfo(): PositionInfo = PositionInfo(
		active = stoppedPosition ?: exoPlayer.currentPosition.milliseconds,
		buffer = exoPlayer.bufferedPosition.milliseconds,
		duration = lastKnownDuration ?: Duration.ZERO,
	)

	override fun setTimedEvents(timedEvents: List<TimedEvent>) {
		timedEventState.setTimedEvents(exoPlayer, timedEvents)
	}
}
