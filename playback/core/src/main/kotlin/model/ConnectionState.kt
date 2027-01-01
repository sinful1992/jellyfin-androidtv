package org.jellyfin.playback.core.model

/** Whether the stream being played can be fetched. */
enum class ConnectionState {
	CONNECTED,

	/** Playback stands still because the server cannot be reached, and is tried again by itself. */
	WAITING,

	/** Still not reachable after trying for a long time. Only play tries again. */
	LOST,
}
