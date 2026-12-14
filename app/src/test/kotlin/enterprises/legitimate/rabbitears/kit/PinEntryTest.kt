package enterprises.legitimate.rabbitears.kit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PinEntryTest {
    private val sent = mutableListOf<String>()

    private suspend fun PinEntry.typeAll(digits: String, submit: suspend (String) -> Unit) =
        digits.map {
            enter(it, submit)
        }

    @Test
    fun theFourthDigitSendsThePinAndSaysWhenItWasTaken() = runBlocking {
        val pin = PinEntry()
        val taken = pin.typeAll("1234") { sent += it }
        assertEquals(listOf(false, false, false, true), taken)
        assertEquals(listOf("1234"), sent)
        assertNull(pin.error)
        assertFalse(pin.enter('x') { sent += it })
        assertEquals(listOf("1234"), sent)
    }

    @Test
    fun aRefusedPinShowsWhyAndEmptiesTheDots() = runBlocking {
        val pin = PinEntry()
        pin.typeAll("1234") { throw AppError.WrongPin }
        assertEquals(AppError.WrongPin, pin.error)
        assertEquals("", pin.digits)
        assertFalse(pin.locked)
        assertFalse(pin.enter('5') { sent += it })
        pin.typeAll("678") { sent += it }
        assertEquals(listOf("5678"), sent)
    }

    @Test
    fun aLockedPinTakesNoMoreDigits() = runBlocking {
        val pin = PinEntry()
        pin.typeAll("1234") { throw AppError.PinLocked }
        assertTrue(pin.locked)
        pin.typeAll("1234") { sent += it }
        assertEquals("", pin.digits)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun aCancelledSendIsNotARefusal() = runBlocking {
        val pin = PinEntry()
        try {
            pin.typeAll("1234") { throw CancellationException("left the screen") }
            fail("cancellation was swallowed")
        } catch (_: CancellationException) {}
        assertNull(pin.error)
    }

    @Test
    fun theDotsAreDescribedByTheDigitsEntered() = runBlocking {
        val pin = PinEntry()
        assertEquals("PIN, 0 of 4 digits entered", pin.description)
        pin.enter('7') {}
        pin.enter('3') {}
        assertEquals("PIN, 2 of 4 digits entered", pin.description)
    }
}
