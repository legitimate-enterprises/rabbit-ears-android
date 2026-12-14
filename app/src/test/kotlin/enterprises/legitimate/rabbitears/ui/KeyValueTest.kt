package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyValueTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    // The largest font a person may choose keeps each key on one line, and every value in line.
    @Test
    fun theKeyColumnFitsTheLongestKeyAtTheLargestFont() {
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                Column {
                    Text("Audio", Modifier.testTag("alone"))
                    KeyValue("Audio") { Text("Stereo", Modifier.testTag("audio")) }
                    KeyValue("Subtitles") { Text("English", Modifier.testTag("subtitles")) }
                }
            }
        }
        val alone = rule.onNodeWithTag("alone").getUnclippedBoundsInRoot()
        val key = rule.onNodeWithText("Subtitles").getUnclippedBoundsInRoot()
        assertEquals(alone.bottom - alone.top, key.bottom - key.top)
        assertEquals(
            rule.onNodeWithTag("audio").getUnclippedBoundsInRoot().left,
            rule.onNodeWithTag("subtitles").getUnclippedBoundsInRoot().left,
        )
    }
}
