package enterprises.legitimate.rabbitears

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The video session lives while the screen is started, and a released one frees the keys. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoSessionEffectTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val player = ExoPlayer.Builder(context).build()
    private val controls = VideoControls("Alien", stop = {})

    @After fun tearDown() = player.release()

    /** Sessions have unique ids, so a second one built while the first lives is refused. */
    private fun held(): Boolean = runCatching {
        videoSession(context, player) { controls }.release()
    }
        .isFailure

    @Test
    fun theSessionIsCreatedOnEnterAndReleasedOnDispose() {
        var shown by mutableStateOf(false)
        rule.setContent { if (shown) VideoSessionEffect(player, controls) }
        assertFalse(held())

        shown = true
        rule.waitForIdle()
        assertTrue(held())

        shown = false
        rule.waitForIdle()
        assertFalse(held())
    }

    @Test
    fun theSessionIsReleasedWhenTheScreenStopsAndCreatedAgainWhenItStarts() {
        rule.setContent { VideoSessionEffect(player, controls) }
        assertTrue(held())

        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertFalse(held())

        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertTrue(held())
    }
}
