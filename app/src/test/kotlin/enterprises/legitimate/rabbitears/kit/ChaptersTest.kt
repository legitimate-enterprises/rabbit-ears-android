package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Chapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChaptersTest {
    /** Out of order, untitled in the middle, with an end that leaves a hole before the next. */
    private val chapters =
        Chapters(
            listOf(
                Chapter("c", 2, 600_000, 900_000, "Night Crossing"),
                Chapter("a", 0, 0, 200_000, "Low Tide"),
                Chapter("b", 1, 300_000, 600_000, " "),
            ),
        )

    @Test
    fun fewerThanTwoIsNone() {
        assertTrue(Chapters(emptyList()).list.isEmpty())
        val one = Chapters(listOf(Chapter("a", 0, 0, 900_000, "Whole")))
        assertTrue(one.list.isEmpty())
        assertEquals(-1, one.at(10_000))
        assertNull(one.next(10_000))
        assertNull(one.previous(10_000))
    }

    @Test
    fun theChapterAtIsTheLastStartedAtOrBefore() {
        assertEquals(listOf("a", "b", "c"), chapters.list.map { it.id })
        assertEquals(0, chapters.at(0))
        // Past chapter one's end, before chapter two's start.
        assertEquals(0, chapters.at(250_000))
        assertEquals(1, chapters.at(300_000))
        assertEquals(2, chapters.at(5_000_000))
    }

    @Test
    fun anUntitledChapterIsNamedByNumber() {
        assertEquals("Low Tide", chapters.name(0))
        assertEquals("Chapter 2", chapters.name(1))
    }

    @Test
    fun aScreenReaderHearsTheNumberOnce() {
        assertEquals("Chapter 1 of 3, Low Tide", chapters.spoken(0))
        assertEquals("Chapter 2 of 3", chapters.spoken(1))
        assertEquals("Chapter 3 of 3, Night Crossing, from 10:00", chapters.described(2))
    }

    @Test
    fun nextIsTheFirstStartAfterAndNoneOnTheLast() {
        assertEquals(300_000L, chapters.next(0))
        assertEquals(600_000L, chapters.next(300_000))
        assertNull(chapters.next(600_000))
    }

    @Test
    fun previousRestartsPastThreeSecondsElseGoesBackOne() {
        assertEquals(300_000L, chapters.previous(303_001))
        assertEquals(0L, chapters.previous(303_000))
        assertEquals(0L, chapters.previous(300_000))
        // The first chapter restarts too, but within its first 3 s there is nothing previous.
        assertEquals(0L, chapters.previous(3_001))
        assertNull(chapters.previous(3_000))
        assertNull(chapters.previous(0))
    }

    @Test
    fun beforeTheFirstStartThereIsNoChapterAndNothingPrevious() {
        val late = Chapters(listOf(Chapter("a", 0, 5_000, 60_000), Chapter("b", 1, 60_000, 90_000)))
        assertEquals(-1, late.at(1_000))
        assertNull(late.previous(1_000))
        assertEquals(5_000L, late.next(1_000))
    }
}
