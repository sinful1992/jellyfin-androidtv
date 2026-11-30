package org.jellyfin.androidtv.ui.composable.compat

import org.jellyfin.androidtv.ui.navigation.NavigationAction

/**
 * Holds navigation actions while the host is not started and applies them, in order, once it is.
 *
 * Upstream (8653f7b06) waits with `collectLatest { lifecycle.withStarted { … } }`. The repository's
 * action flow keeps only its newest action (replay 1, DROP_OLDEST), so a collector that suspends
 * while the app is stopped sees only the last of several actions: a Back followed by a new screen
 * (stop then play from a phone with the app in the background) lost the Back, and the view's history
 * kept a page the repository had already popped (linus, task 208 review). Here the collector never
 * suspends; every action is taken into this queue at once and only applying it waits.
 *
 * Main thread only, like the composition that owns it.
 */
class NavigationActionGate(
	private val apply: (NavigationAction) -> Unit,
) {
	private val pending = ArrayDeque<NavigationAction>()

	var started: Boolean = false
		set(value) {
			field = value
			if (value) drain()
		}

	/** True while actions are waiting for the host to start. */
	val hasPending: Boolean get() = pending.isNotEmpty()

	fun offer(action: NavigationAction) {
		if (action == NavigationAction.Nothing) return
		pending.addLast(action)
		drain()
	}

	private fun drain() {
		// An action applied here can start or stop nothing itself, but re-check on every step so a
		// stop reported in between (started set false by a nested call) holds the rest.
		while (started && pending.isNotEmpty()) apply(pending.removeFirst())
	}
}
