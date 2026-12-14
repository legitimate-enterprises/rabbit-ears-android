package enterprises.legitimate.rabbitears.kit

import org.junit.Assert.assertEquals
import org.junit.Test

class BackoffTest {
    @Test
    fun theWaitDoublesFromTheFirstAndStopsAtTheLongest() {
        val waits = generateSequence(Backoff.FIRST, Backoff::next).take(8).toList()
        assertEquals(
            listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L, 30_000L),
            waits,
        )
    }
}
