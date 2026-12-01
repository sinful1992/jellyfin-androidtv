package org.jellyfin.playback.media3.exoplayer

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink

/**
 * Lets new audio attributes (or session, device, tunneling, output provider) reach an idle sink whose
 * last stream the output no longer takes.
 *
 * media3's DefaultAudioSink keeps the configuration of the last stream after a reset, and new audio
 * attributes make it work out that stream's output again (reconfigureAndFlush), throwing when it
 * can't. Measured on the SK4 Pro (task 211): a DTS-HD episode passed through, the remote's Mute
 * (sent to the soundbar over CEC) while it played, Back, then an album's Play all. Starting music
 * sets music attributes, the sink tried the stopped episode's DTS-HD passthrough again, the output
 * refused it ("Unable to configure passthrough"), and the player failed before the first song: stuck
 * at 0:00, an NPE in ExoPlayerImplInternal after it, until the app was force-stopped.
 *
 * While nothing is configured since the last reset there is no stream to keep playing, and the next
 * stream configures the sink afresh, so that failure is logged and dropped. With a stream configured
 * it is still thrown: the player must hear about an output that stops taking what it plays.
 */
@OptIn(UnstableApi::class)
class IdleAttributesAudioSink(sink: AudioSink) : ForwardingAudioSink(sink) {
	private var idle = true

	override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
		idle = false
		super.configure(audioSinkConfig)
	}

	override fun reset() {
		super.reset()
		idle = true
	}

	override fun setAudioAttributes(audioAttributes: AudioAttributes) =
		idleSafe("audio attributes") { super.setAudioAttributes(audioAttributes) }

	// The same reconfigureAndFlush runs behind each of these in DefaultAudioSink (media3 1.11.1, linus review).
	override fun setAudioSessionId(audioSessionId: Int) =
		idleSafe("audio session") { super.setAudioSessionId(audioSessionId) }

	override fun setVirtualDeviceId(virtualDeviceId: Int) =
		idleSafe("virtual device") { super.setVirtualDeviceId(virtualDeviceId) }

	override fun enableTunnelingV21() = idleSafe("tunneling on") { super.enableTunnelingV21() }

	override fun disableTunneling() = idleSafe("tunneling off") { super.disableTunneling() }

	override fun setAudioOutputProvider(audioOutputProvider: AudioOutputProvider) =
		idleSafe("output provider") { super.setAudioOutputProvider(audioOutputProvider) }

	private inline fun idleSafe(what: String, block: () -> Unit) {
		try {
			block()
		} catch (error: IllegalStateException) {
			if (!idle || error.cause !is AudioSink.ConfigurationException) throw error
			Log.w(TAG, "New $what while idle: the last stream's output is gone, the next stream configures afresh", error)
		}
	}

	private companion object {
		// Log, not Timber: release builds plant no tree, and this is what shows on a TV.
		const val TAG = "IdleAttributesAudioSink"
	}
}
