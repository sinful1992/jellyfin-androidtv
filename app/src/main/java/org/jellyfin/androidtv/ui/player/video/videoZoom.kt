package org.jellyfin.androidtv.ui.player.video

import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import org.jellyfin.androidtv.preference.constant.ZoomMode
import kotlin.math.roundToInt

/** Size the picture for [mode]. A cropped one is larger than the screen, centred, and takes the screen's room. */
internal fun Modifier.videoZoom(mode: ZoomMode, aspectRatio: Float, matchHeightFirst: Boolean): Modifier = when (mode) {
	ZoomMode.FIT -> aspectRatio(aspectRatio, matchHeightFirst).fillMaxSize()
	ZoomMode.STRETCH -> fillMaxSize()
	ZoomMode.AUTO_CROP -> layout { measurable, constraints ->
		val screen = IntSize(constraints.maxWidth, constraints.maxHeight)
		val video = coveringSize(screen, aspectRatio)
		val placeable = measurable.measure(Constraints.fixed(video.width, video.height))
		layout(screen.width, screen.height) {
			placeable.place((screen.width - video.width) / 2, (screen.height - video.height) / 2)
		}
	}
}

/** The smallest size of [aspectRatio] that leaves no part of [screen] empty. */
internal fun coveringSize(screen: IntSize, aspectRatio: Float): IntSize {
	if (screen.width == 0 || screen.height == 0) return screen
	return if (aspectRatio > screen.width.toFloat() / screen.height) IntSize((screen.height * aspectRatio).roundToInt(), screen.height)
	else IntSize(screen.width, (screen.width / aspectRatio).roundToInt())
}
