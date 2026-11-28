package enterprises.legitimate.rabbitears.kit

import org.junit.Assert.assertEquals
import org.junit.Test

class StatusMarksTest {
    @Test
    fun everySubsetComesOutDownloadedSharedSmart() {
        for (bits in 0..7) {
            val d = bits and 1 != 0
            val sh = bits and 2 != 0
            val sm = bits and 4 != 0
            val expected =
                listOfNotNull(
                    StatusMark.Downloaded.takeIf { d },
                    StatusMark.Shared.takeIf { sh },
                    StatusMark.Smart.takeIf { sm },
                )
            assertEquals(expected, statusMarks(d, sh, sm, ordered = false))
        }
    }

    @Test
    fun inYourOrderStaysOutermost() =
        assertEquals(
            listOf(StatusMark.Shared, StatusMark.Smart, StatusMark.Ordered),
            statusMarks(downloaded = false, shared = true, smart = true, ordered = true),
        )
}
