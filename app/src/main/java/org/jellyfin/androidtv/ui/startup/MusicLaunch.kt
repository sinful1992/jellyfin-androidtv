package org.jellyfin.androidtv.ui.startup

import android.content.Intent
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.CollectionType

/**
 * The remote's music key (KEYCODE_MUSIC) starts the activity that declares
 * [Intent.CATEGORY_APP_MUSIC]. The system sends it as a launcher intent with a selector, and the
 * selector is gone by the time it arrives, so the alias it resolved to is what says it was the music key.
 */
object MusicLaunch {
	const val ALIAS_SUFFIX = ".startup.MusicStartupActivity"

	fun isMusicLaunch(
		componentClassName: String?,
		categories: Set<String>?,
		selectorCategories: Set<String>?,
	): Boolean = componentClassName?.endsWith(ALIAS_SUFFIX) == true ||
		categories?.contains(Intent.CATEGORY_APP_MUSIC) == true ||
		selectorCategories?.contains(Intent.CATEGORY_APP_MUSIC) == true

	fun isMusicLaunch(intent: Intent): Boolean = isMusicLaunch(
		componentClassName = intent.component?.className,
		categories = intent.categories,
		selectorCategories = intent.selector?.categories,
	)

	/** The first music library, in the order the server lists the user's libraries. */
	fun pickMusicView(views: Collection<BaseItemDto>): BaseItemDto? =
		views.firstOrNull { it.collectionType == CollectionType.MUSIC }
}
