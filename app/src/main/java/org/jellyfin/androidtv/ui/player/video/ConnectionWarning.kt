package org.jellyfin.androidtv.ui.player.video

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.base.CircularProgressIndicator
import org.jellyfin.androidtv.ui.base.Icon
import org.jellyfin.androidtv.ui.base.JellyfinTheme
import org.jellyfin.androidtv.ui.base.LocalTextStyle
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.design.Tokens
import org.jellyfin.playback.core.model.ConnectionState

/**
 * Says in the middle of the picture why it stands still, readable from the sofa. The picture is dimmed
 * behind it and the card has a coloured edge, so it stands out on a dark and on a bright film.
 * Takes no focus.
 *
 * @param missing what is known to be missing, if anything
 */
@Composable
fun ConnectionWarning(
	connection: ConnectionState,
	missing: MissingConnection?,
	modifier: Modifier = Modifier,
) {
	if (connection == ConnectionState.CONNECTED) return
	val isWaiting = connection == ConnectionState.WAITING
	val accent = if (isWaiting) Tokens.Color.colorOrange300 else Tokens.Color.colorRed300
	val shape = RoundedCornerShape(20.dp)

	Box(
		contentAlignment = Alignment.Center,
		modifier = modifier
			.fillMaxSize()
			.background(Tokens.Color.colorBlack.copy(alpha = 0.5f)),
	) {
		Row(
			horizontalArrangement = Arrangement.spacedBy(28.dp),
			verticalAlignment = Alignment.CenterVertically,
			modifier = Modifier
				.widthIn(max = 720.dp)
				.background(JellyfinTheme.colorScheme.surface, shape)
				.border(3.dp, accent, shape)
				.padding(horizontal = 36.dp, vertical = 30.dp),
		) {
			Box(
				contentAlignment = Alignment.Center,
				modifier = Modifier
					.size(96.dp)
					.background(accent, CircleShape),
			) {
				Icon(
					imageVector = ImageVector.vectorResource(R.drawable.ic_wifi_off),
					contentDescription = null,
					tint = Tokens.Color.colorBluegrey900,
					modifier = Modifier.size(60.dp),
				)
			}

			Column(
				verticalArrangement = Arrangement.spacedBy(10.dp),
				modifier = Modifier.weight(1f, fill = false),
			) {
				Line(stringResource(R.string.connection_lost_title), Color.White, 34.sp, FontWeight.Bold)
				if (missing != null) Line(stringResource(missing.explanation), Color.White, 22.sp, FontWeight.SemiBold)
				if (isWaiting) {
					Line(stringResource(R.string.connection_lost_waiting), Tokens.Color.colorBluegrey100, 20.sp)
					Row(
						horizontalArrangement = Arrangement.spacedBy(12.dp),
						verticalAlignment = Alignment.CenterVertically,
					) {
						CircularProgressIndicator(color = accent, modifier = Modifier.size(20.dp))
						Line(stringResource(R.string.connection_lost_trying), accent, 20.sp, FontWeight.SemiBold)
					}
				} else {
					Line(
						text = stringResource(R.string.connection_lost_gave_up),
						color = Tokens.Color.colorBluegrey900,
						size = 20.sp,
						weight = FontWeight.SemiBold,
						modifier = Modifier
							.background(Color.White, CircleShape)
							.padding(horizontal = 20.dp, vertical = 8.dp),
					)
				}
			}
		}
	}
}

@Composable
private fun Line(
	text: String,
	color: Color,
	size: TextUnit,
	weight: FontWeight = FontWeight.Normal,
	modifier: Modifier = Modifier,
) = Text(
	text = text,
	style = LocalTextStyle.current.copy(color = color, fontSize = size, fontWeight = weight),
	modifier = modifier,
)
