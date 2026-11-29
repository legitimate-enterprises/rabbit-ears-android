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
}
