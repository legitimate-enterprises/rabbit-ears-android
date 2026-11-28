package enterprises.legitimate.rabbitears.kit

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadedFilterTest {
    private val filter = DownloadedFilter()

    @Test fun itIsOffByDefault() = assertFalse(filter.on)

    @Test
    fun goingOfflineTurnsItOnOnceAndTheServerReturningTurnsItOff() {
        filter.offline(true)
        assertTrue(filter.on)
        filter.offline(false)
        assertFalse(filter.on)
    }

    @Test
    fun aHandChangeWhileOfflineIsKeptWhenTheServerReturns() {
        filter.offline(true)
        filter.toggle()
        assertFalse(filter.on)
        filter.offline(true)
        assertFalse("the same state again is not a second going offline", filter.on)
        filter.toggle()
        filter.offline(false)
        assertTrue(filter.on)
    }

    @Test
    fun aChoiceMadeBeforeGoingOfflineStays() {
        filter.toggle()
        filter.offline(true)
        filter.offline(false)
        assertTrue(filter.on)
    }
}
