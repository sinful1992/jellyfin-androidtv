package org.jellyfin.playback.media3.exoplayer

import android.os.Handler
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import org.jellyfin.playback.core.model.ConnectionState
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Tries a stream again that stopped because the network went away (task 297).
 *
 * On a timer and not on Android's network callbacks: the SK4's Wi-Fi was silent for almost four
 * minutes before Android noticed, and the player had given up three minutes earlier.
 */
internal class ConnectionRetry(
	private val handler: () -> Handler,
	private val retry: () -> Unit,
	private val onChange: (ConnectionState) -> Unit,
) {
	companion object {
		val INTERVAL = 5.seconds

		/** The drop this was made for lasted over four minutes. */
		val LIMIT = 10.minutes
	}

	var state = ConnectionState.CONNECTED
		private set(value) {
			if (field == value) return
			field = value
			onChange(value)
		}

	/** The player gave up on the stream, so what it does until it plays again is only an attempt. */
	var hasFailed = false
		private set

	private var deadline = 0L

	private val tick = object : Runnable {
		override fun run() {
			if (SystemClock.uptimeMillis() >= deadline) {
				state = ConnectionState.LOST
				return
			}
			handler().postDelayed(this, INTERVAL.inWholeMilliseconds)
			retry()
		}
	}

	/** Playback stands still on a failed request that the player is still repeating itself. */
	fun stalled() {
		if (state == ConnectionState.CONNECTED) state = ConnectionState.WAITING
	}

	/** The player gave up. Another failure of the same wait does not extend it. */
	fun failed() {
		if (!hasFailed) restart()
	}

	/** Begin the wait, or begin it again because play was pressed. */
	fun restart() {
		hasFailed = true
		deadline = SystemClock.uptimeMillis() + LIMIT.inWholeMilliseconds
		handler().removeCallbacks(tick)
		handler().postDelayed(tick, INTERVAL.inWholeMilliseconds)
		state = ConnectionState.WAITING
	}

	fun reset() {
		if (hasFailed) handler().removeCallbacks(tick)
		hasFailed = false
		state = ConnectionState.CONNECTED
	}
}

private val networkFaults = setOf(
	PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
	PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
)

/** Whether the server could not be reached, as opposed to an answer or a file that is no good. */
@OptIn(UnstableApi::class)
internal fun Throwable.isNetworkFault() = generateSequence(this) { it.cause }
	.take(10)
	.any { it is DataSourceException && it.reason in networkFaults }
