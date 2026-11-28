package enterprises.legitimate.rabbitears.kit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OrderingTest {
    private var shown = listOf("a", "b", "c", "d")
    private val settled = mutableListOf<Pair<String, Int>>()
    private var begun = 0
    private val ordering =
        Ordering<String>({ it }, 100f, { shown }, { shown = it }, { begun++ }) { item, from ->
            settled += item to from
        }

    @Test
    fun aDragMovesARowAPlacePerRowHeightAndSettlesFromWhereItBegan() {
        ordering.start("b")
        assertEquals("b", ordering.dragged)
        assertEquals(1, begun)
        ordering.drag("b", 40f)
        assertEquals(listOf("a", "b", "c", "d"), shown)
        ordering.drag("b", 20f)
        assertEquals(listOf("a", "c", "b", "d"), shown)
        assertEquals(-40f, ordering.offset)
        ordering.drag("b", 100f)
        assertEquals(listOf("a", "c", "d", "b"), shown)
        ordering.end("b")
        assertNull(ordering.dragged)
        assertEquals(listOf("b" to 1), settled)
    }

    @Test
    fun aFlingMovesOnePlaceAtATimeAndStopsAtTheEnds() {
        ordering.start("c")
        ordering.drag("c", 450f)
        assertEquals(listOf("a", "b", "d", "c"), shown)
        ordering.drag("c", 500f)
        assertEquals(listOf("a", "b", "d", "c"), shown)
        ordering.drag("c", -2_000f)
        assertEquals(listOf("a", "b", "c", "d"), shown)
    }

    @Test
    fun aCancelledDragSettlesWhereItIsShown() {
        ordering.start("a")
        ordering.drag("a", 60f)
        ordering.cancel("a")
        assertEquals(listOf("a" to 1), settled)
    }

    @Test
    fun aScreenReaderStepMovesOnePlaceAndSettlesFromItsOldPlace() {
        ordering.step("c", -1)
        assertEquals(listOf("a", "c", "b", "d"), shown)
        ordering.step("a", 1)
        assertEquals(listOf("c", "a", "b", "d"), shown)
        assertEquals(listOf("c" to 2, "a" to 0), settled)
        assertEquals(2, begun)
    }

    @Test
    fun movedPutsTheRowAtItsNewPlace() {
        assertEquals(listOf("b", "c", "a"), listOf("a", "b", "c").moved(0, 2))
        assertEquals(listOf("c", "a", "b"), listOf("a", "b", "c").moved(2, -4))
        assertEquals(listOf("a", "b", "c"), listOf("a", "b", "c").moved(-1, 0))
    }
}
