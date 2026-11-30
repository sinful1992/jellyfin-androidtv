package org.jellyfin.androidtv.ui.composable.compat

import android.content.Context
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.jellyfin.androidtv.ui.browsing.DestinationFragmentView
import org.jellyfin.androidtv.ui.navigation.NavigationAction
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.navigation.layout.BlackScreenHeal
import org.koin.compose.koinInject

@Composable
fun AppNavigationHost(
	modifier: Modifier = Modifier,
	navigationRepository: NavigationRepository = koinInject(),
) {
	val factory = remember { AppNavigationHostViewFactory() }
	val lifecycle = LocalLifecycleOwner.current.lifecycle
	val gate = remember {
		NavigationActionGate { action ->
			when (action) {
				is NavigationAction.NavigateFragment -> factory.view.navigate(action)
				NavigationAction.GoBack -> factory.view.goBack()
				NavigationAction.Nothing -> Unit
			}
		}
	}

	val canGoBack by remember {
		navigationRepository.currentAction.map { navigationRepository.canGoBack }.distinctUntilChanged()
	}.collectAsState(navigationRepository.canGoBack)

	BackHandler(canGoBack) { navigationRepository.goBack() }

	AndroidView(
		factory = factory,
		modifier = modifier,
	)

	// Navigation waits until the host is started (upstream 8653f7b06: a navigation applied before
	// that could leave no fragment loaded), but every action is kept, in order: see NavigationActionGate.
	LaunchedEffect(navigationRepository, lifecycle) {
		launch {
			lifecycle.currentStateFlow.collect { state -> gate.started = state.isAtLeast(Lifecycle.State.STARTED) }
		}
		navigationRepository.currentAction.collect(gate::offer)
	}

	LaunchedEffect(lifecycle) {
		delay(BlackScreenHeal.EMPTY_HOST_DELAY_MS)
		// Only once started, with nothing held back: an app that stays stopped past the delay has its
		// start navigation still in the gate, and healing then would navigate it a second time when
		// the gate lets it through (two home entries; linus, task 208 review).
		lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) }
		if (gate.hasPending) return@LaunchedEffect
		BlackScreenHeal.checkEmptyHost(factory.view, { factory.view.isShowingNothing }) {
			// A reset leaves no current destination behind, so a deep link is only in the buffer.
			val pending = navigationRepository.currentAction.replayCache.lastOrNull()
			if (pending is NavigationAction.NavigateFragment) factory.view.navigate(pending)
			else navigationRepository.reset(navigationRepository.currentDestination, clearHistory = true)
		}
	}
}

private class AppNavigationHostViewFactory : (Context) -> View {
	private var _view: DestinationFragmentView? = null

	val view get() = requireNotNull(_view)

	override operator fun invoke(
		context: Context
	): View = DestinationFragmentView(context).also { view ->
		_view = view
	}
}
