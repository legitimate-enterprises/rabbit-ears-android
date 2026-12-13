package enterprises.legitimate.rabbitears.kit

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileColorsTest {
    @Test
    fun theServersEightColorsParseAndAnythingElseFallsBackToTheFirst() {
        assertEquals(8, ProfileColors.PALETTE.size)
        assertEquals(0xFF2E6B5BL, ProfileColors.argb("#2E6B5B"))
        assertEquals(0xFF3C4170L, ProfileColors.argb(null))
        assertEquals(0xFF3C4170L, ProfileColors.argb("teal"))
    }

    @Test
    fun anIdAlonePicksTheColorTheServerShowsFromItsLastByte() {
        assertEquals("#3C4170", ProfileColors.shown("01a26fa1-1b45-7f07-a2f2-1220f6809690"))
        assertEquals("#2E6B5B", ProfileColors.shown("01a26fa1-1f33-76e1-8091-72bb27a30571"))
    }
}
