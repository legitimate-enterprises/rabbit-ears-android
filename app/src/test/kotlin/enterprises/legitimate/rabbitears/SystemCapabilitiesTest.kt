package enterprises.legitimate.rabbitears

import android.content.Context
import android.os.Looper
import android.view.Display
import androidx.test.core.app.ApplicationProvider
import enterprises.legitimate.rabbitears.kit.CapabilityGroup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemCapabilitiesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val heard = mutableListOf<CapabilityGroup>()

    private fun display(qualifiers: String) {
        ShadowDisplayManager.changeDisplay(Display.DEFAULT_DISPLAY, qualifiers)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private val capabilities = run {
        display("w960dp-h540dp-xhdpi")
        SystemCapabilities(context).also { it.onChange = { group -> heard += group } }
    }

    @After fun tearDown() = capabilities.close()

    // A playing station is asked for again on every reported change, and the system reports a
    // display change the facts do not hold as a player starts, so each restart would cause the
    // next.
    @Test
    fun aDisplayChangeTheFactsDoNotHoldIsNotReported() {
        // The same 1920x1080 pixels at another density.
        display("w640dp-h360dp-xxhdpi")
        assertEquals(emptyList<CapabilityGroup>(), heard)
    }

    @Test
    fun aNewScreenSizeIsReportedOnce() {
        display("w1920dp-h1080dp-xhdpi")
        display("w1920dp-h1080dp-xhdpi")
        assertEquals(listOf(CapabilityGroup.Display), heard)
    }
}
