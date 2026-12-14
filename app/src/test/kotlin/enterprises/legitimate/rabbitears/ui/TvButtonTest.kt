package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.ui.theme.Palette
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TvButtonTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun aFocusedButtonsDetailIsReadableOnItsLightFill() {
        var detail = Color.Unspecified
        rule.setContent {
            val input = LocalInputModeManager.current
            SideEffect { input.requestInputMode(InputMode.Keyboard) }
            TvButton({}, Modifier.testTag("button")) { detail = rowDetail(Palette.dim) }
        }
        assertEquals(Palette.dim, detail)
        rule.onNodeWithTag("button").requestFocus()
        rule.onNodeWithTag("button").assertIsFocused()
        assertEquals(detailColor(true, Palette.dim), detail)
    }

    @Test
    fun aTabsIconSitsAsCloseToItsLabelAsOnAppleTv() {
        rule.setContent {
            TvTab({}, current = false) {
                Box(Modifier.size(14.dp).testTag("icon"))
                Text("Search", Modifier.testTag("label"))
            }
        }
        val icon = rule.onNodeWithTag("icon", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val label = rule.onNodeWithTag("label", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(5.dp, label.left - icon.right)
    }
}
