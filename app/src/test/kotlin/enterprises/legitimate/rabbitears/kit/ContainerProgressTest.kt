package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.ContainerProgressStatus
import enterprises.legitimate.rabbitears.api.models.HomeEntry
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryKind
import enterprises.legitimate.rabbitears.api.models.PlaylistPlayOrderItem
import enterprises.legitimate.rabbitears.api.models.WatchState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ContainerProgressTest {
    private lateinit var synced: SyncedReplica
    private lateinit var model: ProgressModel

    private val server
        get() = synced.server

    /**
     * Avery (1) owns Marathon (60) of Comet (10, entry 71), Comet II (11, entry 72) and Comet III
     * (12, entry 73), the second in progress; the three are the movies of Comet saga (6).
     */
    @Before
    fun setUp() = runBlocking {
        synced = SyncedReplica.open { db ->
            db.account(1, "Avery")
            db.item(10, "movie", "Comet", rating = "PG", year = 2012)
            db.item(11, "movie", "Comet II", rating = "PG", year = 2016)
            db.item(12, "movie", "Comet III", rating = "PG", year = 2019)
            db.collection(6, "Comet saga")
            for (movie in listOf(10, 11, 12)) db.collect(movie, 6)
            db.playlist(60, "Marathon", owner = 1)
            db.entry(71, 60, item = 10, rank = "a")
            db.entry(72, 60, item = 11, rank = "b")
            db.entry(73, 60, item = 12, rank = "c")
            db.watch(11, 1, position = 600_000)
        }
        synced.replica.profile = uid(1)
        val playlists = synced.playlists()
        playlists.load()
        model =
            ProgressModel(
                server.api(),
                synced.replica,
                synced.queue,
                uid(1),
                playlists,
                synced.collections(),
            )
    }

    @After fun tearDown() = runBlocking { synced.remove() }

    private fun row(entry: Int, item: Int) =
        PlaylistPlayOrderItem(uid(entry), uid(item), PlaylistEntryKind.movie)

    private val rows = listOf(row(71, 10), row(72, 11), row(73, 12))

    @Test
    fun theAnchorRowIsTheEntryWithItsItemElseTheItemElseTheOldIndex() {
        val none: (String) -> Long = { 0 }
        assertEquals(1, anchoredPlace(uid(72), uid(11), 0, rows, none).index)
        assertEquals(
            "the item moved to another entry",
            2,
            anchoredPlace(uid(99), uid(12), 0, rows, none).index,
        )
        assertEquals("gone: from its old index", 1, anchoredPlace(null, null, 1, rows, none).index)
        val gone = anchoredPlace(null, null, 7, rows, none)
        assertTrue(gone.complete)
        assertEquals(3, gone.index)
    }

    @Test
    fun theStatusIsResumingWhileTheCurrentItemHasAPosition() {
        val place = anchoredPlace(uid(72), uid(11), 1, rows) { if (it == uid(11)) 5_000 else 0 }
        assertEquals(ContainerProgressStatus.resuming, place.status)
        assertTrue(place.inProgress)
        assertEquals(
            ContainerProgressStatus.next,
            anchoredPlace(uid(73), uid(12), 2, rows) { 0 }.status,
        )
    }

    @Test
    fun resumeMeansNotCompleteAndPlayStartsFromTheTopWhenComplete() {
        val next = Place(ContainerProgressStatus.next, 3, 27, uid(1), uid(2))
        assertTrue(next.resuming)
        assertFalse(next.inProgress)
        assertEquals(3, next.startIndex)
        val done = Place(ContainerProgressStatus.complete, 27, 27, null, null)
        assertFalse(done.resuming)
        assertEquals(0, done.startIndex)
    }

    @Test
    fun theServersAnswerIsThePlace() = runBlocking {
        server.on(
            "GET /profiles/${uid(1)}/playlists/${uid(60)}/progress",
            body =
                """{"playlistId":"${uid(60)}","status":"resuming","entryId":"${uid(72)}",
                    |"itemId":"${uid(11)}","index":1,"count":3,
                    |"startedAt":"${Json.T}","changedAt":"${Json.T}"}"""
                    .trimMargin(),
        )
        val place = model.place(Container.OfPlaylist(uid(60)))!!
        assertEquals(Place(ContainerProgressStatus.resuming, 1, 3, uid(11), uid(72)), place)
    }

    @Test
    fun noProgressIsNoPlaceAndAnUnreachableServerReadsTheReplica() = runBlocking {
        server.error("GET /profiles/${uid(1)}/collections/${uid(6)}/progress", 404, "not_found")
        assertNull(model.place(Container.OfCollection(uid(6))))

        synced.replica.write { db ->
            db.execute(
                "INSERT INTO playlist_progress VALUES (?, ?, ?, ?, 1, 5, 6)",
                idBytes(1),
                idBytes(60),
                idBytes(72),
                idBytes(11),
            )
        }
        server.on("GET /profiles/${uid(1)}/playlists/${uid(60)}/progress", 503, "{}")
        val held = model.place(Container.OfPlaylist(uid(60)))!!
        assertEquals(1, held.index)
        assertEquals(ContainerProgressStatus.resuming, held.status)
        assertEquals(uid(11), held.itemId)
    }

    @Test
    fun aRunPlaysTheRowsFromThePlaceAndShufflesNothing() = runBlocking {
        server.error("GET /profiles/${uid(1)}/playlists/${uid(60)}/progress", 404, "not_found")
        val run = model.run(Container.OfPlaylist(uid(60)), "Marathon")!!
        assertEquals(uid(60), run.playlistId)
        assertNull(run.collectionId)
        assertEquals(0, run.index)
        assertEquals(listOf(10, 11, 12).map(::uid), run.rows.map { it.itemId })
        assertEquals("1 of 3 in Marathon", run.place)

        val from = model.run(Container.OfPlaylist(uid(60)), "Marathon", index = 2)!!
        assertEquals("3 of 3 in Marathon", from.place)
    }

    @Test
    fun aCollectionRunNamesTheCollectionAndNoPlaylist() = runBlocking {
        server.error("GET /profiles/${uid(1)}/collections/${uid(6)}/progress", 404, "not_found")
        val run = model.run(Container.OfCollection(uid(6)), "Comet saga", index = 1)!!
        assertNull(run.playlistId)
        assertEquals(uid(6), run.collectionId)
        assertEquals(listOf(10, 12, 11).map(::uid).sorted(), run.rows.map { it.itemId }.sorted())
        assertEquals("2 of 3 in Comet saga", run.place)
    }

    @Test
    fun aShufflesRunHasNoPlace() {
        val shuffled = PlaylistRun(null, rows, 1, name = "Marathon")
        assertNull(shuffled.place)
    }

    @Test
    fun movingThePlaceShowsAtOnceAndQueuesTheCall() = runBlocking {
        model.startOver(Container.OfPlaylist(uid(60)), rows[0])
        assertEquals(
            listOf(
                "putPlaylistProgress PUT /profiles/${uid(1)}/playlists/${uid(60)}/progress",
            ),
            synced.queued().map { it.substringBefore('?') },
        )
        val body = synced.lastBody()!!
        assertEquals("0", body["index"].toString())
        assertEquals("\"${uid(10)}\"", body["itemId"].toString())
        assertEquals("true", body["restart"].toString())
        assertEquals(listOf("playlist_progress ${uid(1)} ${uid(60)}"), synced.lastTouched())
        val stored =
            synced.read("SELECT item_id, seq FROM playlist_progress") {
                Uid.text(it.getBlob(0)) to it.getLong(1)
            }
        assertEquals(listOf(uid(10) to 0L), stored)
    }

    @Test
    fun skippingMovesToTheNextRowAndPastTheLastLeavesNoneCurrent() = runBlocking {
        model.skip(Container.OfPlaylist(uid(60)), 1, rows)
        assertEquals("true", synced.lastBody()!!["skip"].toString())
        assertEquals(
            listOf(uid(73) to 2L),
            synced.read("SELECT entry_id, seq FROM playlist_progress") {
                Uid.text(it.getBlob(0)) to it.getLong(1)
            },
        )
        model.skip(Container.OfPlaylist(uid(60)), 2, rows)
        assertEquals(
            listOf(true to 3L),
            synced.read("SELECT item_id IS NULL, seq FROM playlist_progress") {
                (it.getLong(0) == 1L) to it.getLong(1)
            },
        )
        assertTrue(model.place(Container.OfPlaylist(uid(60)))!!.also {}.complete)
    }

    @Test
    fun clearingDeletesTheRowAndQueuesTheDelete() = runBlocking {
        model.startOver(Container.OfCollection(uid(6)), rows[1])
        model.clear(Container.OfCollection(uid(6)))
        assertEquals(
            emptyList<String>(),
            synced.read("SELECT item_id FROM collection_progress") { it.getText(0) },
        )
        assertEquals(
            listOf(
                "putCollectionProgress PUT /profiles/${uid(1)}/collections/${uid(6)}/progress",
                "deleteCollectionProgress DELETE /profiles/${uid(1)}/collections/${uid(6)}/progress",
            ),
            synced.queued().map { it.substringBefore('?') },
        )
    }

    @Test
    fun theSpanNamesTheRowPlayStartsAndIsTheFirstWithNoPlaceOrWhenComplete() = runBlocking {
        val titled = model.rows(Container.OfPlaylist(uid(60)))!!
        assertEquals("1 of 3 · Comet", playSpan(null, titled))
        val at = Place(ContainerProgressStatus.resuming, 1, 3, uid(11), uid(72))
        assertEquals("2 of 3 · Comet II", playSpan(at, titled))
        val done = Place(ContainerProgressStatus.complete, 3, 3, null, null)
        assertEquals("1 of 3 · Comet", playSpan(done, titled))
        assertNull(playSpan(at, emptyList()))
    }

    @Test
    fun onlyTheCurrentRowIsMarkedAndAFinishedContainerHasNone() {
        val at = Place(ContainerProgressStatus.next, 2, 3, uid(12), uid(73))
        assertEquals(listOf(false, false, true), (0..2).map { isCurrentRow(at, it) })
        val done = Place(ContainerProgressStatus.complete, 3, 3, null, null)
        assertEquals(listOf(false, false, false), (0..2).map { isCurrentRow(done, it) })
        assertEquals(listOf(false, false, false), (0..2).map { isCurrentRow(null, it) })
    }

    @Test
    fun anEntryIsCurrentOnlyWhileItHoldsTheUnfinishedPlace() {
        val at = Place(ContainerProgressStatus.resuming, 1, 3, uid(11), uid(72))
        assertEquals(
            listOf(false, true, false),
            listOf(71, 72, 73).map { isCurrentEntry(at, uid(it)) },
        )
        val done = Place(ContainerProgressStatus.complete, 3, 3, null, null)
        assertFalse(isCurrentEntry(done, uid(72)))
        assertFalse(isCurrentEntry(null, uid(72)))
    }

    private fun state(item: Int, position: Long, watched: Boolean) =
        Serializer.kotlinxSerializationJson.decodeFromString(
            WatchState.serializer(),
            """{"itemId":"${uid(item)}","positionMs":$position,"watched":$watched,"playCount":0,""" +
                """"changedAt":"${Json.T}","lastPlayedAt":"${Json.T}"}""",
        )

    @Test
    fun theRowsAreWatchedByTheProfilesStateAndAVideoByItsOwnFlag() = runBlocking {
        val titled = model.rows(Container.OfPlaylist(uid(60)))!!
        val items = titled.mapNotNull { it.item }
        assertEquals(
            WatchStatus.Unwatched,
            rowsStatus(titled, Catalog(items, emptyList())),
        )
        assertEquals(
            "one started, none watched",
            WatchStatus.Partial,
            rowsStatus(titled, Catalog(items, listOf(state(11, 600_000, false)))),
        )
        assertEquals(
            WatchStatus.Watched,
            rowsStatus(
                titled,
                Catalog(items, listOf(10, 11, 12).map { state(it, 0, true) }),
            ),
        )
        assertEquals(WatchStatus.Watched, rowsStatus(emptyList(), Catalog(items, emptyList())))
    }

    private fun entry(json: String) =
        Serializer.kotlinxSerializationJson.decodeFromString(HomeEntry.serializer(), json)

    @Test
    fun aHomeEntryPlayedInAPlaylistOrCollectionNamesItsPlace() {
        val t = Json.T
        val playlist =
            entry(
                """{"playlist":{"id":"${uid(60)}","profileId":"${uid(1)}","name":"MCU Chronological",""" +
                    """"access":"owner","kind":"movies","itemCount":27,"durationMs":1,""" +
                    """"createdAt":"$t","modifiedAt":"$t"},""" +
                    """"playlistProgress":{"playlistId":"${uid(60)}","status":"next","index":3,""" +
                    """"count":27,"startedAt":"$t","changedAt":"$t"}}""",
            )
        val inPlaylist = playlist.inContainer()!!
        assertEquals("4 of 27 in MCU Chronological", inPlaylist.line)
        assertEquals(uid(60), inPlaylist.container.id)
        assertTrue(inPlaylist.container is Container.OfPlaylist)
        val collection =
            entry(
                """{"collection":{"id":"${uid(6)}","name":"Comet saga","tmdbId":1,"movieCount":3,""" +
                    """"unwatchedCount":1,"inProgress":true,"createdAt":"$t","modifiedAt":"$t"},""" +
                    """"collectionProgress":{"collectionId":"${uid(6)}","status":"resuming",""" +
                    """"index":1,"count":3,"startedAt":"$t","changedAt":"$t"}}""",
            )
        assertEquals("2 of 3 in Comet saga", collection.inContainer()!!.line)
        assertTrue(collection.inContainer()!!.container is Container.OfCollection)
        assertNull("a title on its own has no container", entry("{}").inContainer())
    }
}
