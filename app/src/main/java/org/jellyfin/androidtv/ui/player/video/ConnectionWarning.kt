package org.jellyfin.androidtv.ui.player.video

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.base.Icon
import org.jellyfin.androidtv.ui.base.LocalTextStyle
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.playback.core.model.ConnectionState

/** Says in the middle of the picture why it stands still, readable from the sofa. Takes no focus. */
@Composable
fun ConnectionWarning(
	connection: ConnectionState,
	modifier: Modifier = Modifier,
) {
	val explanation = when (connection) {
		ConnectionState.CONNECTED -> return
		ConnectionState.WAITING -> R.string.connection_lost_waiting
		ConnectionState.LOST -> R.string.connection_lost_gave_up
	}

	Column(
		horizontalAlignment = Alignment.CenterHorizontally,
		verticalArrangement = Arrangement.spacedBy(12.dp),
		modifier = modifier
			.widthIn(max = 640.dp)
			.background(Color.Black.copy(alpha = 0.85f), RoundedCornerShape(16.dp))
			.padding(horizontal = 40.dp, vertical = 28.dp),
	) {
		Icon(
			imageVector = ImageVector.vectorResource(R.drawable.ic_error),
			contentDescription = null,
			tint = Color.White,
			modifier = Modifier.size(56.dp),
		)
		Text(
			text = stringResource(R.string.connection_lost_title),
			style = LocalTextStyle.current.copy(color = Color.White, fontSize = 32.sp, textAlign = TextAlign.Center),
		)
		Text(
			text = stringResource(explanation),
			style = LocalTextStyle.current.copy(color = Color.White, fontSize = 20.sp, textAlign = TextAlign.Center),
		)
	}
}
