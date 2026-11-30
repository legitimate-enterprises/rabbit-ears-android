package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.SearchResult
import enterprises.legitimate.rabbitears.api.models.Verdict
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogModelTest {
    private val fixture = ReplicaFixture()
    private val server = FakeServer()

    @After fun tearDown() = runBlocking { fixture.remove() }

    /**
     * Avery an adult (1), Robin hiding kids' content (2), Kit a kid on ratings to PG and TV-Y (3),
     * Ash a kid on an allow list of Dune and Bluey (4), over the same titles; Bluey's tree and a G
     * movie are kids'.
     */
    private suspend fun household(rows: (SQLiteConnection) -> Unit = {}): Replica =
        fixture.v1 { db ->
            db.account(1, "Avery")
            db.account(2, "Robin", hidingKids = true)
            db.account(3, "Kit", kind = "kid", movies = "PG", tv = "TV-Y")
            db.account(4, "Ash", kind = "kid", filter = "allow_list")
            db.allow(20, profile = 4)
            db.allow(30, profile = 4)
            db.item(20, "movie", "Dune", rating = "PG-13")
            db.item(1, "movie", "Tots", rating = "G")
            db.item(2, "movie", "Paddington", rating = "PG")
            db.item(10, "show", "Severance", rating = "TV-MA")
            db.item(11, "season", "Season 1", parent = 10, season = 1)
            db.item(12, "episode", "Good News", parent = 11, season = 1, episode = 1)
            db.item(30, "show", "Bluey", rating = "TV-Y")
            db.item(31, "season", "Season 1", parent = 30, season = 1)
            db.item(32, "episode", "Hotel", parent = 31, season = 1, episode = 1)
            rows(db)
        }

    private val titles = listOf(1, 2, 10, 11, 12, 20, 30, 31, 32).map(::uid)

    /** The queue never sends here; what it holds is read from the replica. */
    private fun model(replica: Replica, profile: Int, hiding: Boolean = false) =
        CatalogModel(
            server.api(),
            replica,
            ActionQueue(replica, server.api(), debounce = { awaitCancellation() }),
            uid(profile),
            hideKidsContent = hiding,
        )

    private suspend fun loaded(replica: Replica, profile: Int, hiding: Boolean = false) =
        model(replica, profile, hiding).also { it.load() }

    private suspend fun queued(replica: Replica) = replica.read { db ->
        db.rows(
            "SELECT operation_id || ' ' || method || ' ' || path FROM queue.action ORDER BY seq",
        ) {
            it.getText(0)
        }
    }

    private fun kids(vararg on: ListFilter) = Filters(setOf(ListFilter.Kids) + on)

    @Test
    fun eachProfileReadsWhatItsAudienceSeesAndOnlyItsOwnWatchState() = runBlocking {
        val replica = household { db ->
            db.watch(2, profile = 1, position = 60_000)
            db.watch(2, profile = 3, watched = true)
            db.watch(20, profile = 3, watched = true)
        }
        val avery = loaded(replica, 1)
        assertNull(avery.error)
        assertTrue(avery.loaded)
        assertEquals(titles, titles.filter { avery.catalog.item(it) != null })
        assertTrue(avery.catalog.isInProgress(uid(2)))
        assertFalse("Kit's mark is Kit's", avery.catalog.isWatched(uid(20)))

        val kit = loaded(replica, 3)
        assertEquals(
            listOf(1, 2, 30, 31, 32).map(::uid),
            titles.filter { kit.catalog.item(it) != null },
        )
        assertTrue(kit.catalog.isWatched(uid(2)))
        assertFalse("a mark on what Kit cannot see is not read", kit.catalog.isWatched(uid(20)))

        val ash = loaded(replica, 4)
        assertEquals(
            listOf(20, 30, 31, 32).map(::uid),
            titles.filter { ash.catalog.item(it) != null },
        )
    }

    @Test
    fun aShowResumesAfterItsLastWatchedEpisode() = runBlocking {
        val replica = household { db ->
            db.item(13, "episode", "Half Loop", parent = 11, season = 1, episode = 2)
            db.watch(12, profile = 1, watched = true, played = "2026-02-01T00:00:00Z")
        }
        val model = loaded(replica, 1)
        assertTrue(model.catalog.isWatched(uid(12)))
        assertEquals(uid(13), model.catalog.resumeTarget(uid(10))?.id)
    }

    @Test
    fun theSortTitleTheServerSendsIsWhatByTitleReads() = runBlocking {
        val replica = fixture.v1 { db ->
            db.account(1, "Avery")
            db.item(1, "movie", "The Matrix")
            db.item(2, "movie", "Brazil")
            db.item(3, "movie", "Notorious")
            db.execute("UPDATE item SET sort_title = 'Matrix' WHERE id = ${sqlId(1)}")
        }
        val model = loaded(replica, 1)
        assertEquals(
            listOf(2, 1, 3).map(::uid),
            model.catalog.grid(ItemKind.movie, sort = GridSort.Title).map { it.id },
        )
    }

    @Test
    fun withHideOffTheKidsPillFiltersTheCatalog() = runBlocking {
        val model = loaded(household(), 1)
        assertEquals(listOf(uid(1)), model.catalog.grid(ItemKind.movie, kids()).map { it.id })
        assertEquals(listOf(uid(30)), model.catalog.grid(ItemKind.show, kids()).map { it.id })
    }

    @Test
    fun withHideOnTheKidsTitlesAreHeldApartForTheKidsPillAlone() = runBlocking {
        val replica = household { db ->
            db.watch(32, profile = 2, position = 60_000, played = "2026-02-01T00:00:00Z")
        }
        val robin = loaded(replica, 2, hiding = true)
        val c = robin.catalog
        assertEquals(listOf(2, 20).map(::uid), c.grid(ItemKind.movie).map { it.id }.sorted())
        assertEquals(listOf(uid(10)), c.grid(ItemKind.show).map { it.id })
        assertEquals(
            "held apart for the Kids pill",
            listOf(uid(1)),
            c.grid(ItemKind.movie, kids()).map { it.id },
        )
        assertEquals(listOf(uid(30)), c.grid(ItemKind.show, kids()).map { it.id })
        assertEquals(listOf(uid(32)), c.episodes(uid(30)).map { it.id })
        assertTrue(c.recentlyAdded.none { it.id == uid(30) })
        assertTrue(c.continueWatching.isEmpty())
        assertTrue("no request is made", server.calls.isEmpty())
    }

    @Test
    fun hideTurnedOffReadsTheKidsTitlesIntoTheCatalogOnceAndNotAgainForTheSameSetting() =
        runBlocking {
            val replica = household()
            val robin = loaded(replica, 2, hiding = true)
            robin.hideKids(true)
            assertTrue(robin.hideKidsContent)
            assertFalse(uid(1) in robin.catalog.grid(ItemKind.movie).map { it.id })

            replica.write {
                it.execute("UPDATE account SET hide_kids_content = 0 WHERE id = ${sqlId(2)}")
            }
            robin.hideKids(false)
            assertFalse(robin.hideKidsContent)
            assertTrue(uid(1) in robin.catalog.grid(ItemKind.movie).map { it.id })
            assertEquals(listOf(uid(1)), robin.catalog.grid(ItemKind.movie, kids()).map { it.id })
        }

    @Test
    fun beforeTheFirstSnapshotNothingIsLoadedAndNothingIsWrong() = runBlocking {
        val model = model(fixture.open(), 1)
        model.load()
        assertFalse(model.loaded)
        assertNull(model.error)
        assertFalse(model.unavailable)
    }

    @Test
    fun aReplicaThatFailsToReadShowsAPlainMessageNotItsSql() = runBlocking {
        val model = loaded(household { it.execute("DROP TABLE watch_state") }, 1)
        assertTrue(model.loaded)
        assertEquals("Something went wrong.", model.error)
        assertTrue(model.unavailable)
        assertEquals(
            "an error written for people keeps its words",
            "That title is no longer available.",
            AppError.from(WatchRefusal.NotFound).message,
        )
    }

    @Test
    fun aFailedReloadKeepsTheLibraryItHas() = runBlocking {
        val replica = household()
        val model = loaded(replica, 1)
        replica.write { it.execute("DROP TABLE watch_state") }
        model.load()
        assertEquals("Something went wrong.", model.error)
        assertFalse(model.unavailable)
        assertNotNull(model.catalog.item(uid(20)))
    }

    @Test
    fun aMarkShowsAtOnceAndIsQueuedForTheServerAndAShowMarksEachEpisode() = runBlocking {
        val replica = household { db ->
            db.item(13, "episode", "Half Loop", parent = 11, season = 1, episode = 2)
        }
        val model = loaded(replica, 1)
        model.setWatched(true, model.catalog.item(uid(20))!!)
        model.setWatched(true, model.catalog.item(uid(11))!!)
        assertNull(model.error)
        assertTrue(model.catalog.isWatched(uid(20)))
        assertTrue(model.catalog.isWatched(uid(12)))
        assertTrue(model.catalog.isWatched(uid(13)))
        assertEquals(0, model.catalog.unwatchedCount(uid(10)))
        assertEquals(
            listOf(20, 12, 13).map {
                "putWatchState PUT /profiles/${uid(1)}/watch-state/${uid(it)}"
            },
            queued(replica),
        )

        val empty = ReplicaFixture()
        try {
            val unread = model(empty.open(), 1)
            unread.setWatched(true, model.catalog.item(uid(20))!!)
            assertNotNull("nothing to mark before the first snapshot", unread.error)
        } finally {
            empty.remove()
        }
    }

    @Test
    fun aSelectionIsMarkedAtOnceAndQueuedAsOneAction() = runBlocking {
        val replica = household()
        val model = loaded(replica, 1)
        model.setWatched(true, listOf(model.catalog.item(uid(10))!!, model.catalog.item(uid(1))!!))
        assertNull(model.error)
        assertTrue(model.catalog.isWatched(uid(12)))
        assertTrue(model.catalog.isWatched(uid(1)))
        assertEquals(
            listOf("putWatchStates PUT /profiles/${uid(1)}/watch-state/batch"),
            queued(replica),
        )
    }

    @Test
    fun aDismissedTitleLeavesInProgressAtOnceAndStaysWatched() = runBlocking {
        val replica = household { db ->
            db.watch(
                20,
                profile = 1,
                position = 60_000,
                watched = true,
                played = "2026-02-01T00:00:00Z",
            )
        }
        val model = loaded(replica, 1)
        assertEquals(listOf(uid(20)), model.catalog.continueWatching.map { it.id })
        model.dismiss(model.catalog.item(uid(20))!!)
        assertNull(model.error)
        assertFalse(model.catalog.isInProgress(uid(20)))
        assertTrue(model.catalog.isWatched(uid(20)))
        assertTrue(model.catalog.continueWatching.isEmpty())
        assertEquals(
            "2026-02-01T00:00Z",
            model.catalog.watchState(uid(20))!!.lastPlayedAt.toString(),
        )
        val queued = queued(replica)
        assertEquals(1, queued.size)
        assertTrue(
            queued[0],
            queued[0].startsWith(
                "dismissWatchState DELETE /profiles/${uid(1)}/watch-state/${uid(20)}/position?at=",
            ),
        )
    }

    @Test
    fun afterPlayTheReplicasWatchStateStandsAndOneGoneIsForgotten() = runBlocking {
        val replica = household { db -> db.watch(20, profile = 1, position = 60_000) }
        val model = loaded(replica, 1)
        assertTrue(model.catalog.isInProgress(uid(20)))
        replica.write {
            it.execute(
                "UPDATE watch_state SET position_ms = 0, watched = 1 WHERE account_id = ${sqlId(1)}",
            )
        }
        model.refreshWatchState(uid(20))
        assertTrue(model.catalog.isWatched(uid(20)))
        assertFalse(model.catalog.isInProgress(uid(20)))
        replica.write { it.execute("DELETE FROM watch_state") }
        model.refreshWatchState(uid(20))
        assertFalse(model.catalog.isWatched(uid(20)))
    }

    @Test
    fun aChangeToTheWatchedGroupRereadsEveryWatchStateAndALibraryChangeEverything() = runBlocking {
        val replica = household { db ->
            db.watch(20, profile = 1, watched = true)
            db.watch(2, profile = 1, position = 60_000)
        }
        val model = loaded(replica, 1)
        replica.write { db ->
            db.execute("DELETE FROM watch_state WHERE item_id = ${sqlId(20)}")
            db.watch(1, profile = 1, watched = true)
            db.watch(2, profile = 2, watched = true)
        }
        model.heard(Replica.Group.Watched)
        assertFalse(model.catalog.isWatched(uid(20)))
        assertTrue(model.catalog.isWatched(uid(1)))
        assertTrue("Robin's mark is Robin's", model.catalog.isInProgress(uid(2)))

        replica.write { it.item(40, "movie", "Flow", rating = "PG") }
        model.heard(Replica.Group.Playlists)
        assertNull(model.catalog.item(uid(40)))
        model.heard(Replica.Group.Library)
        assertNotNull(model.catalog.item(uid(40)))
    }

    @Test
    fun followsNextOffsetToTheEnd() = runBlocking {
        val calls = mutableListOf<Int?>()
        val all = pages { offset ->
            calls += offset
            if (offset == null) listOf(1) to 200 else listOf(2) to null
        }
        assertEquals(listOf(1, 2), all)
        assertEquals(listOf(null, 200), calls)
    }

    @Test
    fun searchReadsTheReplicaAsTheProfileBrowses() = runBlocking {
        val replica = household { db ->
            db.item(21, "movie", "Dune Two", rating = "G")
            db.item(22, "movie", "Paddington Dune", rating = "PG")
            db.item(33, "show", "Dune Show", rating = "TV-Y")
            db.execute("UPDATE item_metadata SET title = 'Dune Day' WHERE item_id = ${sqlId(32)}")
            db.person(5, "Denis Dune", tmdb = 99)
            db.person(
                6,
                "Dune Extra",
                tmdb = 98,
                profile = "/x.jpg",
                headshot = "/api/v2/artwork/w185/x.jpg",
            )
            db.person(7, "Dune Local")
            db.credit(1, item = 20, person = 5, kind = "crew")
            db.credit(2, item = 30, person = 6, kind = "cast")
            db.library(3, "music")
            db.library(4, "youtube")
            db.artist(40, "Sand Dune")
            db.album(41, "Dunes", artist = 40)
            db.song(42, "Dune Song", album = 41, track = 1)
            db.song(43, "Sand Song", album = 41, track = 2)
            db.channel(50, "Low Dune")
            db.channel(51, "Dune Works")
            db.video(52, "Over the dune", channel = 50)
            db.video(53, "Dune walk", channel = 51)
            db.channel(54, "Dune Empty")
        }
        val avery = model(replica, 1)
        assertNull(avery.search("  "))

        val found = avery.search(" dune ")!!
        assertEquals("those starting with it first", ids(20, 21, 22), found.movies.map { it.id })
        assertEquals(ids(33), found.shows.map { it.id })
        assertEquals(ids(32), found.episodes.map { it.id })
        assertEquals(ids(6, 7, 5), found.people.map { it.id })
        assertEquals(
            listOf("/api/v2/artwork/w185/x.jpg", null, null),
            found.people.map { it.headshotUrl },
        )
        assertEquals(ids(40), found.artists.map { it.id })
        assertEquals(ids(41), found.albums.map { it.id })
        assertEquals(ids(42), found.songs.map { it.id })
        assertEquals(
            "a channel with no videos is not listed",
            ids(51, 50),
            found.channels.map { it.id },
        )
        assertEquals(ids(53, 52), found.videos.map { it.id })
        assertEquals(ids(32, 33), found.tv.map { it.id })
        val one = avery.search("dune", limit = 1)!!
        assertEquals(ids(51), one.channels.map { it.id })
        assertEquals(ids(53), one.videos.map { it.id })
        assertTrue("the server's search is not asked", server.calls.isEmpty())

        val kids = model(replica, 3).search("dune", limit = 1)!!
        assertEquals("Dune is PG-13, and one each", ids(21), kids.movies.map { it.id })
        assertEquals(ids(33), kids.shows.map { it.id })
        assertEquals("only those credited on what Kit sees", ids(6), kids.people.map { it.id })

        val empty = ReplicaFixture()
        try {
            assertNull("an unread replica", model(empty.open(), 1).search("dune"))
        } finally {
            empty.remove()
        }
    }

    @Test
    fun aSearchANewerQueryCancelledShowsNothing() = runBlocking {
        val model = model(household(), 1)
        val shown = mutableListOf<Any?>()
        val older = launch { model.searchTyped("dune") { shown += it } }
        older.cancel()
        older.join()
        model.searchTyped("dune") { shown += it }
        assertEquals(listOf(ids(20)), shown.map { (it as SearchResult).movies.map { m -> m.id } })
    }

    private fun ids(vararg n: Int) = n.map(::uid)

    private fun flagged(on: Boolean, override: Boolean?) =
        Json.item("\"${uid(20)}\"", "movie", "Dune").dropLast(1) +
            ""","kidsContent":$on""" +
            (override?.let { ""","kidsContentOverride":$it""" } ?: "") +
            "}"

    @Test
    fun kidsContentIsOverriddenAndGivenBackToTheRating() = runBlocking {
        val model = loaded(household(), 1)
        server.on("PUT /items/${uid(20)}/kids-content", body = flagged(true, true))
        model.setKidsContent(model.catalog.item(uid(20))!!, true)
        assertTrue(
            server.called("PUT /items/${uid(20)}/kids-content").single().body.contains("true"),
        )
        assertEquals(true, model.catalog.item(uid(20))?.kidsContent)
        assertEquals(true, model.catalog.item(uid(20))?.kidsContentOverride)

        server.on("DELETE /items/${uid(20)}/kids-content", 204)
        server.on("GET /items/${uid(20)}", body = flagged(false, null))
        model.useRating(uid(20))
        assertEquals(false, model.catalog.item(uid(20))?.kidsContent)
        assertNull(model.catalog.item(uid(20))?.kidsContentOverride)
        assertNull(model.error)
    }

    @Test
    fun relatedTakesARowPerCollectionAndNeighbors() = runBlocking {
        server.on(
            "GET /items/2/related",
            body =
                """{"collections":[""" +
                    """{"collection":${Json.collection("7", "The Lord of the Rings", "tmdb")},""" +
                    """"items":[${Json.item("1", "movie", "Fellowship")},${Json.item("3", "movie", "Return")}]},""" +
                    """{"collection":${Json.collection("9", "Empty")},"items":[]},""" +
                    """{"collection":${Json.collection("8", "Epics")},"items":[${Json.item("4", "movie", "Ben-Hur")}]}],""" +
                    """"similar":[${Json.item("5", "movie", "Willow")}],""" +
                    """"previous":${Json.item("1", "movie", "Fellowship")},"next":${Json.item("3", "movie", "Return")}}""",
        )
        val related = model(fixture.open(), 1).related("2")!!
        assertEquals("1", related.previous?.id)
        assertEquals("3", related.next?.id)
        val rows = Catalog.related(related)
        assertEquals(listOf("The Lord of the Rings", "Epics"), rows.map { it.collection.name })
        assertEquals(
            listOf(listOf("1", "3"), listOf("4")),
            rows.map { row -> row.items.map { it.id } },
        )
    }

    @Test
    fun anEmptyRelatedAnswerHasNoRowAndNoNeighbors() = runBlocking {
        server.on("GET /items/2/related", body = """{"collections":[],"similar":[]}""")
        val related = model(fixture.open(), 1).related("2")!!
        assertNull(related.previous)
        assertNull(related.next)
        assertTrue(Catalog.related(related).isEmpty())
    }

    /** Loading and a failed read, offline included, both leave the answer null. */
    @Test
    fun aFailedRelatedReadHasNoRow() = runBlocking {
        val model = model(fixture.open(), 1)
        server.on("GET /items/2/related", 500, "")
        assertNull(model.related("2"))
        server.error("GET /items/2/related", 404, "not_found")
        assertNull(model.related("2"))
        assertTrue(Catalog.related(null).isEmpty())
    }

    @Test
    fun aPersonComesWithEveryTitleCreditingThem() = runBlocking {
        val model = model(fixture.open(), 1)
        server.on("GET /people/7", body = """{"id":"7","name":"Rebecca Ferguson"}""")
        server.on(
            "GET /items",
            body = Json.page(Json.item("1", "movie", "Dune"), Json.item("10", "show", "Silo")),
        )
        val (person, titles) = model.person("7")!!
        assertEquals("Rebecca Ferguson", person.name)
        assertEquals(listOf("1", "10"), titles.map { it.id })
        assertTrue(server.called("GET /items").single().query!!.contains("personId=7"))

        server.on("GET /people/7", 404, "")
        assertNull(model.person("7"))
    }

    @Test
    fun theVerdictIsAskedWithThisDevicesSnapshotAndNullWhenUnanswered() = runBlocking {
        val model = model(fixture.open(), 1)
        server.on(
            "POST /items/1/playability",
            body =
                """{"verdict":"video_transcode","negotiated":{"verdict":"video_transcode",""" +
                    """"width":1920,"height":1080,"bitrate":8000000}}""",
        )
        val facts = DeviceFacts(emptyList(), null, emptyList(), PathFacts())
        assertEquals(Verdict.video_transcode, model.verdict("1", facts))
        assertTrue(server.calls.single().body.contains(""""auto":true"""))

        server.on("POST /items/1/playability", 500, "")
        assertNull(model.verdict("1", facts))
    }

    private fun file(id: String, name: String) =
        """{"id":$id,"itemId":"1","path":"/media/$name.mkv","sizeBytes":1000,""" +
            """"fileModifiedAt":"${Json.T}","createdAt":"${Json.T}","modifiedAt":"${Json.T}","chapters":[],"tracks":[]}"""

    @Test
    fun aNamedFileIsReadItselfAndNoneReadsTheItemsFirst() = runBlocking {
        val model = model(fixture.open(), 1)
        server.on("GET /media-files/2", body = file("2", "Extended"))
        server.on("GET /media-files", body = Json.page(file("1", "Standard")))
        assertEquals("2", model.media("1", "2")?.file?.id)
        assertEquals("1", model.media("1")?.file?.id)
    }
}
