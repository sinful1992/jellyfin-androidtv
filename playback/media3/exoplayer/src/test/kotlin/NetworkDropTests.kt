package org.jellyfin.playback.media3.exoplayer

import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.test.core.app.ApplicationProvider
import okhttp3.OkHttpClient
import org.jellyfin.playback.core.backend.PlayerBackendEventListener
import org.jellyfin.playback.core.mediastream.MediaConversionMethod
import org.jellyfin.playback.core.mediastream.MediaStreamContainer
import org.jellyfin.playback.core.mediastream.PlayableMediaStream
import org.jellyfin.playback.core.mediastream.mediaStream
import org.jellyfin.playback.core.model.ConnectionState
import org.jellyfin.playback.core.model.PlayState
import org.jellyfin.playback.core.queue.QueueEntry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Task 297: the network goes away during a film. A real player asks a real port: nobody listens on it
 * while the network is "down", and a small server answers with a WAV file once it is back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NetworkDropTests {
	private lateinit var backend: ExoPlayerBackend
	private val connections = mutableListOf<ConnectionState>()
	private val playStates = mutableListOf<PlayState>()
	private val expired = mutableListOf<PlayableMediaStream>()
	private val requests = AtomicInteger()
	private var server: ServerSocket? = null
	private val port = ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { it.localPort }

	@Before
	fun setUp() {
		backend = ExoPlayerBackend(
			ApplicationProvider.getApplicationContext(),
			ExoPlayerOptions(baseDataSourceFactory = DefaultHttpDataSource.Factory()),
		)
		listen()
	}

	private fun listen() {
		backend.setListener(object : PlayerBackendEventListener() {
			override fun onConnectionChange(state: ConnectionState) {
				connections += state
			}

			override fun onPlayStateChange(state: PlayState) {
				playStates += state
			}

			override fun onMediaStreamExpired(mediaStream: PlayableMediaStream) {
				expired += mediaStream
			}
		})
	}

	@After
	fun tearDown() {
		backend.stop()
		server?.close()
	}

	/**
	 * What the SK4 had on 1 January: still connected, and nothing comes any more. Every request gets the
	 * first [bytes] of its answer and then silence. Asked with OkHttp, as the app does.
	 */
	private fun silentNetwork(bytes: Int) {
		val client = OkHttpClient.Builder().readTimeout(300, TimeUnit.MILLISECONDS).build()
		tearDown()
		backend = ExoPlayerBackend(
			ApplicationProvider.getApplicationContext(),
			ExoPlayerOptions(baseDataSourceFactory = OkHttpDataSource.Factory(client)),
		)
		listen()
		silentServer(bytes)
	}

	private fun silentServer(bytes: Int) {
		val socket = ServerSocket(port, 50, InetAddress.getLoopbackAddress()).also { server = it }
		thread(isDaemon = true) {
			val open = mutableListOf<java.net.Socket>()
			while (!socket.isClosed) runCatching {
				val request = socket.accept().also { open += it }
				val reader = request.getInputStream().bufferedReader()
				while (reader.readLine().orEmpty().isNotEmpty()) Unit
				if (bytes > 0) request.getOutputStream().apply {
					write("HTTP/1.1 200 OK\r\nContent-Length: ${wavBytes.size}\r\n\r\n".toByteArray())
					write(wavBytes, 0, bytes)
					flush()
				}
			}
			open.forEach { it.close() }
		}
	}

	private fun goesOnAfterSilence(bytes: Int) {
		silentNetwork(bytes)
		backend.playItem(stream().queueEntry)
		until("the failure") { PlayState.ERROR in playStates }
		pass(20_000)
		assertEquals(ConnectionState.WAITING, connections.last())
		assertEquals(1, playStates.count { it == PlayState.ERROR })
		server?.close()
		networkIsBack()
		until("going on") { connections.last() == ConnectionState.CONNECTED && isLoaded }
	}

	@Test
	fun silenceBeforeTheAnswerIsANetworkFault() = goesOnAfterSilence(0)

	@Test
	fun silenceInTheMiddleOfTheFilmIsANetworkFault() = goesOnAfterSilence(8_000)

	@Test
	fun aPlayerThatCallsItselfStuckKeepsTheWarning() {
		dropped()
		// One jump of ten minutes is a player that buffered all that time
		ShadowLooper.idleMainLooper(ConnectionRetry.LIMIT.inWholeMilliseconds + 10_000, TimeUnit.MILLISECONDS)
		pass(3_000)
		assertEquals(listOf(ConnectionState.WAITING, ConnectionState.LOST), connections)

		networkIsBack()
		backend.play()
		until("loading again") { isLoaded }
	}

	private fun networkIsBack(status: String = "200 OK") {
		val socket = ServerSocket(port, 50, InetAddress.getLoopbackAddress()).also { server = it }
		thread(isDaemon = true) {
			while (!socket.isClosed) runCatching {
				socket.accept().use { client ->
					val reader = client.getInputStream().bufferedReader()
					while (reader.readLine().orEmpty().isNotEmpty()) Unit
					requests.incrementAndGet()
					val body = if (status.startsWith("200")) wavBytes else ByteArray(0)
					client.getOutputStream().apply {
						write("HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
						write(body)
						flush()
					}
				}
			}
		}
	}

	/** 2 seconds of 16-bit mono silence at 8 kHz. */
	private val wavBytes = ByteBuffer.allocate(44 + 32_000).order(ByteOrder.LITTLE_ENDIAN).apply {
		put("RIFF".toByteArray()); putInt(36 + 32_000); put("WAVE".toByteArray())
		put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
		putInt(8000); putInt(16_000); putShort(2); putShort(16)
		put("data".toByteArray()); putInt(32_000)
	}.array()

	private fun stream(
		name: String = "film",
		conversion: MediaConversionMethod = MediaConversionMethod.None,
		entry: QueueEntry = QueueEntry(),
	) = PlayableMediaStream(
		name, conversion, MediaStreamContainer("wav"), emptyList(), entry, "http://127.0.0.1:$port/$name.wav",
	).also { entry.mediaStream = it }

	/** The player's own thread waits on Robolectric's clock, which only this moves. */
	private fun pass(milliseconds: Long) = repeat((milliseconds / 50).toInt()) {
		ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
		Thread.sleep(1)
	}

	private fun until(what: String, condition: () -> Boolean) {
		repeat(2000) {
			if (condition()) return
			ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
			Thread.sleep(2)
		}
		throw AssertionError("$what did not happen: connections $connections, states $playStates, error ${backend.exoPlayer.playerError?.cause}")
	}

	private fun dropped(conversion: MediaConversionMethod = MediaConversionMethod.None): PlayableMediaStream {
		val stream = stream(conversion = conversion)
		backend.playItem(stream.queueEntry)
		until("the failure") { PlayState.ERROR in playStates }
		assertEquals(listOf(ConnectionState.WAITING), connections)
		return stream
	}

	private val isLoaded get() = !backend.exoPlayer.currentTracks.isEmpty && backend.exoPlayer.playerError == null

	@Test
	fun theFilmGoesOnByItselfAtItsPlace() {
		dropped()
		backend.seekTo(1.seconds)
		pass(20_000)
		networkIsBack()
		until("loading again") { isLoaded }
		assertEquals(1000L, backend.exoPlayer.currentPosition)
		assertTrue(backend.exoPlayer.playWhenReady)

		// Robolectric's audio never starts, so the moment it plays is handed over as media3 would
		backend.PlayerListener().onIsPlayingChanged(true)
		assertEquals(listOf(ConnectionState.WAITING, ConnectionState.CONNECTED), connections)
		assertEquals(PlayState.PLAYING, playStates.last())
	}

	@Test
	fun theTriesAreNotToldToTheServer() {
		dropped()
		val before = playStates.toList()
		pass(60_000)
		assertEquals(before, playStates)
		assertEquals(listOf(ConnectionState.WAITING), connections)
	}

	@Test
	fun aPausedFilmStaysPaused() {
		dropped()
		backend.pause()
		pass(1000)
		assertEquals(PlayState.PAUSED, playStates.last())
		assertEquals(ConnectionState.CONNECTED, connections.last())
		networkIsBack()
		pass(30_000)
		assertEquals(0, requests.get())
	}

	@Test
	fun playAfterThatPauseTriesAgain() {
		dropped()
		backend.pause()
		pass(1000)
		backend.play()
		assertEquals(ConnectionState.WAITING, connections.last())
		networkIsBack()
		until("loading again") { isLoaded }
	}

	@Test
	fun aFilmThatWasLeftDoesNotComeBack() {
		dropped()
		backend.stop()
		assertEquals(PlayState.STOPPED, playStates.last())
		assertEquals(ConnectionState.CONNECTED, connections.last())
		networkIsBack()
		pass(30_000)
		assertEquals(0, requests.get())
	}

	@Test
	fun itGivesUpAfterTheLimitAndPlayStartsOver() {
		dropped()
		// In steps, as one jump is a stuck player to media3: see the test for that
		repeat(ConnectionRetry.LIMIT.inWholeSeconds.toInt() + 10) {
			ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
			Thread.sleep(3)
		}
		until("giving up") { connections.last() == ConnectionState.LOST }
		pass(30_000)
		assertEquals(listOf(ConnectionState.WAITING, ConnectionState.LOST), connections)
		networkIsBack()
		pass(30_000)
		assertEquals(0, requests.get())

		backend.play()
		assertEquals(ConnectionState.WAITING, connections.last())
		until("loading again") { isLoaded }
	}

	@Test
	fun okWorksWhenTheLimitPassesDuringATry() {
		dropped()
		// From here a try is not refused but hangs, longer than the limit has left
		silentServer(0)
		var seconds = 0
		while (connections.last() != ConnectionState.LOST && seconds++ < 700) {
			ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
			Thread.sleep(3)
		}
		assertEquals(ConnectionState.LOST, connections.last())
		assertEquals("a try is still running", Player.STATE_BUFFERING, backend.exoPlayer.playbackState)

		backend.play()
		assertEquals(ConnectionState.WAITING, connections.last())
		server?.close()
		networkIsBack()
		until("loading again") { isLoaded }
	}

	@Test
	fun anotherFilmEndsTheWait() {
		dropped()
		networkIsBack()
		val next = stream("next")
		backend.playItem(next.queueEntry)
		assertEquals(ConnectionState.CONNECTED, connections.last())
		until("the next one loading") { isLoaded }
		assertEquals(PlayState.PLAYING, playStates.last())
	}

	@Test
	fun aConvertedFilmIsAskedForUntilItComes() {
		val first = dropped(MediaConversionMethod.Transcode)
		pass(20_000)
		assertTrue("asked ${expired.size} times", expired.size in 2..5)
		assertEquals(setOf(first), expired.toSet())

		// The server answers with a new session for the same entry, which keeps the wait
		networkIsBack()
		backend.playItem(stream("new", MediaConversionMethod.Transcode, first.queueEntry).queueEntry)
		assertEquals(listOf(ConnectionState.WAITING), connections)
		until("the new one loading") { isLoaded }
	}

	@Test
	fun anAnswerThatRefusesIsNotANetworkFault() {
		networkIsBack("404 Not Found")
		backend.playItem(stream().queueEntry)
		until("the failure") { PlayState.ERROR in playStates }
		val asked = requests.get()
		pass(30_000)
		assertEquals(emptyList<ConnectionState>(), connections)
		assertEquals(asked, requests.get())
	}

	@Test
	fun aWarningComesWhileThePlayerStillTriesItself() {
		networkIsBack()
		backend.playItem(stream().queueEntry)
		until("loading") { isLoaded }
		backend.PlayerListener().onIsPlayingChanged(true)
		server?.close()

		// The next film starts playing, and then every request for it fails
		backend.playItem(stream("second").queueEntry)
		backend.PlayerListener().onIsPlayingChanged(true)
		assertFalse(ConnectionState.WAITING in connections)
		until("the warning") { ConnectionState.WAITING in connections }
		assertFalse("the player had given up already", PlayState.ERROR in playStates)
		assertEquals(Player.STATE_BUFFERING, backend.exoPlayer.playbackState)
	}

	@Test
	fun theLimitCoversTheDropOfFirstJanuary() = assertTrue(ConnectionRetry.LIMIT > 5.minutes)
}
