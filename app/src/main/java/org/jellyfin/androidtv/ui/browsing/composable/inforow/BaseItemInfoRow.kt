package org.jellyfin.androidtv.ui.browsing.composable.inforow

import android.content.Context
import android.util.AttributeSet
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.itemdetail.allFormats
import org.jellyfin.androidtv.util.sdk.getProgramSubText
import org.jellyfin.androidtv.util.sdk.getSeasonEpisodeName
import org.jellyfin.androidtv.util.sdk.isNew
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.SeriesStatus
import org.jellyfin.sdk.model.extensions.ticks
import org.koin.compose.koinInject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import kotlin.math.ceil
import kotlin.time.Duration

@Composable
fun InfoRowDate(
	item: BaseItemDto,
) {
	val date = when (item.type) {
		BaseItemKind.PERSON -> {
			val birthDate = item.premiereDate

			if (birthDate != null) {
				val age = ChronoUnit.YEARS.between(birthDate, item.endDate ?: LocalDateTime.now())
				val birthDateStr = birthDate.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
				stringResource(R.string.person_birthday_and_age, birthDateStr, age)
			} else null
		}

		BaseItemKind.PROGRAM, BaseItemKind.TV_CHANNEL -> when {
			item.startDate != null && item.endDate != null -> buildString {
				// Format: 20:00 - 21:30
				append(item.startDate?.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)))
				append(" - ")
				append(item.endDate?.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)))
			}

			else -> null
		}

		BaseItemKind.SERIES -> item.productionYear?.toString()

		else -> when {
			item.premiereDate != null -> item.premiereDate?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
			item.productionYear != null -> item.productionYear?.toString()
			else -> null
		}
	}

	if (date != null) {
		InfoRowItem(contentDescription = null) {
			Text(date)
		}
	}
}

@Composable
fun InfoRowSeriesStatus(
	item: BaseItemDto,
) {
	val seriesStatus = item.status?.let(SeriesStatus::fromNameOrNull)

	if (seriesStatus != null) {
		when (seriesStatus) {
			SeriesStatus.CONTINUING -> InfoRowItem(
				contentDescription = stringResource(R.string.lbl__continuing),
				colors = InfoRowColors.Green,
			) {
				Text(stringResource(R.string.lbl__continuing))
			}

			SeriesStatus.ENDED -> InfoRowItem(
				contentDescription = stringResource(R.string.lbl_ended),
				colors = InfoRowColors.Red,
			) {
				Text(stringResource(R.string.lbl_ended))
			}

			SeriesStatus.UNRELEASED -> InfoRowItem(
				contentDescription = stringResource(R.string.unreleased),
				colors = InfoRowColors.Default,
			) {
				Text(stringResource(R.string.unreleased))
			}
		}
	}
}

/**
 * How long the thing lasts.
 *
 * Not `TimeUtils.formatMillis`, which is the player's clock format and put a two-hour film on the
 * screen as "1:55:26" — a length written as though it were a time of day, next to a clock face
 * saying the same thing again. A length is read in hours and minutes; the seconds are noise, and
 * nobody starts a film to the second. The strings and the arithmetic are the detail screen's own
 * (`FullDetailsFragment.getRunTime`), which has always shown it this way — this is the chip row
 * catching up with the page it sits on, not a new format.
 */
@Composable
fun BaseItemInfoRowRuntime(
	runTime: Duration,
) {
	val totalMinutes = ceil(runTime.inWholeSeconds / 60.0).toInt()
	val hours = totalMinutes / 60
	val minutes = totalMinutes % 60

	InfoRowItem(
		icon = ImageVector.vectorResource(id = R.drawable.ic_time),
		contentDescription = null,
	) {
		Text(
			if (hours > 0) stringResource(R.string.runtime_hours_minutes, hours, minutes)
			else stringResource(R.string.runtime_minutes, minutes)
		)
	}
}

@Composable
fun InfoRowSeasonEpisode(item: BaseItemDto) {
	val context = LocalContext.current
	val displayName = item.getSeasonEpisodeName(context)

	if (displayName.isNotBlank()) {
		InfoRowItem(contentDescription = null) {
			Text(displayName)
		}
	}
}

/**
 * What the file is at full strength, what it merely offers (subtitles) at half. The details page
 * draws the same list, so a show has the same tags on both.
 */
@Composable
fun InfoRowMediaDetails(mediaSource: MediaSourceInfo) {
	val resources = LocalResources.current

	allFormats(mediaSource, resources::getString).forEach { tag ->
		InfoRowItem(
			contentDescription = null,
			colors = if (tag.muted) InfoRowColors.Muted else InfoRowColors.Default,
		) {
			Text(tag.text)
		}
	}
}

@Composable
fun BaseItemInfoRow(
	item: BaseItemDto,
	mediaSource: MediaSourceInfo?,
	includeRuntime: Boolean,
) {
	val userPreferences = koinInject<UserPreferences>()

	Row(
		horizontalArrangement = Arrangement.spacedBy(8.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		item.communityRating?.let { InfoRowCommunityRating(it / 10f) }
		item.criticRating?.let { InfoRowCriticRating(it / 100f) }

		when (item.type) {
			BaseItemKind.EPISODE -> {
				InfoRowSeasonEpisode(item)
				InfoRowDate(item)
				if (includeRuntime) item.runTimeTicks?.ticks?.let { BaseItemInfoRowRuntime(it) }
				item.officialRating?.let { InfoRowParentalRating(it) }
				mediaSource?.let { InfoRowMediaDetails(it) }
			}

			BaseItemKind.BOX_SET -> {
				val countText = when {
					item.movieCount != null -> pluralStringResource(R.plurals.items, item.movieCount!!, item.movieCount!!)
					item.seriesCount != null -> pluralStringResource(R.plurals.items, item.seriesCount!!, item.seriesCount!!)
					item.childCount != null -> pluralStringResource(R.plurals.items, item.childCount!!, item.childCount!!)
					else -> null
				}
				if (countText != null) {
					InfoRowItem(contentDescription = null) {
						Text(countText)
					}
				}
				val runtime = item.cumulativeRunTimeTicks ?: item.runTimeTicks
				if (includeRuntime) runtime?.ticks?.let { BaseItemInfoRowRuntime(it) }
				item.officialRating?.let { InfoRowParentalRating(it) }
				mediaSource?.let { InfoRowMediaDetails(it) }
			}

			BaseItemKind.SERIES -> {
				InfoRowDate(item)
				if (includeRuntime) item.runTimeTicks?.ticks?.let { BaseItemInfoRowRuntime(it) }
				InfoRowSeriesStatus(item)
				item.officialRating?.let { InfoRowParentalRating(it) }
				mediaSource?.let { InfoRowMediaDetails(it) }
			}

			BaseItemKind.PROGRAM -> {
				val context = LocalContext.current
				InfoRowItem(contentDescription = null) {
					Text(item.getProgramSubText(context))
				}

				if (item.isNew()) {
					InfoRowItem(
						contentDescription = null,
						colors = InfoRowColors.Green,
					) {
						Text(stringResource(R.string.lbl_new))
					}
				}

				if (item.isSeries == true && item.isNews != true) {
					InfoRowItem(
						contentDescription = null,
						colors = InfoRowColors.Default,
					) {
						Text(stringResource(R.string.lbl_repeat))
					}
				}

				if (item.isLive == true) {
					InfoRowItem(
						contentDescription = null,
						colors = InfoRowColors.Default,
					) {
						Text(stringResource(R.string.lbl_live))
					}
				}

				if (includeRuntime) item.runTimeTicks?.ticks?.let { BaseItemInfoRowRuntime(it) }
				item.officialRating?.let { InfoRowParentalRating(it) }
				mediaSource?.let { InfoRowMediaDetails(it) }
			}

			BaseItemKind.MUSIC_ARTIST -> {
				// TODO: Appears to always be null? Maybe an API issue?
				val albums = item.albumCount ?: item.childCount ?: 0
				if (albums > 0) {
					InfoRowItem(contentDescription = null) {
						Text(pluralStringResource(R.plurals.albums, albums, albums))
					}
				}
			}

			BaseItemKind.MUSIC_ALBUM -> {
				val artist = item.albumArtist ?: item.albumArtists?.joinToString(", ")
				if (artist != null) {
					InfoRowItem(contentDescription = null) {
						Text(artist)
					}
				}
				InfoRowDate(item)
				val songs = item.songCount ?: item.childCount ?: 0
				if (songs > 0) {
					InfoRowItem(contentDescription = null) {
						Text(pluralStringResource(R.plurals.songs, songs, songs))
					}
				}
			}

			BaseItemKind.PLAYLIST -> {
				val items = item.childCount ?: 0
				if (items > 0) {
					InfoRowItem(contentDescription = null) {
						Text(pluralStringResource(R.plurals.items, items, items))
					}
				}

				val runtime = item.cumulativeRunTimeTicks ?: item.runTimeTicks
				if (includeRuntime) runtime?.ticks?.let { BaseItemInfoRowRuntime(it) }
				item.officialRating?.let { InfoRowParentalRating(it) }
				mediaSource?.let { InfoRowMediaDetails(it) }
			}

			else -> {
				InfoRowDate(item)
				if (includeRuntime) item.runTimeTicks?.ticks?.let { BaseItemInfoRowRuntime(it) }
				item.officialRating?.let { InfoRowParentalRating(it) }
				mediaSource?.let { InfoRowMediaDetails(it) }
			}
		}
	}
}

/**
 * Exposes the [BaseItemInfoRow] composable as Android view.
 */
class BaseItemInfoRowView @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null,
) : AbstractComposeView(context, attrs) {
	private val _item = MutableStateFlow<BaseItemDto?>(null)
	private val _mediaSource = MutableStateFlow<MediaSourceInfo?>(null)
	private val _includeRuntime = MutableStateFlow(false)

	var item: BaseItemDto?
		get() = _item.value
		set(value) {
			_item.value = value
		}

	var mediaSource: MediaSourceInfo?
		get() = _mediaSource.value
		set(value) {
			_mediaSource.value = value
		}

	var includeRuntime: Boolean
		get() = _includeRuntime.value
		set(value) {
			_includeRuntime.value = value
		}

	init {
		isFocusable = false
		descendantFocusability = FOCUS_BLOCK_DESCENDANTS
	}

	@Composable
	override fun Content() {
		val item by _item.collectAsState()
		val mediaSource by _mediaSource.collectAsState()
		val includeRuntime by _includeRuntime.collectAsState()

		item?.let { BaseItemInfoRow(it, mediaSource, includeRuntime) }
	}
}
