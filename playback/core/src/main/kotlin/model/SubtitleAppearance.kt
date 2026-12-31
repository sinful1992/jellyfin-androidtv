package org.jellyfin.playback.core.model

import androidx.annotation.ColorInt

/** How text subtitles are drawn. Picture subtitles and ones with their own styling ignore it. */
data class SubtitleAppearance(
	@ColorInt val textColor: Int,
	@ColorInt val backgroundColor: Int,
	/** Fully transparent for no outline. */
	@ColorInt val outlineColor: Int,
	val textWeight: Int,
	/** Height of the text, as a part of the height of the view. */
	val textSizeFraction: Float,
	/** Space below the text, as a part of the height of the view. */
	val bottomPaddingFraction: Float,
)
