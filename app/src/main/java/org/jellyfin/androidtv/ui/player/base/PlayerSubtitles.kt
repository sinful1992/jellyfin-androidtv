package org.jellyfin.androidtv.ui.player.base

import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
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
	textSizeFraction = subtitleTextSizeFraction(this[UserPreferences.subtitlesTextSize]),
	bottomPaddingFraction = this[UserPreferences.subtitlesOffsetPosition],
)

/**
 * The size setting as a part of the picture's height, so it looks the same on every TV: a size in dp
 * depends on the density a box reports. The default gives the size the player itself would use.
 */
@OptIn(UnstableApi::class)
internal fun subtitleTextSizeFraction(size: Float) =
	SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * size / UserPreferences.subtitlesTextSize.defaultValue
