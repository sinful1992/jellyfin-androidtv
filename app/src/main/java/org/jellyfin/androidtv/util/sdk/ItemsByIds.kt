package org.jellyfin.androidtv.util.sdk

import java.util.UUID

/**
 * Ids per items request. A remote "Play" of an episode arrives with the rest of the series (the
 * server expands it), and every id adds 33 characters to the URL: 250 ids plus the item fields
 * pass the server's 8 KB request-line limit and get HTTP 414 (task 208, Modern Family on the SK4).
 */
internal const val ITEM_IDS_PER_REQUEST = 100

/**
 * Fetches [ids] in requests of at most [perRequest] ids and returns the items in the order of
 * [ids]; an id the server did not return is left out, a repeated id keeps each place.
 */
internal suspend fun <T> fetchByIds(
	ids: List<UUID>,
	idOf: (T) -> UUID,
	perRequest: Int = ITEM_IDS_PER_REQUEST,
	fetch: suspend (List<UUID>) -> List<T>,
): List<T> {
	require(perRequest > 0) { "perRequest must be positive" }
	val byId = HashMap<UUID, T>()
	for (chunk in ids.distinct().chunked(perRequest)) {
		for (item in fetch(chunk)) byId[idOf(item)] = item
	}
	return ids.mapNotNull { byId[it] }
}
