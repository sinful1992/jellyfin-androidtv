package org.jellyfin.androidtv.ui.browsing

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.acra.ACRA
import org.jellyfin.androidtv.auth.repository.SessionRepository
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.androidtv.ui.InteractionTrackerViewModel
import org.jellyfin.androidtv.ui.SystemBars
import org.jellyfin.androidtv.ui.background.AppBackground
import org.jellyfin.androidtv.ui.base.JellyfinTheme
import org.jellyfin.androidtv.ui.base.ProvideLocalInteractionTracker
import org.jellyfin.androidtv.ui.composable.compat.AppNavigationHost
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.navigation.StartNavigation
import org.jellyfin.androidtv.ui.navigation.focus.repairStaleFocus
import org.jellyfin.androidtv.ui.navigation.layout.BlackScreenHeal
import org.jellyfin.androidtv.ui.navigation.layout.focusHealTrigger
import org.jellyfin.androidtv.ui.navigation.startNavigation
import org.jellyfin.androidtv.ui.player.video.VideoPlayerFragment
import org.jellyfin.androidtv.ui.screensaver.InAppScreensaver
import org.jellyfin.androidtv.ui.settings.compat.MainActivitySettings
import org.jellyfin.androidtv.ui.startup.StartupActivity
import org.jellyfin.androidtv.util.StartupTrace
import org.jellyfin.androidtv.util.applyTheme
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import timber.log.Timber

class MainActivity : FragmentActivity() {
	private val navigationRepository by inject<NavigationRepository>()
	private val sessionRepository by inject<SessionRepository>()
	private val userRepository by inject<UserRepository>()
	private val interactionTrackerViewModel by viewModel<InteractionTrackerViewModel>()

	override fun onCreate(savedInstanceState: Bundle?) {
		StartupTrace.activityCreated()
		StartupTrace.phase("main_activity")
		applyTheme()

		super.onCreate(savedInstanceState)

		if (!validateAuthentication()) return

		interactionTrackerViewModel.keepScreenOn.flowWithLifecycle(lifecycle, Lifecycle.State.RESUMED)
			.onEach { keepScreenOn ->
				if (keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
				else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
			}.launchIn(lifecycleScope)

		// The nav host below starts empty every time, so it has to be handed something to show.
		val start = startNavigation(
			pendingAction = navigationRepository.currentAction.replayCache.lastOrNull(),
			canGoBack = navigationRepository.canGoBack,
			recreated = savedInstanceState != null,
			playerStarted = navigationRepository.currentDestination?.arguments
				?.getBoolean(VideoPlayerFragment.EXTRA_STARTED) == true,
		)
		when (start) {
			StartNavigation.REPLAY -> Unit
			StartNavigation.RESET_HOME -> navigationRepository.reset(clearHistory = true)
			StartNavigation.RESET_CURRENT -> navigationRepository.reset(navigationRepository.currentDestination, clearHistory = true)
		}

		navigationRepository.currentAction
			.flowWithLifecycle(lifecycle, Lifecycle.State.STARTED)
			.onEach {
				interactionTrackerViewModel.notifyInteraction(canCancel = false)
			}.launchIn(lifecycleScope)

		setContent {
			JellyfinTheme {
				ProvideLocalInteractionTracker(
					interactionTracker = { interactionTrackerViewModel.notifyInteraction(false) }
				) {
					AppBackground()
					AppNavigationHost(
						navigationRepository = navigationRepository,
					)
					InAppScreensaver()
					MainActivitySettings()
				}
			}
		}

		SystemBars.hide(SystemBars.controllerOf(this))
	}

	override fun onResume() {
		super.onResume()

		if (!validateAuthentication()) return

		applyTheme()

		interactionTrackerViewModel.activityPaused = false

		BlackScreenHeal.schedule(window.decorView, "resume")
	}

	override fun onWindowFocusChanged(hasFocus: Boolean) {
		super.onWindowFocusChanged(hasFocus)

		SystemBars.onFocusChanged(SystemBars.controllerOf(this), hasFocus)

		focusHealTrigger(hasFocus)?.let { BlackScreenHeal.schedule(window.decorView, it) }
	}

	private fun validateAuthentication(): Boolean {
		if (sessionRepository.currentSession.value == null || userRepository.currentUser.value == null) {
			Timber.w("Activity ${this::class.qualifiedName} started without a session, bouncing to StartupActivity")
			startActivity(Intent(this, StartupActivity::class.java))
			finish()
			return false
		}

		return true
	}

	override fun onPause() {
		super.onPause()

		interactionTrackerViewModel.activityPaused = true
	}

	override fun onStop() {
		super.onStop()

		// The launcher channel worker is no longer kicked off here. It ran on every onStop — every
		// time the app is left and every time the player is opened — and each run makes five or
		// more API calls, deletes every row from the launcher's preview programs and bulk-inserts
		// replacements. The hourly periodic worker enqueued at startup already keeps those rows
		// fresh; this was the same work at the most frequent trigger the app has.
		lifecycleScope.launch(Dispatchers.IO) {
			Timber.i("MainActivity stopped")
			sessionRepository.restoreSession(destroyOnly = true)
		}
	}

	override fun dispatchKeyEvent(event: KeyEvent): Boolean {
		val decorView = window.decorView as? ViewGroup
		if (decorView != null) {
			repairStaleFocus(decorView)?.let { group ->
				// Release builds plant no Timber tree, so log directly to keep this visible in logcat.
				Log.w("StaleFocus", "Repaired stale focus in ${group.javaClass.name} before key ${event.keyCode}")
				// Without the guard this was a crash upload; keep one report per process so the server still sees it.
				if (!staleFocusReported) {
					staleFocusReported = true
					ACRA.errorReporter.handleSilentException(
						IllegalStateException("Repaired stale focus in ${group.javaClass.name} before key ${event.keyCode}")
					)
				}
			}
		}
		return super.dispatchKeyEvent(event)
	}

	// Forward key events to fragments

	private fun Fragment.onKeyEvent(keyCode: Int, event: KeyEvent?): Boolean {
		var result = childFragmentManager.fragments.any { it.onKeyEvent(keyCode, event) }
		if (!result && this is View.OnKeyListener) result = onKey(currentFocus, keyCode, event)
		return result
	}

	private fun onKeyEvent(keyCode: Int, event: KeyEvent?): Boolean = supportFragmentManager.fragments
		.any { it.onKeyEvent(keyCode, event) }

	override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean =
		onKeyEvent(keyCode, event) || super.onKeyDown(keyCode, event)

	override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean =
		onKeyEvent(keyCode, event) || super.onKeyUp(keyCode, event)

	override fun onKeyLongPress(keyCode: Int, event: KeyEvent?): Boolean =
		onKeyEvent(keyCode, event) || super.onKeyUp(keyCode, event)

	private companion object {
		var staleFocusReported = false
	}
}
