package org.jellyfin.androidtv.ui.presentation

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.leanback.widget.Presenter
import kotlinx.coroutines.flow.MutableStateFlow
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.base.JellyfinTheme
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.composable.item.cardFocusGrowthRoom
import org.jellyfin.androidtv.ui.composable.item.cardFocusScale
import org.jellyfin.androidtv.ui.composable.item.rememberCardFocusScale
import org.jellyfin.androidtv.ui.itemhandling.BaseRowItem
import java.util.UUID

/** What a season's tile says: [title] is its number, or its name when a number would not do. */
internal data class SeasonTile(val title: String, val isNumber: Boolean, val unwatched: Int, val watched: Boolean)

// "Season 3", "Staffel 03", "3 sezonas": one word and a number, whatever the server's language.
private val numberedName = Regex("""[^\d\s]+\s+0*(\d+)|0*(\d+)\.?\s+[^\d\s]+""")

/**
 * The row is headed "Seasons", so a season with the server's own name is only its number. One with a
 * name of its own ("Specials", "Book Two: Earth") keeps it, as does an [only] season: a lone "1" says nothing.
 */
internal fun seasonTile(name: String, number: Int?, unwatched: Int?, played: Boolean, only: Boolean): SeasonTile {
	val match = numberedName.matchEntire(name.trim())
	val named = match?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.toIntOrNull()
	val isNumber = !only && number != null && number > 0 && named == number
	val left = unwatched?.coerceAtLeast(0) ?: 0

	return SeasonTile(
		title = if (isNumber) number.toString() else name,
		isNumber = isNumber,
		unwatched = left,
		watched = left == 0 && played,
	)
}

/**
 * The seasons of a show (task 252), the same tiles on its series, season and episode pages: the
 * season's number over how many episodes are left. [only]: the show has a single season.
 */
class SeasonTilePresenter @JvmOverloads constructor(
	currentSeasonId: UUID?,
	private val only: Boolean = false,
) : Presenter() {
	private val currentSeasonId = MutableStateFlow(currentSeasonId)

	/** Marks another season as the one being looked at, also on tiles already on screen. */
	fun setCurrentSeason(seasonId: UUID?) {
		currentSeasonId.value = seasonId
	}

	private class ComposeViewWrapper(composeView: ComposeView) : FrameLayout(composeView.context) {
		init {
			isFocusable = true
			isFocusableInTouchMode = true
			descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
			addView(composeView)
		}

		// Hack to prevent Compose crash with leanback presenters
		override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
			if (isAttachedToWindow) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
			else setMeasuredDimension(widthMeasureSpec, heightMeasureSpec)
		}
	}

	inner class ViewHolder(composeView: ComposeView) : Presenter.ViewHolder(ComposeViewWrapper(composeView)) {
		private val tile = MutableStateFlow<SeasonTile?>(null)
		private val seasonId = MutableStateFlow<UUID?>(null)
		private val focused = MutableStateFlow(false)

		init {
			composeView.setContent {
				val tile by tile.collectAsState()
				val seasonId by seasonId.collectAsState()
				val currentId by currentSeasonId.collectAsState()
				val focused by focused.collectAsState()

				tile?.let { SeasonTileContent(it, focused, current = seasonId != null && seasonId == currentId) }
			}

			// The wrapper takes focus, the ComposeView inside it never does
			view.setOnFocusChangeListener { _, hasFocus -> focused.value = hasFocus }
		}

		fun bind(item: BaseRowItem) {
			val context = view.context
			val season = item.baseItem
			val name = item.getName(context).orEmpty()
			val value = seasonTile(name, season?.indexNumber, season?.userData?.unplayedItemCount, season?.userData?.played == true, only)

			tile.value = value
			seasonId.value = item.itemId
			focused.value = view.isFocused
			view.contentDescription = listOfNotNull(
				name,
				when {
					value.unwatched > 0 -> context.getString(R.string.season_episodes_left, value.unwatched)
					value.watched -> context.getString(R.string.lbl_watched)
					else -> null
				},
			).joinToString(", ")
		}
	}

	override fun onCreateViewHolder(parent: ViewGroup) = ViewHolder(ComposeView(parent.context))

	override fun onBindViewHolder(viewHolder: Presenter.ViewHolder, item: Any?) {
		if (viewHolder is ViewHolder && item is BaseRowItem) viewHolder.bind(item)
	}

	// A tile in the pool keeps what it shows, so using it again costs no new layout (task 198)
	override fun onUnbindViewHolder(viewHolder: Presenter.ViewHolder) = Unit

	override fun onViewAttachedToWindow(viewHolder: Presenter.ViewHolder) = Unit
}

private val TileColor = Color(0xFF2B2D30)
private val TileCurrentColor = Color(0xFF5B6067)
private val TileFocusedColor = Color.White
private val InkColor = Color.White
private val InkQuietColor = Color(0xFFB9BDC2)
private val InkWatchedColor = Color(0xFFA4A8AD)
private val InkFocusedColor = Color(0xFF111111)
private val InkFocusedQuietColor = Color(0xFF444444)

@Composable
private fun SeasonTileContent(tile: SeasonTile, focused: Boolean, current: Boolean) {
	val typography = JellyfinTheme.typography
	val status = when {
		tile.unwatched > 0 -> stringResource(R.string.season_episodes_left, tile.unwatched)
		tile.watched -> stringResource(R.string.lbl_watched)
		else -> null
	}

	Column(
		horizontalAlignment = Alignment.CenterHorizontally,
		verticalArrangement = Arrangement.Center,
		modifier = Modifier
			.cardFocusGrowthRoom(rememberCardFocusScale())
			.cardFocusScale(focused)
			.background(
				color = when {
					focused -> TileFocusedColor
					current -> TileCurrentColor
					else -> TileColor
				},
				shape = RoundedCornerShape(8.dp),
			)
			.widthIn(min = 68.dp, max = 220.dp)
			.height(54.dp)
			.padding(horizontal = 8.dp)
	) {
		Text(
			text = tile.title,
			style = (if (tile.isNumber) typography.title else typography.body).copy(
				color = when {
					focused -> InkFocusedColor
					tile.watched && !current -> InkWatchedColor
					else -> InkColor
				},
			),
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
		)
		if (status != null) {
			Text(
				text = status,
				style = typography.caption.copy(
					color = when {
						focused -> InkFocusedQuietColor
						current -> InkColor
						else -> InkQuietColor
					},
				),
				maxLines = 1,
			)
		}
	}
}
