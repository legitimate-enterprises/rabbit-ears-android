package enterprises.legitimate.rabbitears.kit

import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Test

class StationClockTest {
    @Test
    fun aClockIsTwoDigitHoursAndMinutes() {
        assertEquals("00:00", StationRows.clock(0))
        assertEquals("09:05", StationRows.clock(9 * 60 + 5))
        assertEquals("23:59", StationRows.clock(23 * 60 + 59))
    }

    @Test
    fun aTimeOfDayReadsTheClockAndFallsBackToMidnight() {
        assertEquals(LocalTime.of(9, 5), StationRows.timeOfDay("09:05"))
        assertEquals(LocalTime.of(23, 59), StationRows.timeOfDay("23:59"))
        assertEquals(LocalTime.MIDNIGHT, StationRows.timeOfDay("24:00"))
        assertEquals(LocalTime.MIDNIGHT, StationRows.timeOfDay("not a time"))
        assertEquals(LocalTime.MIDNIGHT, StationRows.timeOfDay(""))
    }
}
