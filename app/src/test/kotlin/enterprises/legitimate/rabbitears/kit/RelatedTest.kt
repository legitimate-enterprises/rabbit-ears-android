package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.CollectionSource
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelatedTest {
    private val fixture = ReplicaFixture()
    private val server = FakeServer()

    @After fun tearDown() = runBlocking { fixture.remove() }

    /**
     * Avery an adult (1) and Kit a kid to PG (3). The Lord of the Rings is TMDB's, by year; Long
     * ones is the household's own; Elsewhere is another household's. Alpha's specials come after
     * its seasons.
     */
    private suspend fun library(rows: (SQLiteConnection) -> Unit = {}): Replica = fixture.v1 { db ->
        db.account(1, "Avery")
        db.account(3, "Kit", kind = "kid", movies = "PG")
        db.item(33, "movie", "The Hobbit", rating = "PG", year = 2012)
        db.item(31, "movie", "The Two Towers", rating = "PG-13", year = 2002)
        db.item(30, "movie", "The Fellowship of the Ring", rating = "PG", year = 2001)
        db.item(32, "movie", "The Return of the King", rating = "PG-13", year = 2003)
        db.item(40, "movie", "Heat", rating = "R", year = 1995)
        db.collection(6, "The Lord of the Rings", "tmdb")
        for (movie in listOf(33, 31, 30, 32)) db.collect(movie, 6)
        db.collection(7, "Long ones")
        for (movie in listOf(40, 32, 31)) db.collect(movie, 7)
        db.collection(8, "Elsewhere", household = 9)
        for (movie in listOf(31, 40)) db.collect(movie, 8)
        db.item(10, "show", "Alpha", rating = "TV-14")
        db.item(16, "season", "Specials", parent = 10, season = 0)
        db.item(17, "episode", "Extra", parent = 16, season = 0, episode = 1)
        db.item(14, "season", "Season 2", parent = 10, season = 2)
        db.item(15, "episode", "Hello", parent = 14, season = 2, episode = 1)
        db.item(11, "season", "Season 1", parent = 10, season = 1)
        db.item(13, "episode", "Second", parent = 11, season = 1, episode = 2)
        db.item(12, "episode", "Pilot", parent = 11, season = 1, episode = 1)
        rows(db)
    }

    private fun model(replica: Replica, profile: Int = 1) =
        CatalogModel(
            server.api(),
            replica,
            ActionQueue(replica, server.api(), debounce = { awaitCancellation() }),
            uid(profile),
        )

    private fun ids(vararg n: Int) = n.map(::uid)

    @Test
    fun eachCollectionHoldsItsOtherFilmsInOrderAndTheNeighborsAreNamed() = runBlocking {
        val related = model(library()).related(uid(31))!!
        assertEquals(
            listOf("The Lord of the Rings", "Long ones"),
            related.collections.map { it.collection.name },
        )
        assertEquals(
            listOf(ids(30, 32, 33), ids(40, 32)),
            related.collections.map { c -> c.items.map { it.id } },
        )
        assertEquals(listOf(4, 3), related.collections.map { it.collection.movieCount })
        assertEquals(
            listOf(CollectionSource.tmdb, CollectionSource.custom),
            related.collections.map { it.collection.source },
        )
        assertEquals(listOf(false, false), related.collections.map { it.collection.customOrder })
        assertTrue(related.similar.isEmpty())
        assertEquals(uid(30), related.previous?.id)
        assertEquals(uid(32), related.next?.id)
        assertTrue("no request is made", server.calls.isEmpty())
    }

    @Test
    fun aKidSeesOnlyWhatTheyMayAndTheNeighborsSkipTheRest() = runBlocking {
        val replica = library()
        assertNull("PG-13 is past Kit's ceiling", model(replica, 3).related(uid(31)))
        val related = model(replica, 3).related(uid(33))!!
        assertEquals(
            listOf("The Lord of the Rings"),
            related.collections.map { it.collection.name },
        )
        assertEquals(listOf(ids(30)), related.collections.map { c -> c.items.map { it.id } })
        assertEquals(2, related.collections.first().collection.movieCount)
        assertEquals("over the two Kit may not see", uid(30), related.previous?.id)
        assertNull(related.next)
    }

    @Test
    fun aCollectionOfMoreThanTenListsTheTenNearestTheFilm() = runBlocking {
        val replica = library { db ->
            for (n in 100..114) db.item(n, "movie", "Film $n", rating = "PG")
            db.collection(9, "Marathon")
            for (n in 100..114) db.collect(n, 9, position = n - 100)
        }
        val early = model(replica).related(uid(102))
        assertEquals(
            ids(100, 101) + (103..110).map(::uid),
            early?.collections?.first()?.items?.map { it.id },
        )
        assertEquals(true, early?.collections?.first()?.collection?.customOrder)
        val late = model(replica).related(uid(113))
        assertEquals(
            (104..112).map(::uid) + uid(114),
            late?.collections?.first()?.items?.map { it.id },
        )
    }

    @Test
    fun anEpisodesNeighborsAreInPlayOrderAndItHasNoCollections() = runBlocking {
        val replica = library()
        val related = model(replica).related(uid(13))!!
        assertTrue(related.collections.isEmpty())
        assertEquals(uid(12), related.previous?.id)
        assertEquals(uid(15), related.next?.id)
        val last = model(replica).related(uid(15))
        assertEquals(uid(13), last?.previous?.id)
        assertEquals("specials come last", uid(17), last?.next?.id)
    }

    @Test
    fun aFilmInNoCollectionHasNoCollectionsAndNoNeighbors() = runBlocking {
        val related =
            model(library { it.item(50, "movie", "Alone", rating = "PG") }).related(uid(50))!!
        assertTrue(related.collections.isEmpty())
        assertNull(related.previous)
        assertNull(related.next)
        assertTrue(Catalog.related(related).isEmpty())
    }

    @Test
    fun anUnreadReplicaOrAnUnknownTitleIsNoAnswer() = runBlocking {
        assertNull(model(fixture.open()).related(uid(31)))
        assertNull(model(library()).related(uid(999)))
        assertTrue(Catalog.related(null).isEmpty())
    }
}
