package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.PlaylistPlayOrderItem
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpNextTest {
    private val fixture = ReplicaFixture()

    @After fun tearDown() = runBlocking { fixture.remove() }

    /** An edition of [item] with one file, gone when [missing]. */
    private fun SQLiteConnection.playable(item: Int, missing: Boolean = false) {
        edition(1000 + item, of = item)
        file(1000 + item, 1000 + item, missing)
    }

    /**
     * Avery (1) and Sam (2). Alpha's S1 E2 has its file gone; Dune comes before Dune Part Two in
     * TMDB's collection; Shop's videos are by publish date; Sam's playlist 4 is not shared with
     * Avery.
     */
    private suspend fun library(rows: (SQLiteConnection) -> Unit = {}): Replica = fixture.v1 { db ->
        db.account(1, "Avery")
        db.account(2, "Sam")
        db.item(10, "show", "Alpha", rating = "TV-14")
        db.item(11, "season", "Season 1", parent = 10, season = 1)
        db.item(21, "episode", "Pilot", parent = 11, season = 1, episode = 1)
        db.item(22, "episode", "Gone", parent = 11, season = 1, episode = 2)
        db.item(23, "episode", "Third", parent = 11, season = 1, episode = 3)
        db.playable(21)
        db.playable(22, missing = true)
        db.playable(23)
        db.item(30, "movie", "Dune Part Two", rating = "PG-13", year = 2024)
        db.item(31, "movie", "Dune", rating = "PG-13", year = 2021)
        db.playable(30)
        db.collection(6, "Dune")
        db.collect(30, 6)
        db.collect(31, 6)
        db.library(4, "youtube")
        db.channel(50, "Shop")
        db.video(41, "New", 50, published = "2026-01-02T00:00:00Z")
        db.video(40, "Old", 50, published = "2026-01-01T00:00:00Z")
        db.playable(41)
        rows(db)
    }

    private suspend fun next(
        replica: Replica,
        item: Int,
        run: PlaylistRun? = null,
        plays: (String) -> Boolean = { true },
    ) = upNext(replica, uid(1), uid(item), run, plays)

    private fun row(item: Int, kind: String = "episode") =
        Serializer.kotlinxSerializationJson.decodeFromString<PlaylistPlayOrderItem>(
            """{"entryId":"${uid(item)}","itemId":"${uid(item)}","kind":"$kind"}""",
        )

    @Test
    fun theNextEpisodeWithAFilePlaysFromTheStart() = runBlocking {
        val next = next(library(), 21)
        assertEquals(
            "over the one whose file is gone",
            UpNextPlay("Alpha · S1 E3 · Third", uid(23), null, null),
            next,
        )
    }

    @Test
    fun anUntitledEpisodeIsNamedByItsCodeOnce() = runBlocking {
        val replica = library {
            it.item(24, "episode", "S01E04", parent = 11, season = 1, episode = 4)
            it.playable(24)
        }
        assertEquals("Alpha · S1 E4", next(replica, 23)?.title)
    }

    @Test
    fun aFilmIsFollowedByTheNextInItsCollectionAndAVideoByTheNextPublished() = runBlocking {
        val replica = library()
        assertEquals(UpNextPlay("Dune Part Two", uid(30), null, null), next(replica, 31))
        assertEquals(UpNextPlay("New", uid(41), null, null), next(replica, 40))
    }

    @Test
    fun aPlaylistPlaysItsNextRowWithAFileNamingItsEdition() = runBlocking {
        val replica = library { db ->
            for (n in 60..62) db.item(n, "movie", "T$n", rating = "PG")
            db.playable(60)
            db.playable(61, missing = true)
            db.edition(620, of = 62)
            db.file(620, 620)
            db.edition(621, of = 62, tag = "Extended")
            db.file(621, 621)
            db.playlist(3, "Mix", owner = 1, kind = "video")
            db.entry(70, 3, item = 60, rank = "a0")
            db.entry(71, 3, item = 61, rank = "a1")
            db.entry(72, 3, item = 62, rank = "a2", edition = 621)
            db.entry(73, 3, item = 60, rank = "a3")
        }
        val rows = listOf(60, 61, 62, 60).map { row(it, "movie") }
        val next = next(replica, 60, PlaylistRun(uid(3), rows, 0))
        assertEquals("T62 · Extended", next?.title)
        assertEquals(2, next?.run?.index)
        assertEquals(uid(62), next?.itemId)
        assertNull(
            "the last row has nothing after it",
            next(replica, 60, PlaylistRun(uid(3), rows, 3)),
        )
    }

    @Test
    fun aShuffleFollowsItsOwnRowsToItsEndWithNoPlaylist() = runBlocking {
        val replica = library()
        val rows = listOf(23, 22, 21).map { row(it) }
        val next = next(replica, 23, PlaylistRun(null, rows, 0))
        assertEquals("over the one whose file is gone", "Alpha · S1 E1 · Pilot", next?.title)
        assertEquals(uid(21), next?.itemId)
        assertEquals(2, next?.run?.index)
        assertNull(next?.run?.playlistId)
        assertNull(next?.editionId)
        assertNull(
            "the last row ends it, though the show has Third after Pilot",
            next(replica, 21, PlaylistRun(null, rows, 2)),
        )
    }

    @Test
    fun aPlaylistNotSharedWithTheProfileOffersNothing() = runBlocking {
        val replica = library { db ->
            for (n in 60..61) db.item(n, "movie", "T$n", rating = "PG")
            db.playable(61)
            db.playlist(4, "Sam's", owner = 2, kind = "video")
            db.entry(70, 4, item = 60, rank = "a0")
            db.entry(71, 4, item = 61, rank = "a1")
        }
        val rows = listOf(60, 61).map { row(it, "movie") }
        assertNull(next(replica, 60, PlaylistRun(uid(4), rows, 0)))
    }

    @Test
    fun onlyWhatTheDeviceCanPlayIsOffered() = runBlocking {
        val replica = library { db ->
            db.item(24, "episode", "Fourth", parent = 11, season = 1, episode = 4)
            db.playable(24)
        }
        val onDevice = setOf(uid(24))
        assertNull(
            "Third is not on the device, and Fourth is not skipped to",
            next(replica, 21) { it in onDevice },
        )
        val rows = listOf(21, 23, 24).map { row(it) }
        val next = next(replica, 21, PlaylistRun(null, rows, 0)) { it in onDevice }
        assertEquals("a run skips the rows the device lacks", uid(24), next?.itemId)
        assertEquals(2, next?.run?.index)
    }

    @Test
    fun nothingNextOrNothingReadIsNull() = runBlocking {
        assertNull(next(library(), 23))
        val empty = ReplicaFixture()
        try {
            assertNull(next(empty.open(), 21))
        } finally {
            empty.remove()
        }
    }

    @Test
    fun aCollectionRunContinuesInTheCollectionAndNamesItsPlace() = runBlocking {
        val replica = library()
        val rows = listOf(row(31, "movie"), row(30, "movie"))
        val run = PlaylistRun(null, rows, 0, collectionId = uid(6), name = "Dune")
        assertEquals("1 of 2 in Dune", run.place)
        val next = next(replica, 31, run)!!
        assertEquals(uid(30), next.itemId)
        assertEquals(uid(6), next.run?.collectionId)
        assertEquals("2 of 2 in Dune", next.run?.place)
    }
}
