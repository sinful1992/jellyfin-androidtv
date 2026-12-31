package org.jellyfin.playback.media3.session

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.jellyfin.playback.core.backend.PlayerBackend
import org.jellyfin.playback.core.mediastream.MediaStreamResolver
import org.jellyfin.playback.core.model.PlaybackOrder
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Task 293: the Next key did nothing on the last song of the list, with songs still to come in shuffle. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaSessionPlayerTests {
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
	private val manager = playbackManager(RuntimeEnvironment.getApplication()) {
		install(playbackPlugin {
			provide(mockk<PlayerBackend>(relaxed = true))
			// Never answers: only the queue is tested, and a song without a stream would be skipped
			provide(mockk<MediaStreamResolver> { coEvery { getStream(any()) } coAnswers { awaitCancellation() } })
		})
	}
	private val queue = manager.queue
	private val songs = List(12) { QueueEntry().apply { metadata = QueueEntryMetadata(mediaId = "song $it") } }

	@After
	fun tearDown() = scope.cancel()

	/** The queue and the session both answer on other threads. */
	private fun settle() = repeat(10) {
		ShadowLooper.idleMainLooper()
		Thread.sleep(10)
	}

	private fun player(order: PlaybackOrder): Player {
		manager.state.setPlaybackOrder(order)
		settle()
		queue.addSupplier(object : QueueSupplier {
			override val size = songs.size
			override suspend fun getItem(index: Int) = songs.getOrNull(index)
		})
		repeat(20) { if (queue.entry.value == null) settle() }
		return MediaSessionPlayer(Looper.getMainLooper(), scope, manager.state, manager).also { settle() }
	}

	private fun Player.press(command: Int, key: Player.() -> Unit) = buildList {
		add(requireNotNull(queue.entry.value))
		while (isCommandAvailable(command) && size <= songs.size) {
			key()
			settle()
			add(requireNotNull(queue.entry.value))
		}
	}

	@Test
	fun `next goes through a whole shuffled list`() {
		// The last song of the list comes last only once in twelve times
		repeat(4) {
			queue.clear()
			val heard = player(PlaybackOrder.SHUFFLE).press(Player.COMMAND_SEEK_TO_NEXT) { seekToNext() }
			assertEquals(songs.toSet(), heard.toSet())
			assertEquals(songs.size, heard.size)
		}
	}

	@Test
	fun `previous goes back through everything heard in shuffle`() {
		val player = player(PlaybackOrder.SHUFFLE)
		// Not from the first song, so that one comes with others heard before it
		runBlocking { queue.setIndex(5) }
		settle()
		val heard = player.press(Player.COMMAND_SEEK_TO_NEXT) { seekToNext() }
		repeat(heard.size - 1) {
			assertTrue(player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS))
			player.seekToPreviousMediaItem()
			settle()
		}
		assertEquals(heard.first(), queue.entry.value)
	}

	@Test
	fun `a new list keeps every song when it starts over an old one`() {
		player(PlaybackOrder.DEFAULT)
		repeat(20) { round ->
			val list = List(6) { QueueEntry().apply { metadata = QueueEntryMetadata(mediaId = "round $round song $it") } }
			queue.clear()
			queue.addSupplier(object : QueueSupplier {
				override val size = list.size
				override suspend fun getItem(index: Int): QueueEntry? {
					// Building an entry takes a moment
					Thread.sleep(15)
					return list.getOrNull(index)
				}
			})
			repeat(20) { if (queue.entry.value == null) settle() }
			settle()
			val loaded = queue.entries.value
			assertEquals(list.take(loaded.size), loaded)
			assertEquals(list.first(), queue.entry.value)
		}
	}

	@Test
	fun `a list in its own order ends at its last song`() {
		val player = player(PlaybackOrder.DEFAULT)
		assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS))
		assertEquals(songs, player.press(Player.COMMAND_SEEK_TO_NEXT) { seekToNext() })
		assertTrue(player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS))
	}
}
