package enterprises.legitimate.rabbitears.kit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RereadsTest {
    private var now = 1_000_000L
    private val shown = setOf(uid(20), uid(21))

    private fun rereads(aggregate: Boolean) = Rereads(aggregate, now = { now })

    @Test
    fun aScreenOfItemsIgnoresAChangeToAnotherItemAndReadsAtOnceOnAMatch() {
        val screen = rereads(aggregate = false)

        assertFalse(screen.heard(setOf(uid(30)), shown))
        assertNull("nothing waits", screen.due())
        assertTrue(screen.heard(setOf(uid(30), uid(21)), shown))
        assertTrue("every item", screen.heard(null, shown))
    }

    @Test
    fun anAggregateListReadsAtMostOncePerMinuteAndOnlyAfterAChange() {
        val list = rereads(aggregate = true)
        assertNull("no change, no read", list.due())

        now += 10_000
        assertFalse(list.heard(setOf(uid(30)), emptySet()))
        assertEquals(50_000L, list.due())
        now += 20_000
        list.heard(setOf(uid(31)), emptySet())
        assertEquals("a second change waits for the same read", 30_000L, list.due())

        now += 30_000
        assertEquals(0L, list.due())
        list.read()
        assertNull(list.due())
        now += 1_000
        list.heard(setOf(uid(32)), emptySet())
        assertEquals(59_000L, list.due())
    }

    @Test
    fun aChangeMissedWhileHiddenReadsOnceOnBecomingVisible() {
        val list = rereads(aggregate = true)
        list.shown(false)
        list.heard(setOf(uid(30)), emptySet())
        assertNull("hidden, it waits", list.due())

        list.shown(true)
        assertEquals(0L, list.due())
        list.read()
        list.shown(false)
        list.shown(true)
        assertNull("once", list.due())
    }

    @Test
    fun aMatchCountsAsTheAggregatesRead() {
        val home = rereads(aggregate = true)
        now += 61_000
        home.heard(setOf(uid(30)), shown)
        assertEquals(0L, home.due())
        assertTrue(home.heard(setOf(uid(20)), shown))
        assertNull("the match read it", home.due())
    }

    @Test
    fun onlyAWatchSortOrFilterRereadsAList() {
        assertFalse(Rereads.watchDerived(VideoSort.Newest, emptySet()))
        assertFalse(Rereads.watchDerived(SongSort.Title, setOf(ListFilter.Favorites)))
        assertTrue(Rereads.watchDerived(VideoSort.Played, emptySet()))
        assertTrue(Rereads.watchDerived(SongSort.Popular, emptySet()))
        assertTrue(Rereads.watchDerived(VideoSort.Title, setOf(ListFilter.Unwatched)))
        assertTrue(Rereads.watchDerived(VideoSort.Title, setOf(ListFilter.InProgress)))
    }
}
