package org.jellyfin.androidtv.ui.player.video

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.androidtv.R
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** The player behind [HdrClip]: opened when created, on screen once [awaitFirstFrame] returns. */
interface ClipPlayer {
	suspend fun awaitFirstFrame()
	fun release()
}

/**
 * Shows a short black HDR10 clip before the display mode switch of an HDR10 film. See
 * [org.jellyfin.androidtv.util.HdrClipGate] for why.
 *
 * It has a player of its own: the shared one would report the clip to the server and leave the player
 * page when it ends. Whatever goes wrong here, [play] returns and the film starts without the clip.
 *
 * @param openPlayer opens the clip's player. It may wait, but must not suspend after creating it.
 * @param hold how long the clip stays after its first picture. The box needs about 0.5 s (task 277).
 * @param afterClose wait after closing it: the box leaves HDR10 about 1.5 s after a video ends.
 * @param limit longest time for opening and showing the clip. The first picture has to come early
 * enough for the whole [hold]: a shorter one may not reach the box, and would only cost time.
 */
class HdrClip(
	private val openPlayer: suspend () -> ClipPlayer,
	private val hold: Duration = 1.seconds,
	private val afterClose: Duration = 1900.milliseconds,
	private val limit: Duration = 3.seconds,
	private val log: (String) -> Unit = { Log.i("HdrClip", it) },
) {
	/** Whether the clip's surface has to be on screen. */
	var active by mutableStateOf(false)
		private set

	private var running: Job? = null

	/** @return true when the clip was on screen. Only the caller's own cancellation is thrown. */
	suspend fun play(): Boolean = coroutineScope {
		val job = async { show() }
		running = job
		try {
			job.await()
		} catch (e: CancellationException) {
			currentCoroutineContext().ensureActive()
			log("clip cancelled")
			false
		} finally {
			running = null
		}
	}

	/** Close the clip now, for a player that leaves the screen. */
	fun cancel() {
		running?.cancel()
	}

	private suspend fun show(): Boolean {
		var player: ClipPlayer? = null
		var shown = false
		active = true
		log("clip start")
		try {
			val opening = TimeSource.Monotonic.markNow()
			shown = withTimeoutOrNull(limit - hold) {
				val opened = openPlayer()
				player = opened
				opened.awaitFirstFrame()
				true
			} ?: false
			if (shown) {
				log("clip first frame after ${opening.elapsedNow()}, held for $hold")
				delay(hold)
			} else {
				log("clip dropped, no picture after ${opening.elapsedNow()}")
			}
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			log("clip failed: $e")
		} finally {
			runCatching { player?.release() }.onFailure { log("clip release failed: $it") }
			active = false
			log("clip closed")
		}
		if (shown) delay(afterClose)
		return shown
	}
}

/** Full size on purpose: a hidden or tiny video may never reach the HDMI output as HDR10. */
@Composable
fun HdrClipSurface(surface: MutableStateFlow<SurfaceView?>) = AndroidView(
	factory = { context ->
		SurfaceView(context).also { view ->
			view.holder.addCallback(object : SurfaceHolder.Callback {
				override fun surfaceCreated(holder: SurfaceHolder) {
					surface.value = view
				}

				override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

				override fun surfaceDestroyed(holder: SurfaceHolder) {
					surface.value = null
				}
			})
		}
	},
	modifier = Modifier.fillMaxSize(),
)

/** Plays the bundled clip on [surface] once that is on screen. */
suspend fun openHdrClipPlayer(context: Context, surface: MutableStateFlow<SurfaceView?>): ClipPlayer =
	ExoClipPlayer(context, surface.filterNotNull().first())

@OptIn(UnstableApi::class)
private class ExoClipPlayer(context: Context, view: SurfaceView) : ClipPlayer {
	private val firstFrame = CompletableDeferred<Unit>()

	private val player = ExoPlayer.Builder(context).build().apply {
		addListener(object : Player.Listener {
			override fun onRenderedFirstFrame() {
				firstFrame.complete(Unit)
			}

			override fun onPlayerError(error: PlaybackException) {
				firstFrame.completeExceptionally(error)
			}
		})
		setVideoSurfaceView(view)
		setMediaItem(MediaItem.fromUri(hdrClipUri(context)))
		playWhenReady = true
		prepare()
	}

	override suspend fun awaitFirstFrame() = firstFrame.await()

	override fun release() = player.release()
}

private fun hdrClipUri(context: Context): Uri = Uri.Builder()
	.scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
	.authority(context.packageName)
	.appendPath(R.raw.hdr10_black.toString())
	.build()
