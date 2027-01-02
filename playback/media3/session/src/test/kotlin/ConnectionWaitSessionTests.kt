package org.jellyfin.playback.media3.session

import android.content.Intent
import android.media.session.MediaSessionManager
import android.os.Looper
import android.os.Process
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.MediaSession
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
import java.util.concurrent.TimeUnit
import android.media.session.MediaSession as PlatformSession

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
		assertEquals(Player.STATE_READY, player.playbackState)
		player.pause()
		verify(exactly = 1) { backend.pause() }
	}

	/** Looks for the framework's own session behind media3's, whose callback is where Android delivers a key. */
	private fun platformSession(from: Any): PlatformSession {
		val seen = mutableSetOf<Int>()
		fun search(value: Any, depth: Int): PlatformSession? {
			if (value is PlatformSession) return value
			if (depth == 0 || !value.javaClass.name.startsWith("androidx.media3.session") || !seen.add(System.identityHashCode(value))) return null
			return generateSequence<Class<*>>(value.javaClass) { it.superclass }
				.takeWhile { it.name.startsWith("androidx.media3.session") }
				.flatMap { it.declaredFields.asSequence() }
				.filter { !it.type.isPrimitive }
				.firstNotNullOfOrNull { field ->
					field.isAccessible = true
					field.get(value)?.let { search(it, depth - 1) }
				}
		}
		return requireNotNull(search(from, 6))
	}

	/** The key as Android hands it to the session, which decides there whether it means anything. */
	private fun press(session: MediaSession, keyCode: Int) {
		val platform = platformSession(session)
		val sender = MediaSessionManager.RemoteUserInfo(RuntimeEnvironment.getApplication().packageName, Process.myPid(), Process.myUid())
		val dispatch = PlatformSession::class.java
			.getDeclaredMethod("dispatchMediaButton", MediaSessionManager.RemoteUserInfo::class.java, Intent::class.java)
			.apply { isAccessible = true }
		for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
			dispatch.invoke(platform, sender, Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(action, keyCode)))
			settle()
		}
		// The play/pause key waits for a second press before it acts
		ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
		settle()
	}

	private fun pressed(keyCode: Int, playState: PlayState, connection: ConnectionState) {
		val session = MediaSession.Builder(RuntimeEnvironment.getApplication(), player).setId("key $keyCode").build()
		try {
			tell(playState, connection)
			press(session, keyCode)
		} finally {
			session.release()
		}
	}

	@Test
	fun `both pause keys of a remote pause, in the wait as in a playing film`() {
		var presses = 0
		for (keyCode in listOf(KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)) {
			pressed(keyCode, PlayState.PLAYING, ConnectionState.CONNECTED)
			verify(exactly = ++presses) { backend.pause() }
			pressed(keyCode, PlayState.PLAYING, ConnectionState.WAITING)
			verify(exactly = ++presses) { backend.pause() }
			pressed(keyCode, PlayState.ERROR, ConnectionState.WAITING)
			verify(exactly = ++presses) { backend.pause() }
		}
		verify(exactly = 0) { backend.play() }
	}

	@Test
	fun `both play keys of a remote try again after the last try, at the same place`() {
		pressed(KeyEvent.KEYCODE_MEDIA_PLAY, PlayState.ERROR, ConnectionState.LOST)
		pressed(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, PlayState.ERROR, ConnectionState.LOST)
		verify(exactly = 2) { backend.play() }
		verify(exactly = 0) { backend.pause() }
		verify(exactly = 0) { backend.seekTo(any()) }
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
