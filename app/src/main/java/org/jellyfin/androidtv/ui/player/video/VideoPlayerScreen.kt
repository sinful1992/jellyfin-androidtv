package org.jellyfin.androidtv.ui.player.video

import android.net.ConnectivityManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.getSystemService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.preference.constant.ZoomMode
import org.jellyfin.androidtv.ui.ScreensaverLock
import org.jellyfin.androidtv.ui.player.base.PlayerSubtitles
import org.jellyfin.androidtv.ui.player.base.PlayerSurface
import org.jellyfin.androidtv.ui.player.base.toast.MediaToastRegistry
import org.jellyfin.androidtv.ui.player.video.toast.rememberPlaybackManagerMediaToastEmitter
import org.jellyfin.playback.core.PlaybackManager
import org.jellyfin.playback.core.model.ConnectionState
import org.jellyfin.playback.core.model.PlayState
import org.jellyfin.sdk.api.client.ApiClient
import org.koin.compose.koinInject
import kotlin.time.Duration.Companion.seconds

private const val DefaultVideoAspectRatio = 16f / 9f

/** What is missing changes during a drop: first the router is silent, later Android leaves the Wi-Fi. */
private val DiagnosisInterval = 5.seconds

@Composable
fun VideoPlayerScreen() {
	val playbackManager = koinInject<PlaybackManager>()


	val playing by remember {
		playbackManager.state.playState.map { it == PlayState.PLAYING }
	}.collectAsState(false)
	val connection by playbackManager.state.connection.collectAsState()
	ScreensaverLock(
		enabled = playing || connection == ConnectionState.WAITING,
	)

	val videoSize by playbackManager.state.videoSize.collectAsState()
	val aspectRatio = videoSize.aspectRatio.takeIf { !it.isNaN() && it > 0f } ?: DefaultVideoAspectRatio

	val userPreferences = koinInject<UserPreferences>()
	val zoomMode = remember { userPreferences[UserPreferences.playerZoomMode] }

	val coroutineScope = rememberCoroutineScope()
	val mediaToastRegistry = remember { MediaToastRegistry(coroutineScope) }
	rememberPlaybackManagerMediaToastEmitter(playbackManager, mediaToastRegistry)

	Box(
		modifier = Modifier
			.background(Color.Black)
			.fillMaxSize()
	) {
		PlayerSurface(
			playbackManager = playbackManager,
			modifier = Modifier
				.align(Alignment.Center)
				.videoZoom(zoomMode, aspectRatio, videoSize.height < videoSize.width)
		)

		VideoPlayerOverlay(
			playbackManager = playbackManager,
			mediaToastRegistry = mediaToastRegistry,
		)

		// A cropped picture reaches past the screen, and its subtitles must not.
		PlayerSubtitles(
			playbackManager = playbackManager,
			modifier = Modifier
				.align(Alignment.Center)
				.videoZoom(
					if (zoomMode == ZoomMode.AUTO_CROP) ZoomMode.STRETCH else zoomMode,
					aspectRatio,
					videoSize.height < videoSize.width,
				)
		)

		ConnectionWarning(
			connection = connection,
			missing = rememberMissingConnection(connection),
			modifier = Modifier.align(Alignment.Center),
		)
	}
}

/** Looked at again for as long as the player tries, and once more when it gives up. */
@Composable
private fun rememberMissingConnection(connection: ConnectionState): MissingConnection? {
	if (connection == ConnectionState.CONNECTED) return null

	val context = LocalContext.current
	val api = koinInject<ApiClient>()
	val diagnosis = remember { ConnectionDiagnosis(context.getSystemService<ConnectivityManager>(), { api.baseUrl }) }

	return produceState<MissingConnection?>(null, connection) {
		do {
			value = diagnosis.check()
			delay(DiagnosisInterval)
		} while (connection == ConnectionState.WAITING)
	}.value
}
