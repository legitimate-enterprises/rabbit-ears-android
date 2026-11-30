package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.PlaylistEntry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CollectionsTest {
    private lateinit var synced: SyncedReplica
    private lateinit var model: CollectionsModel
    private val server
        get() = synced.server

    /**
     * Household 7's Movie night (7, empty) and Rainy days (8), TMDB's Comet saga (6, three movies)
     * and Solo (5, one), and Elsewhere (9) of another household. Kit (2) is a kid under PG.
     */
    @Before
    fun setUp() = runBlocking {
        synced = SyncedReplica.open { db ->
            db.account(1, "Avery")
            db.account(2, "Kit", kind = "kid", movies = "PG")
            db.item(10, "movie", "Comet", rating = "PG", year = 2016)
            db.item(11, "movie", "Comet II", rating = "R", year = 2019)
            db.item(12, "movie", "Comet III", rating = "PG", year = 2012)
            db.item(13, "movie", "Puddles", rating = "G")
            db.collection(6, "Comet saga", "tmdb")
            db.collection(5, "Solo", "tmdb")
            db.collection(7, "Movie night")
            db.collection(8, "Rainy days")
            db.collection(9, "Elsewhere", household = 8)
            for (movie in listOf(10, 11, 12)) db.collect(movie, 6)
            db.collect(13, 5)
            db.collect(13, 8)
            db.collect(10, 9)
        }
        model = synced.collections()
        model.load()
    }

    @After fun tearDown() = runBlocking { synced.remove() }

    private fun ids(vararg n: Int) = n.map(::uid)

    @Test
    fun loadsWhatTheHouseholdAndProfileMaySeeByName() = runBlocking {
        assertTrue(model.loaded)
        assertEquals(ids(6, 7, 8), model.collections.map { it.id })
        assertEquals(
            listOf("3 movies", "0 movies", "1 movie"),
            model.collections.map { it.caption },
        )
        assertEquals(listOf(600L, null, null), model.collections.map { it.tmdbId })
        assertEquals(listOf(null, uid(7), uid(7)), model.collections.map { it.householdId })
        assertEquals("Three of them.", model.collections.first().overview)
        assertNull(model.error)
        assertTrue("no request is made", server.calls.isEmpty())

        val kid = synced.collections(2)
        kid.load()
        assertEquals(
            "a kid sees none without a movie it may see",
            ids(6, 8),
            kid.collections.map { it.id },
        )
        assertEquals(listOf(2, 1), kid.collections.map { it.movieCount })
    }

    @Test
    fun beforeTheFirstSnapshotNothingIsLoaded() = runBlocking {
        val empty = ReplicaFixture()
        try {
            val unread = CollectionsModel(empty.open(), uid(1))
            unread.load()
            assertFalse(unread.loaded)
            assertNull(unread.error)
        } finally {
            empty.remove()
        }
    }

    @Test
    fun moviesComeInReleaseOrderAndOnlyThoseTheProfileMaySee() = runBlocking {
        assertEquals(ids(12, 10, 11), model.movies(uid(6))!!.map { it.id })
        assertEquals(ids(12, 10), synced.collections(2).movies(uid(6))!!.map { it.id })
        assertNull("another household's", model.movies(uid(9)))
        assertNotNull(model.error)
    }

    @Test
    fun aCollectionReachedByALinkIsReadWithItsMovies() = runBlocking {
        val fresh = synced.collections()
        assertEquals(ids(13), fresh.movies(uid(8))!!.map { it.id })
        assertEquals(listOf("Rainy days"), fresh.collections.map { it.name })
    }

    @Test
    fun gettingOneNotYetListedAddsItAndOneUnseenIsNone() = runBlocking {
        val fresh = synced.collections()
        assertEquals(uid(6), fresh.get(uid(6))?.id)
        assertEquals(ids(6), fresh.collections.map { it.id })
        assertNull(fresh.get(uid(9)))
        assertNotNull(fresh.error)
    }

    @Test
    fun aMoviesCollectionsAreThoseHoldingItThatTheProfileMaySee() = runBlocking {
        assertEquals(
            "Solo holds too few to show",
            listOf("Rainy days"),
            model.ofMovie(uid(13)).map { it.name },
        )
        assertEquals(listOf("Comet saga"), model.ofMovie(uid(11)).map { it.name })
        assertEquals(
            "a movie the profile may not open names none",
            emptyList<String>(),
            synced.collections(2).ofMovie(uid(11)).map { it.name },
        )
    }

    @Test
    fun aHandOrderedCollectionKeepsItsOrderWhateverTheYears() = runBlocking {
        synced.replica.write { db ->
            db.collect(10, 7, position = 1)
            db.collect(11, 7, position = 0)
            db.collect(12, 7, position = 2)
        }
        model.load()
        assertEquals(true, model.collections.first { it.id == uid(7) }.customOrder)
        assertEquals(ids(11, 10, 12), model.movies(uid(7))!!.map { it.id })
    }

    @Test
    fun aCollectionEntryReadsAsOneRow() {
        val theirs = Json.collection("2", "Dark Harbor saga", "tmdb", 3)
        val entry =
            Serializer.kotlinxSerializationJson.decodeFromString(
                PlaylistEntry.serializer(),
                """{"id":"4","playlistId":"1","position":0,"collectionId":"2","kind":"collection",""" +
                    """"itemCount":3,"durationMs":0,"addedAt":"${Json.T}","createdAt":"${Json.T}",""" +
                    """"modifiedAt":"${Json.T}","collection":$theirs}""",
            )
        assertEquals("Dark Harbor saga", entry.title)
        assertEquals("3 movies", entry.caption)
        assertNull(entry.artId)
    }
}
