package org.jellyfin.androidtv.ui.itemdetail

import androidx.core.view.isVisible
import androidx.leanback.widget.Row
import org.jellyfin.androidtv.data.model.InfoItem
import org.jellyfin.androidtv.ui.TextUnderButton
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaSourceInfo

class MyDetailsOverviewRow @JvmOverloads constructor(
	val item: BaseItemDto,
	var imageDrawable: String? = null,
	var summary: String? = null,
	var infoItem1: InfoItem? = null,
	var infoItem2: InfoItem? = null,
	var infoItem3: InfoItem? = null,
	var selectedMediaSourceIndex: Int = 0,
) : Row() {
	/** The wide picture behind the top of the page; when set, [logoUrl] stands in for the title. */
	var backdropUrl: String? = null
	var logoUrl: String? = null

	/** For a series: the episode Play would start. A series has no file of its own to name formats of. */
	var playsEpisode: BaseItemDto? = null

	/** The file whose formats the page names. */
	val formatsSource: MediaSourceInfo?
		get() = if (item.type == BaseItemKind.SERIES) playsEpisode?.mediaSources?.firstOrNull()
		else item.mediaSources?.getOrNull(selectedMediaSourceIndex)

	private val _actions = mutableListOf<TextUnderButton>()
	val actions get() = _actions.toList()
	val visibleActions get() = _actions.count { it.isVisible }

	fun clearActions() = _actions.clear()
	fun addAction(button: TextUnderButton) = _actions.add(button)
}
