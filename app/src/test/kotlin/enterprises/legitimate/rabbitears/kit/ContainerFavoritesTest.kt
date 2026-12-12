package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import java.time.Instant
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A playlist or collection starred, as its own replica table and the same API call. */
class ContainerFavoritesTest {
    private lateinit var synced: SyncedReplica
    private lateinit var queue: ActionQueue

    private val now = 1_800_000_000_123L

    /**
     * Avery (1) owns Marathon (60) of movies and Mine (61); Bo (2) owns Secret (62). Comet saga (6)
     * holds three movies; Avery stars Marathon and Comet saga.
     */
    @Before
    fun setUp() = runBlocking {
        synced = SyncedReplica.open { db ->
            db.account(1, "Avery")
            db.account(2, "Bo")
            db.item(10, "movie", "Comet", rating = "PG")
            db.item(11, "movie", "Comet II", rating = "PG")
            db.item(12, "movie", "Comet III", rating = "PG")
            db.collection(6, "Comet saga")
            for (movie in listOf(10, 11, 12)) db.collect(movie, 6)
            db.playlist(60, "Marathon", owner = 1)
            db.playlist(61, "Mine", owner = 1)
            db.playlist(62, "Secret", owner = 2)
            db.execute(
                "INSERT INTO favorite_playlist VALUES (?, ?, 5000), (?, ?, 6000)",
                idBytes(1),
                idBytes(60),
                idBytes(2),
                idBytes(62),
            )
            db.execute(
                "INSERT INTO favorite_collection VALUES (?, ?, 7000)",
                idBytes(1),
                idBytes(6),
            )
        }
        queue =
            ActionQueue(
                synced.replica,
                synced.server.api(),
                debounce = { awaitCancellation() },
                now = { Instant.ofEpochMilli(now) },
            )
    }

    @After fun tearDown() = runBlocking { synced.remove() }

    private suspend fun loaded(profile: Int = 1) =
        FavoritesModel(synced.replica, queue, uid(profile)).also {
            synced.replica.profile = uid(profile)
            it.load()
        }

    @Test
    fun theStarsIncludeThePlaylistsAndCollectionsTheProfileMaySee() = runBlocking {
        val avery = loaded()
        assertEquals(listOf(uid(60)), avery.of(FavoriteKind.playlist))
        assertEquals(listOf(uid(6)), avery.of(FavoriteKind.collection))
        assertTrue(uid(60) in avery)
        assertFalse("Bo's star on Bo's own playlist is Bo's", uid(62) in avery)
        assertEquals(listOf(uid(62)), loaded(2).of(FavoriteKind.playlist))
    }

    @Test
    fun starringAPlaylistWritesItsOwnTableAndQueuesTheSameCall() = runBlocking {
        val avery = loaded()
        avery.set(uid(61), true, FavoriteKind.playlist)
        assertEquals(listOf(uid(61), uid(60)), avery.of(FavoriteKind.playlist))
        assertEquals(
            listOf(uid(61)),
            synced.read(
                "SELECT playlist_id FROM favorite_playlist WHERE created_at = $now",
            ) {
                Uid.text(it.getBlob(0))
            },
        )
        assertEquals(
            listOf(
                "putFavorite PUT /profiles/${uid(1)}/favorites/${uid(61)}" +
                    "?at=2027-01-15T08%3A00%3A00.123Z",
            ),
            synced.queued(),
        )
        assertEquals(listOf("favorite_playlist ${uid(1)} ${uid(61)}"), synced.lastTouched())
    }

    @Test
    fun unstarringACollectionDeletesFromItsTable() = runBlocking {
        val avery = loaded()
        avery.set(uid(6), false, FavoriteKind.collection)
        assertFalse(uid(6) in avery)
        assertEquals(
            emptyList<String>(),
            synced.read("SELECT collection_id FROM favorite_collection") {
                Uid.text(it.getBlob(0))
            },
        )
        assertEquals(listOf("favorite_collection ${uid(1)} ${uid(6)}"), synced.lastTouched())
    }
}
