package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.LibraryKind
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

    private fun kids(vararg on: ListFilter) = Filters(on.toSet(), audience = Audience.kids)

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
    fun markingAnEpisodeMovesTheShowsNextEpisode() = runBlocking {
        val replica = household { db ->
            db.item(13, "episode", "Half Loop", parent = 11, season = 1, episode = 2)
            db.item(14, "episode", "In Perpetuity", parent = 11, season = 1, episode = 3)
            db.item(15, "episode", "The You You Are", parent = 11, season = 1, episode = 4)
            db.watch(12, profile = 1, watched = true, played = "2026-02-01T00:00:00Z")
        }
        val model = loaded(replica, 1)
        val next = { model.catalog.resumeTarget(uid(10))?.id }
        assertEquals(uid(13), next())
        model.setWatched(true, model.catalog.item(uid(13))!!)
        assertEquals("watched advances past it", uid(14), next())
        model.setWatched(false, model.catalog.item(uid(13))!!)
        assertEquals("unwatched, it is next again", uid(13), next())
    }

    @Test
    fun anEpisodeInProgressStaysTheShowsNextWhateverIsMarked() = runBlocking {
        val playing = household { db ->
            db.item(13, "episode", "Half Loop", parent = 11, season = 1, episode = 2)
            db.item(14, "episode", "In Perpetuity", parent = 11, season = 1, episode = 3)
            db.item(15, "episode", "The You You Are", parent = 11, season = 1, episode = 4)
            db.watch(12, profile = 1, watched = true, played = "2026-02-01T00:00:00Z")
            db.watch(15, profile = 1, position = 60_000, played = "2026-01-01T00:00:00Z")
        }
        val resuming = loaded(playing, 1)
        assertEquals(uid(15), resuming.catalog.resumeTarget(uid(10))?.id)
        resuming.setWatched(true, resuming.catalog.item(uid(13))!!)
        assertEquals(uid(15), resuming.catalog.resumeTarget(uid(10))?.id)
        resuming.setWatched(false, resuming.catalog.item(uid(13))!!)
        assertEquals(uid(15), resuming.catalog.resumeTarget(uid(10))?.id)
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
    fun aReversedGridKeepsTitlesLackingTheSortValueLast() = runBlocking {
        val replica = fixture.v1 { db ->
            db.account(1, "Avery")
            db.item(1, "movie", "Tots")
            db.item(2, "movie", "Paddington", year = 2014)
            db.item(3, "movie", "Dune", year = 2021)
            db.watch(2, profile = 1, played = "2026-02-01T00:00:00Z")
            db.watch(3, profile = 1, played = "2026-01-01T00:00:00Z")
        }
        val c = loaded(replica, 1).catalog
        fun order(sort: GridSort, reversed: Boolean) =
            c.grid(ItemKind.movie, sort = sort, reversed = reversed).map { it.id }
        assertEquals(listOf(3, 2, 1).map(::uid), order(GridSort.Year, false))
        assertEquals(listOf(2, 3, 1).map(::uid), order(GridSort.Year, true))
        assertEquals(listOf(2, 3, 1).map(::uid), order(GridSort.LastWatched, false))
        assertEquals(listOf(3, 2, 1).map(::uid), order(GridSort.LastWatched, true))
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

            replica.seed {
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
        replica.seed { it.execute("DROP TABLE watch_state") }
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
    fun aSuccessfulMarkClearsTheErrorAnEarlierOneLeft() = runBlocking {
        val source = ReplicaFixture()
        val rows = { db: SQLiteConnection ->
            db.account(1, "Avery")
            db.item(20, "movie", "Dune")
        }
        try {
            val title = loaded(source.v1(rows = rows), 1).catalog.item(uid(20))!!
            val replica = fixture.open()
            val model = model(replica, 1)
            model.setWatched(true, title)
            assertNotNull("nothing to mark before the first snapshot", model.error)
            replica.adopt(fixture.v1File(rows = rows), ReplicaSearch::build)
            model.setWatched(true, title)
            assertNull(model.error)
        } finally {
            source.remove()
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
        assertTrue(model.catalog.isInProgress(uid(20)))
        model.dismiss(model.catalog.item(uid(20))!!)
        assertNull(model.error)
        assertFalse(model.catalog.isInProgress(uid(20)))
        assertTrue(model.catalog.isWatched(uid(20)))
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
        replica.seed {
            it.execute(
                "UPDATE watch_state SET position_ms = 0, watched = 1 WHERE account_id = ${sqlId(1)}",
            )
        }
        model.refreshWatchState(uid(20))
        assertTrue(model.catalog.isWatched(uid(20)))
        assertFalse(model.catalog.isInProgress(uid(20)))
        replica.seed { it.execute("DELETE FROM watch_state") }
        model.refreshWatchState(uid(20))
        assertFalse(model.catalog.isWatched(uid(20)))
    }

    @Test
    fun theCatalogHoldsTheWatchStatesOfVideosTheirListsTakeAndDropsOneGone() = runBlocking {
        val replica = household { db ->
            db.library(4, "youtube")
            db.channel(60, "Workbench Weekly")
            db.video(70, "Dishwasher", channel = 60)
            db.watch(70, profile = 1, position = 90_000)
        }
        val model = loaded(replica, 1)
        assertEquals(90_000L, model.catalog.watchState(uid(70))?.positionMs)

        replica.seed { it.execute("DELETE FROM watch_state WHERE item_id = ${sqlId(70)}") }
        model.watched(setOf(uid(70)))
        assertNull(model.catalog.watchState(uid(70)))
    }

    @Test
    fun aWatchChangePatchesOnlyItsItemsAndEverythingRereadsAll() = runBlocking {
        val replica = household { db ->
            db.watch(20, profile = 1, watched = true)
            db.watch(2, profile = 1, position = 60_000)
            db.watch(12, profile = 1, position = 30_000)
        }
        val model = loaded(replica, 1)
        replica.seed { db ->
            db.execute("DELETE FROM watch_state WHERE item_id = ${sqlId(20)}")
            db.watch(1, profile = 1, watched = true)
            db.watch(2, profile = 2, watched = true)
            db.execute("UPDATE watch_state SET watched = 1 WHERE item_id = ${sqlId(12)}")
        }

        model.watched(setOf(uid(20), uid(1), uid(2)))
        assertFalse(model.catalog.isWatched(uid(20)))
        assertTrue(model.catalog.isWatched(uid(1)))
        assertTrue("Robin's mark is Robin's", model.catalog.isInProgress(uid(2)))
        assertFalse("an item not named is not read", model.catalog.isWatched(uid(12)))

        model.watched(null)
        assertTrue(model.catalog.isWatched(uid(12)))

        replica.seed { it.item(40, "movie", "Flow", rating = "PG") }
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

    @Test
    fun aTitlesEditionsAreReadFromTheReplica() = runBlocking {
        val replica = household { db ->
            db.edition(120, of = 20)
            db.file(140, edition = 120)
            db.edition(121, of = 20, tag = "Director's Cut")
            db.file(141, edition = 121)
        }
        val model = loaded(replica, 1)

        assertEquals(
            listOf("Standard" to true, "Director's Cut" to false),
            model.editions(uid(20)).map { it.name to it.isDefault },
        )
        assertEquals(emptyList<String>(), model.editions(uid(1)).map { it.id })
        assertTrue("no server call", server.calls.isEmpty())
    }

    @Test
    fun theAudienceIsMarkedAndGivenBackToTheRatingThroughTheQueue() = runBlocking {
        val replica = household()
        val model = loaded(replica, 1)
        model.setAudience(model.catalog.item(uid(20))!!, Audience.kids)
        assertEquals(true, model.catalog.item(uid(20))?.kidsContent)
        assertEquals(Audience.kids, model.catalog.item(uid(20))?.audience)
        assertEquals(Audience.kids, model.catalog.item(uid(20))?.shownAudience)

        model.setAudience(model.catalog.item(uid(20))!!, Audience.everyone)
        assertEquals(false, model.catalog.item(uid(20))?.kidsContent)
        assertEquals(Audience.everyone, model.catalog.item(uid(20))?.audience)
        assertEquals(Audience.everyone, model.catalog.item(uid(20))?.shownAudience)

        model.useRating(uid(20))
        assertEquals(false, model.catalog.item(uid(20))?.kidsContent)
        assertNull(model.catalog.item(uid(20))?.audience)
        assertEquals(
            "PG-13 is everyone's",
            Audience.everyone,
            model.catalog.item(uid(20))?.shownAudience,
        )
        assertNull(model.error)
        assertTrue("queued, not sent", server.calls.isEmpty())
        assertEquals(
            listOf(
                "setAudience PUT /items/${uid(20)}/audience",
                "setAudience PUT /items/${uid(20)}/audience",
                "clearAudience DELETE /items/${uid(20)}/audience",
            ),
            queued(replica),
        )
    }

    @Test
    fun creditsAndAPersonsTitlesAsTheProfileSeesThem() = runBlocking {
        val replica = household { db ->
            db.item(21, "movie", "Arrakis", rating = "PG")
            db.person(5, "Zendaya", tmdb = 50, profile = "/z.jpg", headshot = address("z"))
            db.person(6, "Denis Villeneuve", tmdb = 60)
            db.person(7, "Nobody Credited", tmdb = 70)
            db.credit(1, item = 20, person = 6, kind = "crew", position = 0, job = "Director")
            db.credit(2, item = 20, person = 5, kind = "cast", position = 1, character = "Chani")
            db.credit(3, item = 20, person = 7, kind = "cast", position = 0, character = "")
            db.credit(4, item = 21, person = 5, kind = "cast", position = 0, character = "Herself")
        }
        val avery = model(replica, 1)
        val credits = avery.credits(uid(20))!!
        assertEquals("billing order", ids(7, 5), credits.cast.map { it.personId })
        assertEquals(listOf(null, "Chani"), credits.cast.map { it.character })
        assertEquals("/z.jpg", credits.cast.last().profilePath)
        assertEquals(listOf(null, address("z")), credits.cast.map { it.headshotUrl })
        assertEquals(listOf("Director"), credits.crew.map { it.job })
        val (person, titles) = avery.person(uid(5))!!
        assertEquals("Zendaya", person.name)
        assertEquals(50L, person.tmdbId)
        assertEquals(address("z"), person.headshotUrl)
        assertEquals("by title", ids(21, 20), titles.map { it.id })
        assertTrue("no request is made", server.calls.isEmpty())

        val kit = model(replica, 3)
        assertNull("Dune is past Kit's ceiling", kit.credits(uid(20)))
        assertEquals(ids(21), kit.person(uid(5))?.second?.map { it.id })
        assertNull("credited only on what Kit may not see", kit.person(uid(6)))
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
        assertTrue(
            server.called("POST /items/1/playability").single().body.contains(""""auto":true"""),
        )

        server.on("POST /items/1/playability", 500, "")
        assertNull(model.verdict("1", facts))
    }

    @Test
    fun theVerdictChecksTheLocalNetworkFirstAsAPlayStartDoes() = runBlocking {
        val model = model(fixture.open(), 1)
        LocalChecks.serve(server)
        server.on(
            "POST /items/1/playability",
            body =
                """{"verdict":"direct_play","negotiated":{"verdict":"direct_play",""" +
                    """"width":1920,"height":1080,"bitrate":8000000}}""",
        )
        val facts = DeviceFacts(emptyList(), null, emptyList(), PathFacts())
        assertEquals(Verdict.direct_play, model.verdict("1", facts))
        val routes = server.calls.map { it.route }
        assertTrue(
            "checked, then asked",
            routes.indexOf("POST /local-checks") in
                0 until routes.indexOf("POST /items/1/playability"),
        )
        assertTrue(
            server
                .called("POST /items/1/playability")
                .single()
                .body
                .contains(
                    """"discoveredLocally":true""",
                ),
        )
    }

    private fun file(id: String, name: String) =
        """{"id":$id,"itemId":"1","path":"/media/$name.mkv","sizeBytes":1000,""" +
            """"fileModifiedAt":"${Json.T}","createdAt":"${Json.T}","modifiedAt":"${Json.T}","chapters":[],"tracks":[]}"""

    @Test
    fun theLibrariesDownloadsNamesAreReadFromTheReplicaByName() = runBlocking {
        val replica = household { db ->
            db.library(50, "tv")
            db.library(51, "music")
            db.library(52, "movies")
            db.library(53, "youtube")
        }

        assertEquals(
            listOf(
                "Movies" to LibraryKind.movies,
                "Music" to LibraryKind.music,
                "Tv" to LibraryKind.tv,
                "Youtube" to LibraryKind.youtube,
            ),
            model(replica, 1).libraries().map { it.name to it.kind },
        )
        assertEquals(uid(52), model(replica, 1).libraries().first().id)
        assertTrue("no server call", server.calls.isEmpty())
    }

    @Test
    fun aNamedFileIsReadItselfAndNoneReadsTheItemsFirst() = runBlocking {
        val model = model(fixture.open(), 1)
        server.on("GET /media-files/2", body = file("2", "Extended"))
        server.on("GET /media-files", body = Json.page(file("1", "Standard")))
        assertEquals("2", model.media("1", "2")?.id)
        assertEquals("1", model.media("1")?.id)
    }

    @Test
    fun aTitlesTracksAreReadFromTheReplicaTheLargestFileFirst() = runBlocking {
        val replica = household { db ->
            db.edition(120, of = 20)
            db.file(140, edition = 120)
            db.file(141, edition = 120)
            db.execute(
                "UPDATE media_file SET size_bytes = 5000, bitrate = 38000000 WHERE id = ${sqlId(141)}",
            )
            db.execute(
                "INSERT INTO track (id, media_file_id, stream_index, kind, codec, is_default, " +
                    "is_forced, width, height, hdr_format) VALUES " +
                    "(${sqlId(1)}, ${sqlId(141)}, 0, 'video', 'hevc', 1, 0, 3840, 2160, 'hdr10')",
            )
            db.execute(
                "INSERT INTO track (id, media_file_id, stream_index, kind, codec, language, " +
                    "is_default, is_forced, channels) VALUES " +
                    "(${sqlId(2)}, ${sqlId(141)}, 1, 'audio', 'eac3', 'en', 1, 0, 6), " +
                    "(${sqlId(3)}, ${sqlId(141)}, 2, 'subtitle', 'subrip', 'es', 0, 1, NULL)",
            )
            db.execute(
                "INSERT INTO chapter VALUES (${sqlId(4)}, ${sqlId(141)}, 0, 0, 60000, 'Opening')",
            )
        }
        val media = model(replica, 1).media(uid(20))!!

        assertEquals(uid(141), media.id)
        assertEquals("4K HDR10 · HEVC · 38 Mb/s", media.videoLine)
        assertEquals("English · 5.1", media.label(media.defaultAudio!!))
        assertEquals("Spanish (forced)", media.subtitleLine)
        assertEquals("5.0 KB", media.fileLine)
        assertEquals(uid(140), model(replica, 1).media(uid(20), uid(140))?.id)
        assertNull("past Kit's ceiling", model(replica, 3).media(uid(20)))
        assertTrue("no server call", server.calls.isEmpty())
    }
}
