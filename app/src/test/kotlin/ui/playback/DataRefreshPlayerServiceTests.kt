package org.jellyfin.androidtv.ui.playback

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.jellyfin.androidtv.data.model.DataRefreshService
import org.jellyfin.playback.core.PlaybackManager
import org.jellyfin.playback.core.queue.QueueEntry
import org.jellyfin.playback.core.queue.QueueService
import org.jellyfin.playback.jellyfin.queue.baseItem
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import java.util.UUID

private fun episode(number: Long) = BaseItemDto(id = UUID(0, number), type = BaseItemKind.EPISODE)

class DataRefreshPlayerServiceTests : FunSpec({
	val refresh = DataRefreshService()
	val entry = MutableStateFlow<QueueEntry?>(null)
	val scope = CoroutineScope(Dispatchers.Unconfined)
	val queue = mockk<QueueService>(relaxed = true).also { every { it.entry } returns entry }
	val playback = mockk<PlaybackManager>(relaxed = true).also { every { it.getService(QueueService::class) } returns queue }
	val service = spyk(DataRefreshPlayerService(refresh)).also {
		every { it.manager } returns playback
		every { it.coroutineScope } returns scope
	}
	afterSpec { scope.cancel() }

	test("an item that starts is the one that played last, and nothing has ended yet") {
		service.onInitialize()
		entry.value = QueueEntry().apply { baseItem = episode(3) }

		refresh.lastPlayedItem?.id shouldBe episode(3).id
		refresh.lastPlayedItemEnded.shouldBeNull()
	}

	test("the end of an item is recorded with it, for the details page and for the lists") {
		entry.value = QueueEntry().apply { baseItem = episode(4) }
		entry.value = null

		refresh.lastPlayedItem?.id shouldBe episode(4).id
		refresh.lastPlayedItemEnded.shouldNotBeNull() shouldBe refresh.lastPlayback
	}
})
