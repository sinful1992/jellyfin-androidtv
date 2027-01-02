package org.jellyfin.playback.media3.session

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.jellyfin.playback.core.backend.PlayerBackend
import org.jellyfin.playback.core.backend.PlayerBackendEventListener
import org.jellyfin.playback.core.mediastream.MediaStreamResolver
import org.jellyfin.playback.core.model.ConnectionState
import org.jellyfin.playback.core.model.PlayState
import org.jellyfin.playback.core.playbackManager
import org.jellyfin.playback.core.plugin.playbackPlugin
import org.jellyfin.playback.core.queue.QueueEntry
import org.jellyfin.playback.core.queue.QueueEntryMetadata
import org.jellyfin.playback.core.queue.metadata
import org.jellyfin.playback.core.queue.queue
import org.jellyfin.playback.core.queue.supplier.QueueSupplier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Task 297: pause did nothing while the film waited for the network, and it went on by itself later.
 *
 * Android only passes the pause key on when the session offers pause, and media3 offers it only for a
 * player that wants to play and has not ended.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConnectionWaitSessionTests {
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
	private val listeners = mutableListOf<PlayerBackendEventListener>()
	private val backend = mockk<PlayerBackend>(relaxed = true) {
		every { setListener(any()) } answers { firstArg<PlayerBackendEventListener?>()?.let(listeners::add) }
	}
	private val manager = playbackManager(RuntimeEnvironment.getApplication()) {
		install(playbackPlugin {
			provide(backend)
			provide(mockk<MediaStreamResolver> { coEvery { getStream(any()) } coAnswers { awaitCancellation() } })
		})
	}
	private lateinit var player: Player

	private val offersPause get() = player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE

	@Before
	fun setUp() {
		manager.queue.addSupplier(object : QueueSupplier {
			override val size = 1
			override suspend fun getItem(index: Int) =
				if (index == 0) QueueEntry().apply { metadata = QueueEntryMetadata(mediaId = "film") } else null
		})
		repeat(20) { if (manager.queue.entry.value == null) settle() }
		player = MediaSessionPlayer(Looper.getMainLooper(), scope, manager.state, manager)
		tell(PlayState.PLAYING, ConnectionState.CONNECTED)
	}

	@After
	fun tearDown() = scope.cancel()

	private fun settle() = repeat(10) {
		ShadowLooper.idleMainLooper()
		Thread.sleep(10)
	}

	/** In the order of the backend: the play state first. */
	private fun tell(playState: PlayState, connection: ConnectionState) {
		listeners.toList().forEach { it.onPlayStateChange(playState) }
		settle()
		listeners.toList().forEach { it.onConnectionChange(connection) }
		settle()
	}

	@Test
	fun `pause is offered during the wait and reaches the player`() {
		assertTrue(offersPause)
		tell(PlayState.ERROR, ConnectionState.WAITING)
		assertTrue(offersPause)
		assertEquals(Player.STATE_BUFFERING, player.playbackState)
		player.pause()
		verify(exactly = 1) { backend.pause() }
	}

	@Test
	fun `a film paused during the wait is shown as paused`() {
		tell(PlayState.ERROR, ConnectionState.WAITING)
		tell(PlayState.PAUSED, ConnectionState.CONNECTED)
		assertFalse(player.playWhenReady)
		assertEquals(Player.STATE_READY, player.playbackState)
	}

	@Test
	fun `after the last try only play is left`() {
		tell(PlayState.ERROR, ConnectionState.WAITING)
		tell(PlayState.ERROR, ConnectionState.LOST)
		assertFalse(offersPause)
		assertEquals(Player.STATE_IDLE, player.playbackState)
	}

	@Test
	fun `another failure is not a wait`() {
		tell(PlayState.ERROR, ConnectionState.CONNECTED)
		assertFalse(offersPause)
		assertEquals(Player.STATE_IDLE, player.playbackState)
	}

	@Test
	fun `a film that stands still before it fails is still playing`() {
		tell(PlayState.PLAYING, ConnectionState.WAITING)
		assertTrue(offersPause)
		assertEquals(Player.STATE_READY, player.playbackState)
	}

	/** What media3 does for the play key: a player that says it has ended is sent to its start first. */
	@Test
	fun `the play key keeps the place, in the wait and after the last try`() {
		for (connection in listOf(ConnectionState.WAITING, ConnectionState.LOST)) {
			tell(PlayState.ERROR, connection)
			Util.handlePlayButtonAction(player)
			settle()
		}
		verify(exactly = 0) { backend.seekTo(any()) }
		verify(exactly = 2) { backend.play() }
	}
}
