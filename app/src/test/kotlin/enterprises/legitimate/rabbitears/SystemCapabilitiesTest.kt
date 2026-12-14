package enterprises.legitimate.rabbitears

import android.content.Context
import android.os.Looper
import android.view.Display
import androidx.test.core.app.ApplicationProvider
import enterprises.legitimate.rabbitears.kit.CapabilityGroup
import enterprises.legitimate.rabbitears.kit.FakeServer
import enterprises.legitimate.rabbitears.kit.PlayerModel
import enterprises.legitimate.rabbitears.kit.PlayerModelTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemCapabilitiesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val heard = mutableListOf<CapabilityGroup>()
    // On the main thread, where the screens collect.
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())

    private fun display(qualifiers: String) {
        ShadowDisplayManager.changeDisplay(Display.DEFAULT_DISPLAY, qualifiers)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private val capabilities = run {
        display("w960dp-h540dp-xhdpi")
        SystemCapabilities(context)
    }

    private fun watch() = scope.launch { capabilities.changes.collect { heard += it } }

    private fun ourDisplayListeners(): Int {
        val global =
            ReflectionHelpers.callStaticMethod<Any>(
                Class.forName("android.hardware.display.DisplayManagerGlobal"),
                "getInstance",
            )
        return ReflectionHelpers.getField<List<Any>>(global, "mDisplayListeners").count {
            ReflectionHelpers.getField<Any>(it, "mListener").javaClass.enclosingClass ==
                SystemCapabilities::class.java
        }
    }

    @After fun tearDown() = scope.cancel()

    // A playing station is asked for again on every reported change, and the system reports a
    // display change the facts do not hold as a player starts, so each restart would cause the
    // next.
    @Test
    fun aDisplayChangeTheFactsDoNotHoldIsNotReported() {
        watch()
        // The same 1920x1080 pixels at another density.
        display("w640dp-h360dp-xxhdpi")
        assertEquals(emptyList<CapabilityGroup>(), heard)
    }

    @Test
    fun aNewScreenSizeIsReportedOnce() {
        watch()
        display("w1920dp-h1080dp-xhdpi")
        display("w1920dp-h1080dp-xhdpi")
        assertEquals(listOf(CapabilityGroup.Display), heard)
    }

    // The app's own, which music and downloads only read.
    @Test
    fun readingFactsListensToNothing() {
        capabilities.facts()
        assertEquals(0, ourDisplayListeners())
    }

    @Test
    fun theAppDetailsAndThePlayerShareOneDisplayListener() {
        SystemCapabilities(context).facts()
        // Details' verdict, then the player, on the window's.
        watch()
        PlayerModel(FakeServer().api(), "1", "101", PlayerModelTest.Output(), capabilities, scope)
        assertEquals(1, ourDisplayListeners())
    }

    @Test
    fun theListenerGoesWithTheLastToCollect() {
        val details = scope.launch { capabilities.changes.collect {} }
        val player = watch()
        details.cancel()
        display("w1920dp-h1080dp-xhdpi")
        assertEquals(listOf(CapabilityGroup.Display), heard)
        player.cancel()
        assertEquals(0, ourDisplayListeners())
    }
}
