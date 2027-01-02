package org.jellyfin.playback.core

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.jellyfin.playback.core.model.ConnectionState
import org.jellyfin.playback.core.model.PlayState

/** Task 297: play/pause from a phone asked for another try during the wait, so the film went on. */
class PauseOrUnpauseTests : FunSpec({
	for (playState in PlayState.entries) for (connection in ConnectionState.entries) {
		val pauses = playState == PlayState.PLAYING || (playState == PlayState.ERROR && connection == ConnectionState.WAITING)

		test("$playState with $connection ${if (pauses) "is paused" else "plays"}") {
			val state = mockk<PlayerState>(relaxed = true) {
				every { this@mockk.playState } returns MutableStateFlow(playState)
				every { this@mockk.connection } returns MutableStateFlow(connection)
			}
			state.isPlayingOrWaiting shouldBe pauses
			state.pauseOrUnpause()
			verify(exactly = if (pauses) 1 else 0) { state.pause() }
			verify(exactly = if (pauses) 0 else 1) { state.unpause() }
		}
	}
})
