package enterprises.legitimate.rabbitears.kit

import org.junit.Assert.assertEquals
import org.junit.Test

class ScrubStartTest {
    @Test
    fun theBarStandsAtTheAskedPositionUntilTheStreamIsLoaded() {
        assertEquals(754_000, ScrubStart.position(loaded = false, askedMs = 754_000, outputMs = 0))
        assertEquals(
            760_000,
            ScrubStart.position(loaded = true, askedMs = 754_000, outputMs = 760_000),
        )
        assertEquals(0, ScrubStart.position(loaded = true, askedMs = 754_000, outputMs = 0))
    }

    @Test
    fun theOutputsDurationWinsOnceItReportsOne() {
        assertEquals(7_200_000, ScrubStart.duration(7_200_000, 8_160_000, 5_400_000))
    }

    @Test
    fun theEditionsRuntimeStandsInBeforeTheItemsAndAnUnknownIsZero() {
        assertEquals(8_160_000, ScrubStart.duration(0, 8_160_000, 5_400_000))
        assertEquals(5_400_000, ScrubStart.duration(0, null, 5_400_000))
        assertEquals(0, ScrubStart.duration(0, null, null))
    }
}
