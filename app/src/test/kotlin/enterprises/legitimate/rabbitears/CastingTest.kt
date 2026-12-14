package enterprises.legitimate.rabbitears

import android.content.Context
import android.content.ContextWrapper
import com.google.android.gms.cast.framework.CastContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CastingTest {
    private class FakeSdk : CastSdk {
        val calls = mutableListOf<String>()

        override fun start(context: Context, done: (CastContext?) -> Unit) {
            calls += "start"
        }

        override fun pick(context: Context, cast: CastContext) {
            calls += "pick"
        }
    }

    private val sdk = FakeSdk()
    private val screen: Context = ContextWrapper(null)

    @Before
    fun setUp() {
        Casting.reset(sdk, "4F8B3483")
    }

    @After
    fun tearDown() {
        Casting.reset(GoogleCast, CAST_RECEIVER_APP_ID)
    }

    /** What app start and an open player read of Casting, without a press. */
    @Test
    fun launchAndPlayerReachNoSdk() {
        assertNull(Casting.receiver)
        assertNull(Casting.videoSession)
        assertFalse(Casting.ready)
        assertTrue(Casting.showsButton(tv = false, PUBLIC))
        assertEquals(emptyList<String>(), sdk.calls)
    }

    @Test
    fun placeholderHidesTheButtonAndReachesNoSdkOnAPress() {
        for (id in listOf("REPLACE_ME", "", " ")) {
            Casting.reset(sdk, id)
            assertFalse(Casting.showsButton(tv = false, PUBLIC))
            Casting.press(screen)
            assertEquals(emptyList<String>(), sdk.calls)
        }
    }

    // The receiver, an https page, reaches the server only at its https public address.
    @Test
    fun withoutAnHttpsPublicAddressThereIsNoButton() {
        for (url in listOf(null, "", "http://media.example.com", "media.example.com")) {
            assertFalse(url, Casting.showsButton(tv = false, url))
        }
        assertTrue(Casting.showsButton(tv = false, "HTTPS://media.example.com/"))
    }

    @Test
    fun aTvShowsNoButton() {
        assertFalse(Casting.showsButton(tv = true, PUBLIC))
    }

    @Test
    fun pressesInitializeOnce() {
        Casting.press(screen)
        Casting.press(screen)
        assertEquals(listOf("start"), sdk.calls)
    }

    @Test
    fun anUnavailableSdkHidesTheButton() {
        val failing =
            object : CastSdk {
                var starts = 0

                override fun start(context: Context, done: (CastContext?) -> Unit) {
                    starts++
                    done(null)
                }

                override fun pick(context: Context, cast: CastContext) = Unit
            }
        Casting.reset(failing, "4F8B3483")
        Casting.press(screen)
        Casting.press(screen)
        assertEquals(1, failing.starts)
        assertFalse(Casting.showsButton(tv = false, PUBLIC))
    }

    private companion object {
        const val PUBLIC = "https://media.example.com"
    }
}
