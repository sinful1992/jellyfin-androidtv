package org.jellyfin.androidtv.ui.composable

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jellyfin.playback.core.PlaybackManager
import org.jellyfin.playback.core.model.PlayState
import org.jellyfin.playback.core.model.PositionInfo
import org.jellyfin.playback.core.queue.queue
import org.koin.compose.koinInject
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Composable
fun rememberQueueEntry(
	playbackManager: PlaybackManager = koinInject(),
) = remember(playbackManager) {
	playbackManager.queue.entry
}.collectAsState()

/** How soon a skip made while paused shows in the time. */
private val PausedPositionInterval = 250.milliseconds

@Composable
fun rememberPlayerPositionInfo(
	playbackManager: PlaybackManager = koinInject(),
	precision: Duration = 1.seconds
): MutableState<PositionInfo> {
	val playState by playbackManager.state.playState.collectAsState()

	val positionInfo = remember(playbackManager) { mutableStateOf(playbackManager.state.positionInfo) }

	LaunchedEffect(playbackManager, playState, precision) {
		val precisionMs = precision.inWholeMilliseconds.coerceAtLeast(1)

		while (true) {
			positionInfo.value = playbackManager.state.positionInfo

			when (playState) {
				PlayState.PLAYING -> delay(precisionMs - (positionInfo.value.active.inWholeMilliseconds % precisionMs))
				// The position is not reactive and a seek leaves the player paused or without
				// a connection, so it has to be looked at. An unchanged one redraws nothing.
				PlayState.PAUSED, PlayState.ERROR -> delay(precision.coerceIn(1.milliseconds, PausedPositionInterval))
				else -> break
			}
		}
	}

	return positionInfo
}

@Composable
fun rememberPlayerProgress(
	playbackManager: PlaybackManager = koinInject(),
): State<Float> {
	val playState by playbackManager.state.playState.collectAsState()
	val active = playbackManager.state.positionInfo.active
	val duration = playbackManager.state.positionInfo.duration

	return rememberPlayerProgress(
		playing = playState == PlayState.PLAYING,
		active = active,
		duration = duration,
	)
}

@Composable
fun rememberPlayerProgress(
	playing: Boolean,
	active: Duration,
	duration: Duration,
): State<Float> {
	val animatable = remember { Animatable(0f, 0f) }

	LaunchedEffect(playing, duration) {
		val activeMs = active.inWholeMilliseconds.toFloat()
		val durationMs = duration.inWholeMilliseconds.toFloat()

		if (active == Duration.ZERO) animatable.snapTo(0f)
		else animatable.snapTo((activeMs / durationMs).coerceIn(0f, 1f))

		if (playing) withContext(FixedMotionDurationScale) {
			animatable.animateTo(
				targetValue = 1f,
				animationSpec = tween(
					durationMillis = (durationMs - activeMs).roundToInt(),
					easing = LinearEasing,
				)
			)
		}
	}

	return animatable.asState()
}

/** How many steps a stepped progress bar is split into; about one per pixel of a full-width bar. */
private const val ProgressSteps = 1000
private val MinProgressStep = 50.milliseconds
private val MaxProgressStep = 1.seconds

/**
 * Progress for a bar that only has to move when the move can be seen.
 *
 * [rememberPlayerProgress] animates, which draws a new frame on every vsync for as long as it runs.
 * On a long video a full-width bar moves less than a pixel a second, so this re-reads the position
 * once per step instead: a thousandth of the duration, held between [MinProgressStep] and
 * [MaxProgressStep]. Reading the position rather than extrapolating it also means a seek or a stall
 * shows up on the next step on its own. Changing [resyncKey] re-reads it at once. While paused it is
 * looked at as often as the time next to the bar, for a skip that does not come from the bar itself.
 */
@Composable
fun rememberSteppedPlayerProgress(
	playbackManager: PlaybackManager,
	playState: PlayState,
	resyncKey: Any? = null,
): State<Float> {
	val progress = remember { mutableFloatStateOf(0f) }

	LaunchedEffect(playbackManager, playState, resyncKey) {
		while (true) {
			val positionInfo = playbackManager.state.positionInfo
			val durationMs = positionInfo.duration.inWholeMilliseconds
			progress.floatValue = when {
				durationMs <= 0 -> 0f
				else -> (positionInfo.active.inWholeMilliseconds.toFloat() / durationMs).coerceIn(0f, 1f)
			}

			when (playState) {
				PlayState.PLAYING -> delay((positionInfo.duration / ProgressSteps).coerceIn(MinProgressStep, MaxProgressStep))
				PlayState.PAUSED, PlayState.ERROR -> delay(PausedPositionInterval)
				else -> break
			}
		}
	}

	return progress
}
