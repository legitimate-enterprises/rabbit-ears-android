package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.PlaylistEntryKind
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PlaylistEntriesTest {
    private lateinit var synced: SyncedReplica
    private lateinit var model: PlaylistsModel

    /**
     * Avery (1) owns Sunday drive (3, music) and Movie night (4, movies), shared with Kit (2), a
     * kid under PG; Ann (9) shares Ours (6, tv) with household 7, and Other (7) with no one here.
     */
    @Before
    fun setUp() = runBlocking {
        synced = SyncedReplica.open { db ->
            db.account(1, "Avery")
            db.account(2, "Kit", kind = "kid", movies = "PG")
            db.card(9, "Ann")
            db.playlist(3, "Sunday drive", kind = "music")
            db.playlist(4, "Movie night")
            db.playlist(6, "Ours", owner = 9, kind = "tv")
            db.playlist(7, "Other", owner = 9)
            db.householdShare(6, 7, "write")
            db.share(4, 2, "read")
        }
        model = synced.playlists()
    }

    @After fun tearDown() = runBlocking { synced.remove() }

    /**
     * An album, a song and an artist in Sunday drive; a tagged cut of Dune and TMDB's Comet saga in
     * Movie night; an episode in Ours.
     */
    private suspend fun fill() =
        synced.replica.write { db ->
            db.library(2, "music")
            db.item(20, "movie", "Dune", rating = "PG-13")
            db.edition(120, of = 20, ms = 9_960_000)
            db.edition(121, of = 20, ms = 10_800_000, tag = "Extended")
            db.item(70, "show", "Severance", rating = "TV-MA")
            db.item(71, "season", "Season 1", parent = 70, season = 1)
            db.item(72, "episode", "Hello", parent = 71, season = 1, episode = 3)
            db.edition(172, of = 72, ms = 3_000_000)
            db.music(80, "artist", "Radiohead")
            db.music(81, "album", "In Rainbows", parent = 80)
            db.music(82, "song", "Nude", parent = 81)
            db.edition(182, of = 82, ms = 255_000)
            db.collection(30, "Comet saga")
            db.item(23, "movie", "Comet", rating = "PG")
            db.edition(123, of = 23, ms = 6_000_000)
            db.collect(23, collection = 30)
            db.entry(40, playlist = 3, item = 82, rank = "a2")
            db.entry(41, playlist = 3, item = 81, rank = "a0")
            db.entry(42, playlist = 3, item = 80, rank = "a2")
            db.entry(43, playlist = 4, item = 20, rank = "a1", edition = 121)
            db.entry(44, playlist = 4, collection = 30, rank = "a0")
            db.entry(45, playlist = 6, item = 72, rank = "a0", edition = 172)
        }

    @Test
    fun musicEntriesComeInRankOrderEachAsTheServerFillsIt() = runBlocking {
        fill()
        val music = model.entries(uid(3))!!
        assertEquals("equal ranks by id", listOf(41, 40, 42).map(::uid), music.map { it.id })
        assertEquals(listOf(0, 1, 2), music.map { it.position })
        assertEquals(
            listOf(PlaylistEntryKind.album, PlaylistEntryKind.song, PlaylistEntryKind.artist),
            music.map { it.kind },
        )
        assertEquals("In Rainbows", music[0].album?.title)
        assertEquals("Radiohead", music[0].album?.artistName)
        assertEquals(1, music[0].album?.songCount)
        assertEquals("In Rainbows", music[1].song?.albumTitle)
        assertEquals(255_000L, music[1].song?.durationMs)
        assertEquals(1, music[2].artist?.albumCount)
        assertEquals(listOf(1, 1, 1), music.map { it.itemCount })
        assertEquals(listOf(255_000L, 255_000L, 255_000L), music.map { it.durationMs })
        assertEquals(listOf("a0", "a2", "a2"), music.map { it.rank })
    }

    @Test
    fun anAlbumEntryIsLastPlayedWhenTheProfileLastPlayedAnyOfItsSongs() = runBlocking {
        fill()
        synced.replica.write { db ->
            db.music(83, "song", "Reckoner", parent = 81)
            db.music(84, "album", "Kid A", parent = 80)
            db.entry(46, playlist = 3, item = 84, rank = "a3")
            db.watch(82, profile = 1, played = "2026-05-01T00:00:00Z")
            db.watch(83, profile = 1, played = "2026-03-01T00:00:00Z")
            db.watch(83, profile = 2, played = "2026-09-01T00:00:00Z")
        }
        val albums = model.entries(uid(3))!!.filter { it.kind == PlaylistEntryKind.album }
        assertEquals(
            "the later of the profile's songs, not another profile's later play",
            listOf(Instant.parse("2026-05-01T00:00:00Z"), null),
            albums.map { it.album?.lastPlayedAt?.toInstant() },
        )
    }

    @Test
    fun movieAndEpisodeEntriesCarryWhatTheyStandFor() = runBlocking {
        fill()
        val movies = model.entries(uid(4))!!
        assertEquals(listOf(uid(44), uid(43)), movies.map { it.id })
        assertEquals(PlaylistEntryKind.collection, movies[0].kind)
        assertEquals("Comet saga", movies[0].collection?.name)
        assertEquals("Comet saga", movies[0].title)
        assertEquals("1 movie", movies[0].caption(Catalog()))
        assertEquals(1, movies[0].collection?.movieCount)
        assertEquals("Dune", movies[1].item?.parsedTitle)
        assertEquals(uid(121), movies[1].editionId)
        assertEquals("Extended", movies[1].editionName)
        assertEquals(10_800_000L, movies[1].durationMs)

        val tv = model.entries(uid(6))!!
        assertEquals(uid(72), tv.first().item?.id)
        assertEquals("an episode carries its show", uid(70), tv.first().show?.id)
        assertNull("a lone edition goes unnamed", tv.first().editionName)
    }

    @Test
    fun aKidGetsOnlyTheEntriesStandingForWhatItMayPlay() = runBlocking {
        fill()
        val kid = synced.playlists(2, adult = false)
        val narrowed = kid.entries(uid(4))!!
        assertEquals(
            "a kid gets only what stands for something it may play",
            listOf(uid(44)),
            narrowed.map { it.id },
        )
        assertEquals(listOf(0), narrowed.map { it.position })
        assertNull("a playlist that does not reach the profile", kid.entries(uid(3)))
        assertNotNull(kid.error)
    }

    @Test
    fun anUntaggedCutAmongSeveralIsNamedByItsLength() = runBlocking {
        synced.replica.write { db ->
            db.item(20, "movie", "Dune", rating = "PG-13")
            db.edition(120, of = 20, ms = 9_960_000)
            db.edition(121, of = 20, ms = 10_830_000)
            db.entry(43, playlist = 4, item = 20, rank = "a1", edition = 121)
        }
        assertEquals("181-minute cut", model.entries(uid(4))!!.first().editionName)
    }

    @Test
    fun aMoveIsRankedBetweenItsNewNeighboursAndQueued() = runBlocking {
        synced.replica.write { db ->
            for ((number, rank) in listOf(40 to "a0", 41 to "a1", 42 to "a1", 43 to "a3")) {
                db.item(20 + number, "movie", "Movie $number", rating = "PG")
                db.entry(number, playlist = 4, item = 20 + number, rank = rank)
            }
        }
        val entries = model.entries(uid(4))!!
        assertTrue(model.move(entries[3], 1))
        val body = synced.lastBody()!!
        assertEquals("a0V", body["rank"]?.jsonPrimitive?.content)
        assertNull(body["position"]?.jsonPrimitive?.contentOrNull)
        assertEquals("it keeps what it is", uid(63), body["itemId"]?.jsonPrimitive?.content)
        assertEquals(listOf("playlist_entry ${uid(43)}"), synced.lastTouched())
        val moved = model.entries(uid(4))!!.first { it.id == uid(43) }
        assertTrue("as the server stamps a move", moved.modifiedAt > entries[3].modifiedAt)
        assertEquals(uid(1), moved.modifiedBy)
        assertEquals(listOf(40, 43, 41, 42).map(::uid), model.entries(uid(4))!!.map { it.id })

        assertTrue(model.move(entries[0], 2))
        assertEquals(
            "between equal ranks lands after both",
            "a2",
            synced.lastBody()?.get("rank")?.jsonPrimitive?.content,
        )
        assertEquals(listOf(43, 41, 42, 40).map(::uid), model.entries(uid(4))!!.map { it.id })

        assertTrue(model.remove(entries[1]))
        assertEquals(listOf(43, 42, 40).map(::uid), model.entries(uid(4))!!.map { it.id })
        val path = "/profiles/${uid(1)}/playlists/${uid(4)}/entries"
        assertEquals(
            listOf(
                "replacePlaylistEntry PUT $path/${uid(43)}",
                "replacePlaylistEntry PUT $path/${uid(40)}",
                "removePlaylistEntry DELETE $path/${uid(41)}",
            ),
            synced.queued(),
        )
        assertNull(model.error)
    }

    @Test
    fun thePlayOrderExpandsEntriesAsTheServerDoes() = runBlocking {
        synced.replica.write { db ->
            db.library(2, "music")
            db.music(80, "artist", "Radiohead")
            db.music(81, "album", "In Rainbows", parent = 80)
            db.music(82, "song", "Nude", parent = 81)
            db.music(83, "song", "Reckoner", parent = 81)
            db.execute("UPDATE item SET track_number = 2 WHERE id = ${sqlId(82)}")
            db.execute("UPDATE item SET track_number = 1 WHERE id = ${sqlId(83)}")
            db.edition(182, of = 82, ms = 255_000)
            db.edition(183, of = 83, ms = 290_000)
            db.music(85, "artist", "Nobody")
            db.entry(40, playlist = 3, item = 82, rank = "a1")
            db.entry(41, playlist = 3, item = 81, rank = "a0")
            db.entry(42, playlist = 3, item = 85, rank = "a2")
        }
        val rows = model.playOrder(uid(3))!!
        assertEquals(
            "the album by track, then the song",
            listOf(83, 82, 82).map(::uid),
            rows.map { it.itemId },
        )
        assertEquals(listOf(41, 41, 40).map(::uid), rows.map { it.entryId })
        assertEquals(listOf("Reckoner", "Nude", "Nude"), rows.mapNotNull { it.song?.title })
        assertEquals(listOf(290_000L, 255_000L, 255_000L), rows.map { it.durationMs })
        assertEquals(listOf(183, 182, 182).map(::uid), rows.map { it.editionId })
        assertTrue(
            "an entry that stands for nothing now",
            rows.none { it.entryId == uid(42) },
        )
    }

    /**
     * The server takes at most 2,000 entries a call, so a larger batch goes as consecutive calls,
     * each touching its own rows, ranked on from the one before.
     */
    @Test
    fun aBatchOverWhatOneCallTakesIsQueuedAsConsecutiveCalls() = runBlocking {
        val ids = (0..2000).map { 1000 + it }
        synced.replica.write { db -> for (id in ids) db.item(id, "movie", "Movie") }
        assertTrue(model.add(ids.map(::uid), uid(4)))
        assertNull(model.error)

        val path = "/profiles/${uid(1)}/playlists/${uid(4)}/entries/batch"
        assertEquals(
            listOf("addPlaylistEntries POST $path", "addPlaylistEntries POST $path"),
            synced.queued(),
        )
        assertEquals(
            listOf(2000L, 1L),
            synced.read(
                "SELECT json_array_length(CAST(body AS TEXT), '$.entries') FROM queue.action " +
                    "ORDER BY seq",
            ) {
                it.getLong(0)
            },
        )
        assertEquals(
            "each call touches the rows it sends",
            listOf(2000L, 1L),
            synced.read(
                "SELECT count(*) FROM queue.action a JOIN queue.action_touch t ON t.action = a.seq " +
                    "JOIN json_each(CAST(a.body AS TEXT), '$.entries') e " +
                    "ON json_extract(e.value, '$.id') = t.key1 GROUP BY a.seq ORDER BY a.seq",
            ) {
                it.getLong(0)
            },
        )
        val entries = model.entries(uid(4))!!
        assertEquals(ids.map(::uid), entries.mapNotNull { it.itemId })
        val ranks = entries.mapNotNull { it.rank }
        assertEquals(ids.size, ranks.size)
        assertTrue("ascending across the calls", ranks.zipWithNext().all { (a, b) -> a < b })
    }

    @Test
    fun anUnreadablePlayOrderIsNull() = runBlocking {
        assertNull(model.playOrder(uid(7)))
        assertNotNull(model.error)
    }
}
