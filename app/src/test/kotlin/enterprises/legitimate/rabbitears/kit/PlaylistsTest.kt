package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.Playlist
import enterprises.legitimate.rabbitears.api.models.PlaylistAccess
import enterprises.legitimate.rabbitears.api.models.PlaylistEntry
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryKind
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.PlaylistPlayOrderItem
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PlaylistsTest {
    private lateinit var synced: SyncedReplica
    private lateinit var model: PlaylistsModel

    /**
     * Avery (1) owns Sunday drive (3, music) and Movie night (4, movies); Ann (9), of another
     * household, shares Theirs (5) with Avery to read and Ours (6) with household 7 to write;
     * Avery's station plays its own playlist (8), which no list shows; Ann's Other (7) reaches no
     * one here.
     */
    @Before
    fun setUp() = runBlocking {
        synced = SyncedReplica.open { db ->
            db.account(1, "Avery")
            db.account(2, "Kit", kind = "kid", movies = "PG")
            db.card(1, "Avery", household = 7)
            db.card(9, "Ann")
            db.visible(1, 2, 9)
            db.visible(2, 1, 9)
            db.playlist(3, "Sunday drive", kind = "music", played = 1_800_000_000_000)
            db.playlist(4, "Movie night")
            db.playlist(5, "Theirs", owner = 9)
            db.playlist(6, "Ours", owner = 9, kind = "tv")
            db.playlist(7, "Other", owner = 9)
            db.playlist(8, "Channel's own", station = true)
            db.share(5, 1, "read")
            db.share(5, 2, "read")
            db.householdShare(6, 7, "write")
            db.share(6, 2, "write")
            db.share(4, 2, "read")
        }
        model = synced.playlists()
        model.load()
    }

    @After fun tearDown() = runBlocking { synced.remove() }

    private val path = "/profiles/${uid(1)}/playlists"

    @Test
    fun loadsTheProfilesOwnAndThoseReachingItByName() {
        val p = model.playlists
        assertTrue(model.loaded)
        assertEquals(listOf("Movie night", "Ours", "Sunday drive", "Theirs"), p.map { it.name })
        assertEquals(listOf(uid(3)), model.of(PlaylistKind.music).map { it.id })
        assertEquals(listOf(uid(4), uid(5)), model.of(PlaylistKind.movies).map { it.id })
        assertEquals(listOf(uid(6)), model.of(PlaylistKind.tv).map { it.id })
        assertEquals(
            listOf(
                PlaylistAccess.owner,
                PlaylistAccess.write,
                PlaylistAccess.owner,
                PlaylistAccess.read,
            ),
            p.map { it.access },
        )
        assertEquals(listOf(null, "Ann", null, "Ann"), p.map { it.ownerName })
        assertEquals(
            "Movie night is shared with Kit",
            listOf(true, true, false, true),
            p.map { it.isShared },
        )
        assertEquals(listOf(1, 9, 1, 9).map(::uid), p.map { it.profileId })
        assertEquals(listOf(1, 9, 1, 9).map(::uid), p.map { it.createdBy })
        assertEquals(listOf(1, 9, 1, 9).map(::uid), p.map { it.modifiedBy })
        assertEquals(Instant.ofEpochSecond(1_800_000_000), p[2].lastPlayedAt?.toInstant())
        assertEquals(Instant.ofEpochSecond(1), p[0].createdAt.toInstant())
        assertEquals(Instant.ofEpochSecond(2), p[0].modifiedAt.toInstant())
        assertNull(model.error)
    }

    /**
     * Owned is owner_id being the profile; an owner is named only to a profile that sees them, and
     * the placeholder account_id of an owner the household may not see is no one's.
     */
    @Test
    fun aPlaylistIsOwnedByItsOwnerIdAndNamesOnlyAnOwnerTheProfileSees() = runBlocking {
        synced.replica.write { db ->
            db.playlist(10, "Unseen", owner = null)
            db.share(10, 1, "write")
            db.execute("DELETE FROM account_visible WHERE profile_id = ?", idBytes(1))
        }
        model.load()
        val unseen = model.playlists.single { it.id == uid(10) }
        assertEquals(PlaylistAccess.write, unseen.access)
        assertNull(unseen.ownerName)
        assertFalse(unseen.isOwned)
        assertNull("Avery no longer sees Ann", model.playlists.single { it.id == uid(5) }.ownerName)
        assertEquals(PlaylistAccess.owner, model.playlists.single { it.id == uid(4) }.access)
        synced.replica.write { db ->
            db.visible(1, 9)
            db.execute("DELETE FROM account_card WHERE id = ?", idBytes(9))
        }
        model.load()
        assertNull(
            "a deleted account is no one",
            model.playlists.single { it.id == uid(5) }.ownerName,
        )
    }

    @Test
    fun aSharedPlaylistSaysWhoAndWhatTheProfileMayDo() {
        val (night, ours, _, theirs) = model.playlists
        assertTrue(night.isOwned)
        assertNull(night.sharedBy)
        assertEquals("Shared by Ann", theirs.sharedBy)
        assertFalse(theirs.isEditable)
        assertTrue(ours.isEditable)
        assertFalse(ours.isOwned)
        assertEquals(listOf(uid(6)), model.editable(PlaylistKind.tv).map { it.id })
    }

    @Test
    fun anOwnerNotVisibleToTheProfileOrWhoseAccountIsGoneGoesUnnamed() = runBlocking {
        synced.replica.write { db ->
            db.card(10, "Unseen")
            db.playlist(11, "Hers", owner = 10)
            db.share(11, 1, "read")
            db.visible(1, 12)
            db.playlist(12, "Orphan", owner = 12)
            db.share(12, 1, "read")
        }
        model.load()
        val owners = listOf("Hers", "Orphan").map { n -> model.playlists.single { it.name == n } }
        assertEquals(listOf(null, null), owners.map { it.ownerName })
    }

    @Test
    fun aKidReadsWhatIsSharedWithItAndNeverWrites() = runBlocking {
        synced.replica.write { db ->
            db.item(20, "movie", "Coco", rating = "G")
            db.item(21, "movie", "Heat", rating = "R")
            for ((n, of) in listOf(20 to 120, 21 to 121)) db.edition(of, of = n, ms = 60_000)
            db.entry(40, playlist = 4, item = 20, rank = "a")
            db.entry(41, playlist = 6, item = 20, rank = "a")
            db.entry(42, playlist = 5, item = 21, rank = "a")
        }
        val kid = synced.playlists(2, adult = false)
        kid.load()
        assertEquals(
            "Theirs plays nothing Kit may see",
            listOf("Movie night", "Ours"),
            kid.playlists.map { it.name },
        )
        assertNull(synced.replica.read { PlaylistRows.playlist(it, idBytes(2), idBytes(5)) })
        assertEquals(
            "a kid reads whatever its share says",
            List(2) { PlaylistAccess.read },
            kid.playlists.map { it.access },
        )
        assertEquals(listOf("Avery", "Ann"), kid.playlists.map { it.ownerName })
        assertTrue(kid.offersView(PlaylistKind.movies))
        assertFalse(kid.offersView(PlaylistKind.music))
        assertEquals(emptyList<String>(), kid.editable(PlaylistKind.movies).map { it.id })
        assertTrue(model.offersView(PlaylistKind.music))
    }

    @Test
    fun totalsArtAndImageCountOnlyWhatTheProfileMaySee() = runBlocking {
        synced.replica.write { db ->
            db.item(20, "movie", "Dune", rating = "PG-13")
            db.item(21, "movie", "Arrival", rating = "PG", year = 2016)
            db.item(22, "movie", "Coco", rating = "G", year = 2010)
            db.edition(120, of = 20, ms = 9_960_000)
            db.edition(121, of = 21, ms = 6_960_000)
            db.edition(122, of = 22, ms = 6_300_000)
            db.collection(30, "Night picks")
            db.collect(22, collection = 30)
            db.collect(21, collection = 30)
            db.entry(40, playlist = 4, item = 20, rank = "a1")
            db.entry(41, playlist = 4, collection = 30, rank = "a0")
            db.cover(60, playlist = 4)
            db.cover(61, playlist = 3, item = 99)
        }
        model.load()
        val night = model.playlists.first { it.id == uid(4) }
        assertEquals(3, night.itemCount)
        assertEquals(23_220_000L, night.durationMs)
        assertEquals(
            "the collection, ranked first, gives its first movie by release order",
            uid(22),
            night.artItemId,
        )
        assertEquals(
            "/api/v2/profiles/${uid(1)}/playlists/${uid(4)}/image?v=${uid(60)}",
            night.imageUrl,
        )
        assertNull(
            "a title's art shows only while the title is in it",
            model.playlists.first { it.id == uid(3) }.imageUrl,
        )

        val kid = synced.playlists(2, adult = false)
        kid.load()
        val seen = kid.playlists.first { it.id == uid(4) }
        assertEquals("Dune is above a PG ceiling", 2, seen.itemCount)
        assertEquals(13_260_000L, seen.durationMs)
        assertEquals(
            "/api/v2/profiles/${uid(2)}/playlists/${uid(4)}/image?v=${uid(60)}",
            seen.imageUrl,
        )
    }

    @Test
    fun unwatchedCountIsTheRowsTheProfileMaySeeAndHasNotWatched() = runBlocking {
        synced.replica.write { db ->
            db.item(20, "movie", "Dune", rating = "PG-13")
            db.item(21, "movie", "Arrival", rating = "PG", year = 2016)
            db.item(22, "movie", "Coco", rating = "G", year = 2010)
            db.edition(120, of = 20, ms = 9_960_000)
            db.edition(121, of = 21, ms = 6_960_000)
            db.edition(122, of = 22, ms = 6_300_000)
            db.collection(30, "Night picks")
            db.collect(22, collection = 30)
            db.collect(21, collection = 30)
            db.entry(40, playlist = 4, item = 20, rank = "a1")
            db.entry(41, playlist = 4, collection = 30, rank = "a0")
            db.watch(21, profile = 1, watched = true)
            db.watch(22, profile = 1, position = 5)
            db.watch(20, profile = 2, watched = true)
            db.watch(22, profile = 2, watched = true)
        }
        model.load()
        fun left(of: PlaylistsModel) = of.playlists.associate { it.id to it.unwatchedCount }
        assertEquals(
            "Avery has watched Arrival; Kit's watching is its own",
            mapOf(uid(3) to null, uid(4) to 2, uid(5) to 0, uid(6) to 0),
            left(model),
        )
        val kid = synced.playlists(2, adult = false)
        kid.load()
        assertEquals("Dune is above Kit's ceiling, Coco watched", 1, left(kid)[uid(4)])
    }

    @Test
    fun aCreateIsQueuedAndShowsAtOnceUnderItsClientId() = runBlocking {
        assertNull(model.create("   ", PlaylistKind.tv))
        val made = model.create(" Road trip ", PlaylistKind.tv)!!
        assertNull(model.error)
        assertEquals("Road trip", made.name)
        assertEquals(PlaylistKind.tv, made.kind)
        assertEquals(PlaylistAccess.owner, made.access)
        assertEquals(uid(1), made.profileId)
        assertEquals(made.createdAt, made.modifiedAt)
        assertEquals(uid(1), made.createdBy)
        assertEquals(uid(1), made.modifiedBy)
        assertEquals("by name", listOf(uid(6), made.id), model.of(PlaylistKind.tv).map { it.id })
        assertEquals(
            listOf("blob"),
            synced.read("SELECT typeof(id) FROM playlist WHERE name = 'Road trip'") {
                it.getText(0)
            },
        )
        val body = synced.lastBody()!!
        assertEquals(made.id, body["id"]?.jsonPrimitive?.content)
        assertEquals("Road trip", body["name"]?.jsonPrimitive?.content)
        assertEquals("tv", body["kind"]?.jsonPrimitive?.content)
        assertEquals(listOf("playlist ${made.id}"), synced.lastTouched())
        assertEquals(listOf("createPlaylist POST $path"), synced.queued())
        assertTrue("nothing goes until the queue flushes", synced.server.calls.isEmpty())
    }

    @Test
    fun renameAndDeleteAreQueuedAndShowAtOnce() = runBlocking {
        val night = model.playlists.first { it.id == uid(4) }
        assertFalse(model.rename(night, "   "))
        assertTrue(model.rename(night, "  Late night "))
        val renamed = model.playlists.first { it.id == uid(4) }
        assertEquals("Late night", renamed.name)
        assertTrue(renamed.modifiedAt > night.modifiedAt)
        assertEquals(night.createdAt, renamed.createdAt)
        assertEquals("Late night", synced.lastBody()?.get("name")?.jsonPrimitive?.content)
        assertEquals("movies", synced.lastBody()?.get("kind")?.jsonPrimitive?.content)
        assertEquals(listOf("playlist ${uid(4)}"), synced.lastTouched())

        assertTrue(model.delete(night))
        assertEquals(listOf(6, 3, 5).map(::uid), model.playlists.map { it.id })
        assertEquals(
            listOf("replacePlaylist PUT $path/${uid(4)}", "deletePlaylist DELETE $path/${uid(4)}"),
            synced.queued(),
        )
        assertTrue("nothing goes until the queue flushes", synced.server.calls.isEmpty())
    }

    /**
     * Nude (82), a song of one edition, already in Sunday drive at a0; Dune (20) of a standard and
     * an extended edition; Arrival (21) of one; Severance (70).
     */
    private suspend fun fillAddable() =
        synced.replica.write { db ->
            db.library(2, "music")
            db.music(80, "artist", "Radiohead")
            db.music(81, "album", "In Rainbows", parent = 80)
            db.music(82, "song", "Nude", parent = 81)
            db.music(83, "song", "Reckoner", parent = 81)
            db.edition(182, of = 82, ms = 255_000)
            db.edition(183, of = 83, ms = 290_000)
            db.entry(39, playlist = 3, item = 82, rank = "a0")
            db.item(20, "movie", "Dune", rating = "PG-13")
            db.edition(121, of = 20, ms = 10_800_000, tag = "Extended")
            db.edition(120, of = 20, ms = 9_960_000)
            db.item(21, "movie", "Arrival", rating = "PG")
            db.edition(122, of = 21, ms = 6_960_000)
            db.item(70, "show", "Severance", rating = "TV-MA")
            db.collection(30, "Comet saga")
        }

    @Test
    fun addsAreQueuedAndShowAtOnceUnderTheirClientIds() = runBlocking {
        fillAddable()
        model.load()
        val before = model.playlists.first { it.id == uid(3) }.itemCount

        assertTrue(model.add(uid(83), uid(3)))
        assertNull(model.error)
        assertEquals(
            "the count reads the replica again",
            before + 1,
            model.playlists.first { it.id == uid(3) }.itemCount,
        )
        val music = model.entries(uid(3))!!
        assertEquals("placed last", listOf(uid(82), uid(83)), music.map { it.itemId })
        val song = music[1]
        assertEquals("a1", song.rank)
        assertEquals("a title's only edition, as the server takes it", uid(183), song.editionId)
        assertEquals(song.createdAt, song.addedAt)
        assertEquals(song.modifiedAt, song.createdAt)
        assertEquals(uid(1), song.createdBy)
        assertEquals(uid(1), song.modifiedBy)
        var body = synced.lastBody()!!
        assertEquals(song.id, body["id"]?.jsonPrimitive?.content)
        assertEquals(uid(83), body["itemId"]?.jsonPrimitive?.content)
        assertEquals(
            "the rank written here, so the server writes the same",
            "a1",
            body["rank"]?.jsonPrimitive?.content,
        )
        assertEquals(uid(183), body["editionId"]?.jsonPrimitive?.content)
        assertNull(body["position"]?.jsonPrimitive?.contentOrNull)
        assertEquals(listOf("playlist_entry ${song.id}"), synced.lastTouched())

        assertTrue(model.addCollection(uid(30), uid(4)))
        body = synced.lastBody()!!
        assertEquals("only its id", uid(30), body["collectionId"]?.jsonPrimitive?.content)
        assertNull(body["itemId"]?.jsonPrimitive?.contentOrNull)
        assertTrue("Ours is shared with Avery's household to write", model.add(uid(70), uid(6)))
        assertNull("a container plays no one edition", model.entries(uid(6))!!.first().editionId)
        assertTrue(model.add(listOf(uid(21), uid(20)), uid(4)))
        assertNull(model.error)

        val movies = model.entries(uid(4))!!
        assertEquals(
            listOf(PlaylistEntryKind.collection, PlaylistEntryKind.movie, PlaylistEntryKind.movie),
            movies.map { it.kind },
        )
        assertEquals(listOf(uid(30), null, null), movies.map { it.collectionId })
        assertEquals(listOf(null, uid(21), uid(20)), movies.map { it.itemId })
        assertEquals(listOf("a0", "a1", "a2"), movies.map { it.rank })
        assertEquals(
            "a batch takes a title's default edition",
            listOf(null, uid(122), uid(120)),
            movies.map { it.editionId },
        )
        body = synced.lastBody()!!
        val sent = body.getValue("entries").jsonArray.map { it.jsonObject }
        assertEquals(movies.drop(1).map { it.id }, sent.map { it["id"]?.jsonPrimitive?.content })
        assertEquals(
            "in the order picked",
            listOf(uid(21), uid(20)),
            sent.map { it["itemId"]?.jsonPrimitive?.content },
        )
        assertEquals(
            listOf(uid(122), uid(120)),
            sent.map { it["editionId"]?.jsonPrimitive?.content },
        )
        assertEquals(
            "the server ranks a batch itself",
            0,
            sent.count { it["rank"]?.jsonPrimitive?.contentOrNull != null },
        )
        assertEquals(movies.drop(1).map { "playlist_entry ${it.id}" }, synced.lastTouched())

        assertEquals(
            listOf(
                "addPlaylistEntry POST $path/${uid(3)}/entries",
                "addPlaylistEntry POST $path/${uid(4)}/entries",
                "addPlaylistEntry POST $path/${uid(6)}/entries",
                "addPlaylistEntries POST $path/${uid(4)}/entries/batch",
            ),
            synced.queued(),
        )
        assertTrue("nothing goes until the queue flushes", synced.server.calls.isEmpty())
    }

    @Test
    fun aBatchBeyondWhatAnActionMayTouchIsQueuedInCallsOfAtMostTheItemsLimit() = runBlocking {
        val ids = (0..ActionQueue.TOUCHED_LIMIT).map { 1000 + it }
        synced.replica.write { db -> for (id in ids) db.item(id, "movie", "Movie") }
        assertTrue(model.add(ids.map(::uid), uid(4)))
        assertNull(model.error)
        assertEquals(
            listOf(2000L, 2000L, 1001L),
            synced.read(
                "SELECT json_array_length(CAST(body AS TEXT), '$.entries') FROM queue.action " +
                    "ORDER BY seq",
            ) {
                it.getLong(0)
            },
        )
        assertTrue("nothing goes until the queue flushes", synced.server.calls.isEmpty())
        assertEquals(ids.map(::uid), model.entries(uid(4))!!.mapNotNull { it.itemId })
    }

    @Test
    fun aRefusedAddSaysWhyAndQueuesNothing() = runBlocking {
        fillAddable()
        assertFalse(model.add(uid(82), uid(4)))
        assertEquals("The item does not belong in this kind of playlist.", model.error)
        assertTrue(model.editions.isEmpty())
        assertFalse(model.addCollection(uid(30), uid(3)))
        assertEquals("The item does not belong in this kind of playlist.", model.error)
        assertFalse(model.add(uid(20), uid(5)))
        assertEquals("Your access to this playlist does not allow that.", model.error)
        assertFalse(
            "one refused title refuses the batch, as the server does",
            model.add(listOf(uid(21), uid(82)), uid(4)),
        )
        assertEquals(emptyList<String>(), synced.queued())
        assertTrue(synced.server.calls.isEmpty())
    }

    @Test
    fun anAddCarriesTheChosenEdition() = runBlocking {
        fillAddable()
        assertTrue(model.add(uid(20), uid(4), editionId = uid(121)))
        assertTrue(model.editions.isEmpty())
        assertEquals(uid(121), synced.lastBody()?.get("editionId")?.jsonPrimitive?.content)
        val entries = model.entries(uid(4))!!
        assertEquals(listOf("Extended"), entries.map { it.editionName })
        assertEquals("Dune · Extended", entries.single().title)
    }

    @Test
    fun aTitleOfSeveralEditionsAddedWithoutOneAsksWhichThenAddsIt() = runBlocking {
        synced.replica.write { db ->
            db.item(20, "movie", "Ferrous Tide")
            db.edition(5, of = 20, ms = 6_000_000, tag = "Standard")
            db.edition(6, of = 20, ms = 7_000_000, tag = "Extended")
        }
        assertFalse(model.add(uid(20), uid(4)))
        assertNull("a question, not a failure", model.error)
        assertEquals(listOf("Standard", "Extended"), model.editions.map { it.name })
        assertEquals("nothing is added until one is picked", emptyList<String>(), synced.queued())

        assertTrue(model.add(uid(20), uid(4), editionId = model.editions[1].id))
        assertTrue(model.editions.isEmpty())
        val sent = synced.lastBody()!!
        assertEquals(uid(20), sent["itemId"]?.jsonPrimitive?.content)
        assertEquals(uid(6), sent["editionId"]?.jsonPrimitive?.content)
        assertEquals(listOf(uid(20)), model.entries(uid(4))!!.map { it.itemId })
        assertTrue(synced.server.calls.isEmpty())
    }

    @Test
    fun anItemTheReplicaLacksIsNotFoundNotAQuestion() = runBlocking {
        assertFalse(model.add(uid(20), uid(4)))
        assertTrue(model.editions.isEmpty())
        assertEquals("not found", model.error)
        assertEquals(emptyList<String>(), synced.queued())
    }

    @Test
    fun deletingAPlaylistAStationPlaysIsRefusedAtOnce() = runBlocking {
        synced.replica.write { db -> db.station(50, owner = 1, playlist = 4) }
        val night = model.playlists.first { it.id == uid(4) }
        assertFalse(model.delete(night))
        assertEquals(
            "A station plays this playlist. Delete the station or give it another playlist first.",
            model.error,
        )
        assertTrue(model.playlists.any { it.id == uid(4) })
        assertEquals(emptyList<String>(), synced.queued())
    }

    private fun entry(id: String, kind: String, extra: String, count: Int = 1) =
        """{"id":$id,"playlistId":"1","position":$id,"itemId":$id,"kind":"$kind","itemCount":$count,""" +
            """"durationMs":0,"addedAt":"${Json.T}","createdAt":"${Json.T}","modifiedAt":"${Json.T}",$extra}"""

    private val movie = """"item":${Json.item("7", "movie", "Night Ferry")}"""

    private fun row(entryId: String, itemId: String, kind: String, extra: String = "") =
        """{"entryId":$entryId,"itemId":$itemId,"kind":"$kind"$extra}"""

    private fun parse(json: String) =
        Serializer.kotlinxSerializationJson.decodeFromString(PlaylistEntry.serializer(), json)

    @Test
    fun aRowNamesItsEditionOnlyWhenTheServerDoes() {
        assertEquals(
            "Night Ferry · Extended",
            parse(entry("9", "movie", """$movie,"editionId":"32","editionName":"Extended""""))
                .title,
        )
        assertEquals("Night Ferry", parse(entry("9", "movie", """$movie,"editionId":"31"""")).title)
    }

    @Test
    fun rowsAreCountedAsWhatTheyStandFor() {
        val show = entry("1", "show", """"item":${Json.item("20", "show", "Dark Harbor")}""", 12)
        val season =
            entry(
                "2",
                "season",
                """"item":${Json.item("21", "season", "Season 2")},""" +
                    """"show":${Json.item("20", "show", "Dark Harbor")}""",
                6,
            )
        val album = entry("3", "album", """"album":${MusicJson.album("50", "In Rainbows")}""", 9)
        val song = entry("4", "song", """"song":${MusicJson.song("7", title = "Nude")}""")
        assertEquals("Dark Harbor", parse(show).title)
        val catalog =
            Catalog(
                listOf(
                        Json.item("20", "show", "Dark Harbor", runtime = 45),
                        Json.item("21", "season", "Season 2", parent = 20, season = 2),
                        Json.item("22", "episode", "Pilot", parent = 21, season = 2, episode = 1),
                        Json.item("23", "episode", "Two", parent = 21, season = 2, episode = 2),
                    )
                    .map {
                        Serializer.kotlinxSerializationJson.decodeFromString(
                            enterprises.legitimate.rabbitears.api.models.Item.serializer(),
                            it,
                        )
                    },
            )
        assertEquals("45m · 1 season", parse(show).caption(catalog))
        assertEquals("Dark Harbor · Season 2", parse(season).title)
        assertEquals("2 episodes", parse(season).caption(catalog))
        assertEquals("In Rainbows", parse(album).title)
        assertEquals("9 songs", parse(album).caption(catalog))
        assertEquals("Nude", parse(song).title)
        assertEquals("Radiohead · 3:20", parse(song).caption(catalog))
    }

    @Test
    fun aRunWalksTheRowsAndEndsOnTheLast() {
        fun parse(json: String) =
            Serializer.kotlinxSerializationJson.decodeFromString(
                PlaylistPlayOrderItem.serializer(),
                json,
            )
        val rows =
            listOf(
                parse(row("1", "10", "movie", ""","editionId":"32","editionName":"Extended"""")),
                parse(row("2", "11", "movie", ""","editionId":"40"""")),
            )
        val run = PlaylistRun("5", rows, 0)
        assertEquals("10", run.itemId)
        assertEquals("32", run.editionId)
        assertEquals("Extended", run.editionName)
        assertEquals("11", run.next()?.itemId)
        assertEquals("40", run.next()?.editionId)
        assertNull(run.next()?.editionName)
        assertEquals("5", run.next()?.playlistId)
        assertNull(run.next()?.next())
    }

    @Test
    fun aSmartPlaylistIsNotEditableButItsOwnerStillRenamesSharesAndDeletesIt() = runBlocking {
        synced.replica.write { db ->
            db.execute(
                "INSERT INTO smart_list(id, playlist_id, created_at) VALUES (?, ?, 0)",
                idBytes(90),
                idBytes(4),
            )
        }
        model.load()
        val smart: Playlist = model.playlists.first { it.id == uid(4) }
        assertTrue(smart.isSmart)
        assertTrue("its owner still renames, shares and deletes it", smart.isOwned)
        assertFalse(smart.isEditable)
        assertTrue(smart.editsRules)
        assertEquals(emptyList<String>(), model.editable(PlaylistKind.movies).map { it.id })
    }
}
