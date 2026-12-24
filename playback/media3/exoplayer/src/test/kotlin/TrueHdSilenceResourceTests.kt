package org.jellyfin.playback.media3.exoplayer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The silence is read from the app's resources, as on the box. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrueHdSilenceResourceTests {
	@Test
	fun `every stored silence can be read and used`() {
		val silences = TrueHdMatAudioSink.loadSilences(ApplicationProvider.getApplicationContext<Context>())
		assertEquals(listOf(128, 128), silences.map { it.units.size })
	}
}
