package enterprises.legitimate.rabbitears.ui

import android.view.KeyEvent
import enterprises.legitimate.rabbitears.api.models.DeviceLinkCreated
import enterprises.legitimate.rabbitears.kit.DeviceLinkModel.State
import enterprises.legitimate.rabbitears.kit.DeviceLinkOffer
import java.time.OffsetDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvSignInTextTest {
    @Test
    fun aTelevisionIsThisTvWhateverTheWidth() {
        assertEquals("TV", deviceWord(tv = true, expanded = true))
        assertEquals("TV", deviceWord(tv = true, expanded = false))
        assertEquals("tablet", deviceWord(tv = false, expanded = true))
        assertEquals("phone", deviceWord(tv = false, expanded = false))
    }

    @Test
    fun theLinkStepsNameTheServersLinkPage() {
        assertEquals("media.example.com/link", linkAddress("media.example.com"))
        assertEquals("192.168.1.20:8080/link", linkAddress("192.168.1.20:8080"))
        assertEquals(
            listOf(
                "Scan the code, or open media.example.com/link",
                "Sign in as an adult in your household",
                "Enter this code",
            ),
            linkSteps("media.example.com/link"),
        )
    }

    @Test
    fun theCodeSplitsAtItsDash() {
        assertEquals("7KQ4" to "MNP2", codeParts("7KQ4-MNP2"))
        assertEquals("7KQ4MNP2" to null, codeParts("7KQ4MNP2"))
    }

    @Test
    fun theCountdownReadsMinutesAndSeconds() {
        assertEquals("10:00", countdown(600))
        assertEquals("1:05", countdown(65))
        assertEquals("0:09", countdown(9))
        assertEquals("0:00", countdown(-3))
    }

    @Test
    fun theNumberRowAndThePadBothTypeDigits() {
        assertEquals('0', pinDigit(KeyEvent.KEYCODE_0))
        assertEquals('7', pinDigit(KeyEvent.KEYCODE_7))
        assertEquals('9', pinDigit(KeyEvent.KEYCODE_9))
        assertEquals('0', pinDigit(KeyEvent.KEYCODE_NUMPAD_0))
        assertEquals('3', pinDigit(KeyEvent.KEYCODE_NUMPAD_3))
        assertEquals('9', pinDigit(KeyEvent.KEYCODE_NUMPAD_9))
        assertNull(pinDigit(KeyEvent.KEYCODE_A))
        assertNull(pinDigit(KeyEvent.KEYCODE_DPAD_CENTER))
        assertNull(pinDigit(KeyEvent.KEYCODE_NUMPAD_DOT))
    }

    @Test
    fun theStatusFollowsTheLinkState() {
        val gone = State.Pending(offer())
        assertEquals("Getting a code.", linkStatus(State.Starting, null))
        assertEquals(
            "Waiting for approval. This code expires in 1:05.",
            linkStatus(gone, 65),
        )
        assertEquals("This code expired.", linkStatus(gone, 0))
        assertEquals("This code expired.", linkStatus(State.Expired, null))
        assertEquals("This code was turned down.", linkStatus(State.Denied, null))
        assertEquals("No server.", linkStatus(State.Failed("No server."), null))
    }

    private fun offer() =
        DeviceLinkOffer(
            DeviceLinkCreated(
                "L1",
                "7KQ4-MNP2",
                "/link",
                OffsetDateTime.parse("2026-12-03T10:10:00Z"),
                "tok",
            ),
            "https://x/qr",
        )
}
