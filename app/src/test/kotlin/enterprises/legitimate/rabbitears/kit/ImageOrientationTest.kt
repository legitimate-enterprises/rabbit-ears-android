package enterprises.legitimate.rabbitears.kit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ImageOrientationTest {
    /** Three wide, two tall, every pixel distinct: 1 2 3 over 4 5 6. */
    private val photo = Pixels(3, 2, intArrayOf(1, 2, 3, 4, 5, 6))

    private fun upright(orientation: Int): Pair<List<Int>, List<Int>> =
        ImageOrientation.upright(photo, orientation).let {
            listOf(it.width, it.height) to it.argb.toList()
        }

    @Test
    fun eachOrientationTurnsThePhotoUprightAsExifDefinesIt() {
        assertEquals("mirrored", listOf(3, 2) to listOf(3, 2, 1, 6, 5, 4), upright(2))
        assertEquals("upside down", listOf(3, 2) to listOf(6, 5, 4, 3, 2, 1), upright(3))
        assertEquals("flipped", listOf(3, 2) to listOf(4, 5, 6, 1, 2, 3), upright(4))
        assertEquals("transposed", listOf(2, 3) to listOf(1, 4, 2, 5, 3, 6), upright(5))
        assertEquals(
            "a quarter turn clockwise",
            listOf(2, 3) to listOf(4, 1, 5, 2, 6, 3),
            upright(6),
        )
        assertEquals("transversed", listOf(2, 3) to listOf(6, 3, 5, 2, 4, 1), upright(7))
        assertEquals("a quarter turn back", listOf(2, 3) to listOf(3, 6, 2, 5, 1, 4), upright(8))
    }

    @Test
    fun anUprightOrUndefinedOrientationLeavesThePhotoAlone() {
        listOf(0, 1, 9, -1).forEach { assertSame(photo, ImageOrientation.upright(photo, it)) }
    }
}
