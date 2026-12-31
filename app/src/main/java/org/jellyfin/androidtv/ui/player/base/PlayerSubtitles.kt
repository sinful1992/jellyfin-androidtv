package org.jellyfin.androidtv.ui.player.base

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.playback.core.PlaybackManager
import org.jellyfin.playback.core.model.SubtitleAppearance
import org.jellyfin.playback.core.ui.PlayerSubtitleView
import org.koin.compose.koinInject

@Composable
fun PlayerSubtitles(
	modifier: Modifier = Modifier,
	playbackManager: PlaybackManager = koinInject(),
	userPreferences: UserPreferences = koinInject(),
) = AndroidView(
	factory = { context -> PlayerSubtitleView(context) },
	modifier = modifier,
	update = { view ->
		view.playbackManager = playbackManager
		view.appearance = userPreferences.subtitleAppearance()
	}
)

internal fun UserPreferences.subtitleAppearance() = SubtitleAppearance(
	textColor = this[UserPreferences.subtitlesTextColor].toInt(),
	backgroundColor = this[UserPreferences.subtitlesBackgroundColor].toInt(),
	outlineColor = this[UserPreferences.subtitleTextStrokeColor].toInt(),
	textWeight = this[UserPreferences.subtitlesTextWeight],
	textSizeDp = this[UserPreferences.subtitlesTextSize],
	bottomPaddingFraction = this[UserPreferences.subtitlesOffsetPosition],
)
