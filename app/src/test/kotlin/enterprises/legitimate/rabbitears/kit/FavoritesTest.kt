package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import java.time.Instant
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A profile's favorites as the replica holds them, and each star queued as it shows. */
class FavoritesTest {
    private lateinit var synced: SyncedReplica
    private lateinit var queue: ActionQueue

    private val now = 1_800_000_000_123L
    private val start = now - 3_600_000L

    /**
     * Avery an adult (1), Bo an adult hiding kids' content (2) and Kit a kid to PG and TV-Y (3).
     * Dune (20) is PG-13 and Toy Story (30) G; Alpha (10) is TV-Y with a season (11) and an episode
     * (12). Radiohead (40) has In Rainbows (50) with Nude (1) and the explicit Weird Fishes (2);
     * Shop (60) has a video (70). Each star is n minutes after [start], an hour before the queue's
     * clock.
     */
    @Before
    fun setUp() = runBlocking {
        synced = SyncedReplica.open { db ->
            db.account(1, "Avery")
            db.account(2, "Bo", hidingKids = true)
            db.account(3, "Kit", kind = "kid", movies = "PG", tv = "TV-Y")
            db.item(20, "movie", "Dune", rating = "PG-13")
            db.item(30, "movie", "Toy Story", rating = "G")
            db.item(10, "show", "Alpha", rating = "TV-Y")
            db.item(11, "season", "Season 1", parent = 10, season = 1)
            db.item(12, "episode", "Pilot", parent = 11, season = 1, episode = 1)
            db.library(3, "music")
            db.music(40, "artist", "Radiohead", library = 3)
            db.music(50, "album", "In Rainbows", parent = 40, library = 3)
            db.music(1, "song", "Nude", parent = 50, library = 3)
            db.music(2, "song", "Weird Fishes", parent = 50, library = 3)
            db.execute("UPDATE item SET explicit = 1 WHERE id = ${sqlId(2)}")
            db.library(4, "youtube")
            db.music(60, "channel", "Shop", library = 4)
            db.music(70, "video", "Gears", parent = 60, library = 4)
            val stars =
                mapOf(
                    1 to
                        mapOf(
                            20 to 1,
                            30 to 3,
                            10 to 2,
                            11 to 2,
                            12 to 4,
                            40 to 5,
                            50 to 6,
                            1 to 7,
                            2 to 8,
                            70 to 9,
                            60 to 10,
                        ),
                    2 to mapOf(20 to 1, 30 to 2),
                    3 to mapOf(20 to 1, 30 to 2, 1 to 3, 2 to 4),
                )
            for ((profile, items) in stars) for ((item, minute) in items) {
                db.execute(
                    "INSERT INTO favorite VALUES (?, ?, ?)",
                    idBytes(profile),
                    idBytes(item),
                    start + minute * 60_000L,
                )
            }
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

    private suspend fun loaded(profile: Int) =
        FavoritesModel(synced.replica, queue, uid(profile)).also { it.load() }

    private suspend fun starred(profile: Int = 1): Map<String, Long> =
        synced
            .read(
                "SELECT item_id, created_at FROM favorite WHERE account_id = ${sqlId(profile)}",
            ) {
                Uid.text(it.getBlob(0)) to it.getLong(1)
            }
            .toMap()

    @Test
    fun theStarsAreTheProfilesOwnOfWhatItMayOpenMostRecentFirst() = runBlocking {
        val avery = loaded(1)
        assertEquals(listOf(30, 20).map(::uid), avery.of(FavoriteKind.movie))
        assertEquals(listOf(uid(10)), avery.of(FavoriteKind.show))
        assertEquals(listOf(uid(11)), avery.of(FavoriteKind.season))
        assertEquals(listOf(uid(12)), avery.of(FavoriteKind.episode))
        assertEquals(listOf(uid(40)), avery.of(FavoriteKind.artist))
        assertEquals(listOf(uid(50)), avery.of(FavoriteKind.album))
        assertEquals(listOf(2, 1).map(::uid), avery.of(FavoriteKind.song))
        assertEquals(listOf(uid(70)), avery.of(FavoriteKind.video))
        assertEquals(listOf(uid(60)), avery.of(FavoriteKind.channel))
        assertTrue(uid(30) in avery)
        assertTrue(uid(60) in avery)

        val kit = loaded(3)
        assertEquals(
            "Dune is over Kit's ceiling and Weird Fishes explicit",
            listOf(uid(30)),
            kit.of(FavoriteKind.movie),
        )
        assertEquals(listOf(uid(1)), kit.of(FavoriteKind.song))
        assertTrue("a hidden kids' title still shows its star", uid(30) in loaded(2))
    }

    @Test
    fun aStarShowsAtOnceIsPutFirstInItsKindAndKeepsAFirstStar() = runBlocking {
        val bo = loaded(2)
        bo.set(uid(10), true)
        bo.set(uid(20), true)
        assertNull(bo.error)
        assertEquals(listOf(uid(10)), bo.of(FavoriteKind.show))
        assertEquals(listOf(30, 20).map(::uid), bo.of(FavoriteKind.movie))
        val rows = starred(2)
        assertEquals(now, rows[uid(10)])
        assertEquals("a favorite keeps its first instant", start + 60_000, rows[uid(20)])
        val at = "?at=2027-01-15T08%3A00%3A00.123Z"
        assertEquals(
            listOf(10, 20).map { "putFavorite PUT /profiles/${uid(2)}/favorites/${uid(it)}$at" },
            synced.read(
                "SELECT operation_id || ' ' || method || ' ' || path FROM queue.action ORDER BY seq",
            ) {
                it.getText(0)
            },
        )
        assertEquals(
            listOf(listOf("favorite", uid(2), uid(20))),
            synced.read(
                "SELECT table_name, key1, key2 FROM queue.action_touch " +
                    "WHERE action = (SELECT MAX(seq) FROM queue.action)",
            ) {
                listOf(it.getText(0), it.getText(1), it.getText(2))
            },
        )
        assertTrue("nothing goes until the queue flushes", synced.server.calls.isEmpty())
    }

    @Test
    fun anUnstarGoesAtOnceButLeavesAStarMadeLater() = runBlocking {
        synced.replica.write { db ->
            db.execute(
                "UPDATE favorite SET created_at = ? WHERE account_id = ${sqlId(1)} " +
                    "AND item_id = ${sqlId(10)}",
                now + 1,
            )
        }
        val avery = loaded(1)
        avery.set(uid(20), false)
        avery.set(uid(10), false)
        assertNull(avery.error)
        assertFalse(uid(20) in avery)
        assertTrue("starred after the unstar", uid(10) in avery)
        assertEquals(now + 1, starred()[uid(10)])
        assertEquals(
            listOf(20, 10).map {
                "deleteFavorite DELETE /profiles/${uid(1)}/favorites/${uid(it)}" +
                    "?at=2027-01-15T08%3A00%3A00.123Z"
            },
            synced.read("SELECT operation_id || ' ' || method || ' ' || path FROM queue.action") {
                it.getText(0)
            },
        )
    }

    @Test
    fun aKidStarsAsThemself() = runBlocking {
        val kit = loaded(3)
        kit.set(uid(10), true)
        assertTrue(uid(10) in kit)
        assertEquals(setOf(uid(10), uid(20), uid(30), uid(1), uid(2)), starred(3).keys)
        assertEquals(
            listOf("/profiles/${uid(3)}/favorites/${uid(10)}"),
            synced.read("SELECT path FROM queue.action") { it.getText(0).substringBefore('?') },
        )
    }

    @Test
    fun aToggleStarsWhatIsNotStarredAndUnstarsWhatIs() = runBlocking {
        val bo = loaded(2)
        bo.toggle(uid(1))
        bo.toggle(uid(20))
        assertNull(bo.error)
        assertTrue(uid(1) in bo)
        assertFalse(uid(20) in bo)
        assertEquals(
            listOf(
                "putFavorite /profiles/${uid(2)}/favorites/${uid(1)}",
                "deleteFavorite /profiles/${uid(2)}/favorites/${uid(20)}",
            ),
            synced.read("SELECT operation_id || ' ' || path FROM queue.action ORDER BY seq") {
                it.getText(0).substringBefore('?')
            },
        )
    }

    @Test
    fun anUnreadableReplicaHoldsNoStars() = runBlocking {
        val other = ReplicaFixture()
        try {
            val empty = FavoritesModel(other.open(), queue, uid(1))
            empty.load()
            assertTrue(empty.of(FavoriteKind.movie).isEmpty())
        } finally {
            other.remove()
        }
    }
}
