package org.jellyfin.androidtv.ui.itemdetail

import org.jellyfin.sdk.model.api.BaseItemKind
import java.time.Instant
import java.util.UUID

/** An item as [detailsAfterPlayback] needs it. */
data class DetailsItem(val id: UUID, val type: BaseItemKind, val seriesId: UUID?)

/** [itemId] is the item to show. [consumeLastPlayed]: blank `DataRefreshService.lastPlayedItem`. */
data class DetailsAfterPlayback(val itemId: UUID, val consumeLastPlayed: Boolean)

/**
 * Which item a details page shows once playback may have moved on without it.
 *
 * An episode's page opens the player, the player advances to later episodes, and coming back has to
 * show the episode that played last. How long ago playback ended does not matter: switching to
 * another app or input stops the player at once, and the page is only shown again on return.
 *
 * The page stays on its own item when playback is older than the page's last load (an episode opened
 * on purpose afterwards), and when something other than an episode of the same series played.
 *
 * @param pageItemId the id the page shows now, or its argument on the first load
 * @param pageItem the loaded item, null when nothing is loaded yet
 * @param pageLoadedAt when the page last loaded, before the load being decided; null on the first load
 * @param playbackEndedAt when an item last stopped being the one playing
 * @param lastPlayed the item that played last, null once a page has consumed it
 */
fun detailsAfterPlayback(
	pageItemId: UUID,
	pageItem: DetailsItem?,
	pageLoadedAt: Instant?,
	playbackEndedAt: Instant?,
	lastPlayed: DetailsItem?,
): DetailsAfterPlayback {
	val stay = DetailsAfterPlayback(pageItemId, consumeLastPlayed = false)

	if (pageItem == null || pageLoadedAt == null || playbackEndedAt == null || lastPlayed == null) return stay
	// The clock has millisecond steps on Android, so a tie counts as playback ending after the load.
	if (playbackEndedAt.isBefore(pageLoadedAt)) return stay
	if (pageItem.type != BaseItemKind.EPISODE || lastPlayed.type != BaseItemKind.EPISODE) return stay

	// Consumed although nothing changes, or an older page of the series further back would take it.
	if (lastPlayed.id == pageItemId) return DetailsAfterPlayback(pageItemId, consumeLastPlayed = true)

	if (pageItem.seriesId == null || pageItem.seriesId != lastPlayed.seriesId) return stay
	return DetailsAfterPlayback(lastPlayed.id, consumeLastPlayed = true)
}
