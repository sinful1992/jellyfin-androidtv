package org.jellyfin.androidtv.ui.player.video

import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.compose.content
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.ui.base.BaseScreen
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationAction
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.playback.VideoQueueManager
import org.jellyfin.androidtv.ui.playback.rewrite.RewriteMediaManager
import org.jellyfin.androidtv.util.DisplayLinkMonitor
import org.jellyfin.androidtv.util.DisplayModeSwitcher
import org.jellyfin.androidtv.util.LastVideo
import org.jellyfin.androidtv.util.LeaveWhenShown
import org.jellyfin.androidtv.util.PendingStart
import org.jellyfin.androidtv.util.switchThenStart
import org.jellyfin.playback.core.PlaybackEvent
import org.jellyfin.playback.core.PlaybackManager
import org.jellyfin.playback.core.model.PlayState
import org.jellyfin.playback.core.queue.queue
import org.jellyfin.playback.jellyfin.queue.baseItem
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.MediaStreamType
import org.koin.android.ext.android.inject
import timber.log.Timber
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class VideoPlayerFragment : Fragment() {
	companion object {
		const val EXTRA_POSITION: String = "position"

		/** Set in the arguments once the queue went to the player, see [handOver]. */
		const val EXTRA_STARTED: String = "started"

		/** Matches [DisplayModeSwitcher]'s settle: how long a returned HDMI link gets before playback starts. */
		private val PENDING_START_SETTLE = 5.seconds
	}

	private val videoQueueManager by inject<VideoQueueManager>()
	private val playbackManager by inject<PlaybackManager>()
	private val navigationRepository by inject<NavigationRepository>()
	private val api by inject<ApiClient>()
	private val userPreferences by inject<UserPreferences>()
	private val lastVideo by inject<LastVideo>()

	private var displayLinkMonitor: DisplayLinkMonitor? = null
	private var displayModeSwitcher: DisplayModeSwitcher? = null
	private var initialModeSwitch: Deferred<Unit>? = null
	private var playbackStarted = false
	private var unpauseOnResume = true
	private var leaving = false

	private val hdrClipSurface = MutableStateFlow<SurfaceView?>(null)
	private val hdrClip = HdrClip(openPlayer = { openHdrClipPlayer(requireContext(), hdrClipSurface) })
	private val hdrClipStart = HdrClipStart(hdrClip, Build.MODEL, wasHdr10 = { lastVideo.wasHdr10 }, isLeaving = { leaving })

	private val pendingStart = PendingStart()
	private val leaveWhenShown = LeaveWhenShown()
	private var pendingStartJob: Job? = null

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)

		// This page already played, and the system rebuilt it: the queue still begins with the episode that
		// was opened first, at the place it was opened at (task 286). MainActivity shows home instead.
		if (arguments?.getBoolean(EXTRA_STARTED) == true) {
			Log.i("VideoPlayerFragment", "Rebuilt after playback, not starting it again")
			leaving = true
			return
		}

		// Create a queue from the items added to the legacy video queue. The start position travels
		// with the queue so the backend can apply it as it prepares the item.
		val startPosition = arguments?.getInt(EXTRA_POSITION)?.milliseconds ?: Duration.ZERO
		val queueSupplier = RewriteMediaManager.BaseItemQueueSupplier(
			api,
			videoQueueManager.getRemainingVideoQueue(),
			false,
			startPosition,
		)
		Timber.i("Created a queue with ${queueSupplier.items.size} items, starting at $startPosition")
		playbackManager.queue.clear()

		// Switch the display mode before the queue is filled, so the HDMI re-sync is over before the
		// player prepares: the audio track pick reads the HDMI sink's capabilities, and a pick made
		// mid re-sync loses passthrough (TrueHD falls back to AC3 or decode and stays there).
		val switcher = DisplayModeSwitcher(requireActivity(), userPreferences[UserPreferences.refreshRateSwitchingBehavior])
		displayModeSwitcher = switcher
		val firstItem = queueSupplier.items.firstOrNull()
		initialModeSwitch = lifecycleScope.async {
			val started = switchThenStart(
				switch = {
					val item = withVideoStream(firstItem)
					switcher.switchFor(item, beforeSwitch = { hdrClipStart.beforeSwitch(item) })
				},
				isGone = { leaving || hdrClipStart.stopped },
				start = { handOver(queueSupplier) },
			)
			if (!started && !leaving) {
				// Stopped by an HDMI re-sync that outlasted the switch: start when the player is back.
				Timber.i("Player stopped during the display mode switch, starting when it returns")
				pendingStart.hold {
					handOver(queueSupplier)
					// The monitors were held back with the start (see onViewCreated).
					if (view != null && displayLinkMonitor == null) displayLinkMonitor = startDisplayLinkMonitor()
				}
			} else if (!started) {
				Timber.i("Player left during the display mode switch, playback not started")
			}
		}

		awaitPlaybackStart()
		reportPlaybackEvents()

		// Pause player until the initial resume
		playbackManager.state.pause()
	}

	/**
	 * Give the queue to the player. From here on a stop out of sight ends playback for good, because it
	 * clears the queue. The arguments are the destination's own, so they also tell a rebuilt activity.
	 */
	private fun handOver(queueSupplier: RewriteMediaManager.BaseItemQueueSupplier) {
		playbackManager.queue.addSupplier(queueSupplier)
		requireArguments().putBoolean(EXTRA_STARTED, true)
	}

	/** The item with its media streams, fetched when the queue's copy came without them. */
	private suspend fun withVideoStream(item: BaseItemDto?): BaseItemDto? {
		if (item == null) return null
		if (item.mediaStreams?.any { it.type == MediaStreamType.VIDEO } == true) return item
		return try {
			api.userLibraryApi.getItem(item.id).content
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			null
		}
	}

	/**
	 * Tell the user about the things playback passes over in silence.
	 *
	 * An entry with no resolvable stream is skipped, and without this the queue simply jumped an
	 * episode with nothing said - indistinguishable from the episode not being there.
	 *
	 * Collected while started, so a message cannot arrive over whatever replaced the player.
	 */
	private fun reportPlaybackEvents() {
		lifecycleScope.launch {
			lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
				playbackManager.events.collect { event ->
					when (event) {
						is PlaybackEvent.EntryUnplayable -> {
							val name = event.entry.baseItem?.name
							val message = when (name) {
								null -> getString(R.string.msg_cannot_play)
								else -> getString(R.string.msg_skipped_unplayable_item, name)
							}
							Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
						}
					}
				}
			}
		}
	}

	/**
	 * Wait for playback to start, and for the queue to run out afterwards.
	 *
	 * The resume position is no longer applied here. It travels with the queue entry and the
	 * backend applies it as it prepares the item, which is what removed a seek that could be
	 * dropped: this waited for the first PLAYING state on a conflated [kotlinx.coroutines.flow
	 * .StateFlow], buffering reports as PAUSED, and a stream that stalls the instant it starts can
	 * pass through PLAYING before this collector is scheduled — leaving the seek unapplied and the
	 * item playing from its beginning.
	 *
	 * The first PLAYING state is still awaited because it is what tells [onPause] whether a paused
	 * player was paused by the user or has simply not started yet.
	 *
	 * Waiting for the queue to run out is here because nothing else leaves the player when it does
	 * and it would otherwise sit on a black screen.
	 */
	private fun awaitPlaybackStart() {
		lifecycleScope.launch {
			playbackManager.state.playState.first { it == PlayState.PLAYING }
			playbackStarted = true

			// The queue clears its entry when the last one finishes. Stopping the player clears it
			// too, so only act while the player is still the screen being shown.
			playbackManager.queue.entry.first { it == null }
			if (!isResumed) return@launch

			Timber.i("Queue ended, leaving the player")
			leavePlayer()
		}
	}

	/**
	 * Stop playback and return to whatever opened the player. Stopping clears the queue, which is
	 * itself a reason to leave, so this only ever runs once.
	 */
	private fun leavePlayer() {
		if (leaving) return
		leaving = true

		// Another page was opened while this one was hidden (a link from the launcher, search, the music
		// key). It replaces the player by itself, and going back or home now would throw it away (task 286).
		if (!isShownPage()) {
			Log.i("VideoPlayerFragment", "Another page was opened, leaving the navigation alone")
			return
		}

		playbackManager.state.stop()

		if (navigationRepository.canGoBack) navigationRepository.goBack()
		else navigationRepository.reset(Destinations.home)
	}

	/**
	 * Whether navigation still ends at this player. A page opened by a reset is not in the back stack, so
	 * the last action counts too. The arguments are the destination's own bundle, so identity tells pages apart.
	 */
	private fun isShownPage(): Boolean {
		val lastAction = navigationRepository.currentAction.replayCache.lastOrNull()
		return navigationRepository.currentDestination?.arguments === arguments ||
			(lastAction as? NavigationAction.NavigateFragment)?.destination?.arguments === arguments
	}

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?
	) = content {
		BaseScreen {
			VideoPlayerScreen()
			// Over the player, so its controls stay out of sight until the film starts.
			if (hdrClip.active) HdrClipSurface(hdrClipSurface)
		}
	}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)

		viewLifecycleOwner.lifecycleScope.launch {
			initialModeSwitch?.await()
			// A start held back by a long re-sync starts the monitors itself once it runs: started
			// now, mid re-sync, they could close the player before the film ever starts.
			if (!pendingStart.isHeld) displayLinkMonitor = startDisplayLinkMonitor()
		}
	}

	override fun onDestroyView() {
		super.onDestroyView()

		displayLinkMonitor?.stop()
		displayLinkMonitor = null
	}

	/**
	 * Stop playback when the display link drops, which happens when the television is switched off.
	 *
	 * Televisions that keep hotplug detect asserted while powered off produce no display state
	 * change, no hotplug event and no CEC standby message, so playback otherwise continues
	 * indefinitely into a dark room. See [DisplayLinkMonitor] for how that is detected.
	 */
	private fun startDisplayLinkMonitor() = DisplayLinkMonitor(requireContext()) {
		// Release builds plant no Timber tree; this line is what a live capture needs to see.
		Log.i("VideoPlayerFragment", "Display link lost, ending playback (resumed=$isResumed)")

		// Not resumed (TV going off, HDMI re-sync): going back now would build the previous page in a
		// window that is being hidden and is never laid out (task 147 black screen). Playback itself is
		// paused or stopped already; only the navigation waits until the player is shown again.
		leaveWhenShown.linkLost(hidden = !isResumed) { leavePlayer() }
	}.also { it.start(lifecycleScope) }

	override fun onPause() {
		super.onPause()

		// Only resume playback later when it wasn't already paused by the user. Buffering reports as
		// PAUSED too, so being backgrounded mid-rebuffer leaves playback paused until the user
		// presses play again. Playback is also paused by [onCreate] until the initial resume, so the
		// guard only applies once playback has actually started.
		unpauseOnResume = !playbackStarted || playbackManager.state.playState.value == PlayState.PLAYING

		playbackManager.state.pause()
	}

	override fun onResume() {
		super.onResume()

		// The display link dropped while the player was not resumed: leave now that it is back.
		leaveWhenShown.shown { leavePlayer() }

		if (unpauseOnResume) lifecycleScope.launch {
			initialModeSwitch?.await()
			if (isResumed && !leaving) playbackManager.state.unpause()
		}
	}

	override fun onDestroy() {
		super.onDestroy()

		displayModeSwitcher?.reset()
		displayModeSwitcher = null
	}

	override fun onStart() {
		super.onStart()

		// Back in view before the mode switch finished (an HDMI re-sync can stop and restart the
		// activity): let the switch start playback after all.
		hdrClipStart.onStart()

		// Back after the switch finished while stopped: start the queue it held back, once the HDMI
		// link that just came back has settled, so the audio pick does not lose passthrough.
		pendingStartJob?.cancel()
		pendingStartJob = lifecycleScope.launch {
			delay(PENDING_START_SETTLE)
			if (!hdrClipStart.stopped) pendingStart.release(leaving)
		}
	}

	override fun onStop() {
		super.onStop()

		// Leaving the player (Back, or the queue ran out): hand the display back now. onDestroy is
		// only reached once the page is gone from the screen, and the TV kept the film's refresh
		// rate until then (task 176). A stop for an HDMI re-sync or the TV going off is not a removal,
		// so a mode switch in flight is left alone.
		if (isRemoving) displayModeSwitcher?.reset()

		hdrClipStart.onStop(removing = isRemoving)
		pendingStartJob?.cancel()
		pendingStartJob = null

		playbackManager.state.stop()

		// Another app or a TV input took the screen, and the queue is gone with the stop: shown again, this
		// page would be a black player with nothing to play (task 286). Go back to the details page then.
		if (!isRemoving && arguments?.getBoolean(EXTRA_STARTED) == true) {
			leaveWhenShown.linkLost(hidden = true) { leavePlayer() }
		}
	}
}
