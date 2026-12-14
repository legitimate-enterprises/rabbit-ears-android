package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.WatchState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogTest {
    private fun item(json: String) =
        Serializer.kotlinxSerializationJson.decodeFromString(Item.serializer(), json)

    private fun watch(json: String) =
        Serializer.kotlinxSerializationJson.decodeFromString(WatchState.serializer(), json)

    private val drama = """[{"id":"1","name":"Drama"}]"""
    private val items =
        listOf(
                Json.item(
                    "1",
                    "movie",
                    "Dune",
                    added = "2025-03-01T00:00:00Z",
                    runtime = 166,
                    rating = "PG-13",
                    year = 2024,
                    genres = drama,
                    shown = "everyone",
                ),
                Json.item(
                    "2",
                    "movie",
                    "Flow",
                    added = "2025-02-01T00:00:00Z",
                    runtime = 85,
                    rating = "R",
                    year = 2024,
                    kids = true,
                ),
                Json.item(
                    "3",
                    "movie",
                    "Alien",
                    added = "2024-12-01T00:00:00Z",
                    runtime = 117,
                    rating = "PG",
                    year = 2025,
                    kids = false,
                ),
                Json.item(
                    "10",
                    "show",
                    "Severance",
                    runtime = 50,
                    genres = drama,
                    shown = "adults",
                ),
                Json.item("11", "season", "Season 1", parent = 10, season = 1),
                Json.item("12", "season", "Season 2", parent = 10, season = 2),
                Json.item("13", "season", "Specials", parent = 10, season = 0),
                Json.item(
                    "101",
                    "episode",
                    "Good News",
                    parent = 11,
                    season = 1,
                    episode = 1,
                    runtime = 57,
                ),
                Json.item(
                    "102",
                    "episode",
                    "Half Loop",
                    parent = 11,
                    season = 1,
                    episode = 2,
                    runtime = 53,
                ),
                Json.item(
                    "201",
                    "episode",
                    "Hello",
                    parent = 12,
                    season = 2,
                    episode = 1,
                    runtime = 50,
                ),
                Json.item(
                    "202",
                    "episode",
                    "Goodbye",
                    parent = 12,
                    season = 2,
                    episode = 2,
                    runtime = 44,
                ),
                Json.item("301", "episode", "Extra", parent = 13, season = 0, episode = 1),
                Json.item(
                    "20",
                    "show",
                    "Bluey",
                    added = "2025-04-01T00:00:00Z",
                    rating = "TV-Y",
                    kids = true,
                ),
                Json.item("21", "season", "Season 1", parent = 20, season = 1),
                Json.item(
                    "401",
                    "episode",
                    "Magic",
                    parent = 21,
                    season = 1,
                    episode = 1,
                    runtime = 7,
                ),
            )
            .map(::item)

    private fun catalog(vararg watch: String) = Catalog(items, watch.map(::watch))

    @Test
    fun currentReplacesAStaleCopyFromTheCatalogAndKeepsOneItDoesNotHold() {
        val c = catalog()
        val stale = item(Json.item("1", "movie", "Dune", rating = "R"))
        assertEquals("PG-13", c.current(stale).metadata?.contentRating)
        val unknown = item(Json.item("999", "movie", "Not Synced"))
        assertEquals(unknown, c.current(unknown))
    }

    @Test
    fun forSetsAMoviesOrShowsOwnAudienceAndASeasonsOrEpisodesShows() {
        val c = catalog()
        listOf("1", "10", "20").forEach { assertEquals(it, c.audienceOwner(c.item(it)!!)?.id) }
        listOf("11", "13", "101", "201", "301").forEach {
            assertEquals("10", c.audienceOwner(c.item(it)!!)?.id)
        }
        assertEquals("20", c.audienceOwner(c.item("401")!!)?.id)
    }

    @Test
    fun ordersSeasonsWithSpecialsLastAndEpisodesByNumber() {
        val c = catalog()
        assertEquals(listOf("11", "12", "13"), c.children("10").map { it.id })
        assertEquals(listOf("101", "102", "201", "202", "301"), c.episodes("10").map { it.id })
        assertEquals("10", c.show(c.item("201")!!)?.id)
    }

    @Test
    fun resumesTheEpisodeInProgressElseTheOneAfterTheLatestWatched() {
        assertEquals("101", catalog().resumeTarget("10")?.id)
        assertEquals(
            "201",
            catalog(
                    Json.watch(101, watched = true),
                    Json.watch(102, watched = true, played = "2025-05-01T00:00:00Z"),
                )
                .resumeTarget("10")
                ?.id,
        )
        assertEquals("102", catalog(Json.watch(102, position = 60_000)).resumeTarget("10")?.id)
        assertEquals("202", catalog(Json.watch(201, watched = true)).resumeTarget("12")?.id)
    }

    @Test
    fun startPlaysAMovieOrEpisodeFromItsResumePointAndAShowOrSeasonFromItsTarget() {
        val c = catalog(Json.watch(1, position = 600_000), Json.watch(102, position = 60_000))
        assertEquals(Start("1", 600_000), c.start(c.item("1")!!))
        assertEquals(Start("3", 0), c.start(c.item("3")!!))
        assertEquals(Start("102", 60_000), c.start(c.item("10")!!))
        assertEquals(Start("102", 60_000), c.start(c.item("11")!!))
        assertEquals(Start("201", 0), c.start(c.item("12")!!))
        assertEquals(Start("101", 0), catalog().start(c.item("10")!!))
    }

    @Test
    fun startIsNothingForAShowWithoutEpisodes() {
        val empty = Catalog(listOf(item(Json.item("50", "show", "Pilotless"))), emptyList())
        assertNull(empty.start(empty.item("50")!!))
    }

    @Test
    fun aWatchedTitlePlayedAgainPartwayIsInProgress() {
        val c = catalog(Json.watch(1, position = 600_000, watched = true))
        assertTrue(c.isInProgress("1"))
    }

    @Test
    fun anItemReplacedOrAddedKeepsTheRestAndTheWatchState() {
        val c = catalog(Json.watch(1, position = 600_000))
        val flagged = item(Json.item("2", "movie", "Flow").dropLast(1) + ""","kidsContent":true}""")
        val fresh = c.with(flagged)
        assertEquals(true, fresh.item("2")?.kidsContent)
        assertTrue(fresh.isInProgress("1"))
        val added = c.with(item(Json.item("99", "movie", "New")))
        assertEquals("New", Catalog.title(added.item("99")!!))
    }

    @Test
    fun progressAndTimeLeftComeFromRuntime() {
        val c = catalog(Json.watch(1, position = 66 * 60_000L))
        assertEquals(100 * 60_000L, c.remainingMs("1"))
        assertEquals(66.0 / 166, c.progress("1")!!, 1e-9)
        assertNull(c.progress("2"))
    }

    @Test
    fun onlyAVideoHasABar() {
        val c =
            catalog(
                Json.watch(1, position = 83 * 60_000L),
                Json.watch(3, watched = true),
                Json.watch(102, position = 1_590_000),
                Json.watch(401, watched = true),
            )
        assertEquals(0.5, c.resumeProgress(c.item("1")!!)!!, 1e-9)
        assertEquals(0.5, c.resumeProgress(c.item("102")!!)!!, 1e-9)
        // The show and its seasons have none, though Play resumes S1 E2 under them.
        assertEquals("102", c.start(c.item("10")!!)?.itemId)
        assertNull(c.resumeProgress(c.item("10")!!))
        assertNull(c.resumeProgress(c.item("11")!!))
        assertNull(c.resumeProgress(c.item("12")!!))
        assertNull(c.resumeProgress(c.item("20")!!))
        assertNull(c.resumeProgress(c.item("3")!!))
        assertNull(c.resumeProgress(c.item("2")!!))
    }

    @Test
    fun aTitleIsPartialOnceItHasAPositionAndAContainerOnceAnyChildIsStarted() {
        val c = catalog(Json.watch(1, position = 60_000L), Json.watch(3, watched = true))
        assertEquals(WatchStatus.Partial, c.status(c.item("1")!!))
        assertEquals(WatchStatus.Watched, c.status(c.item("3")!!))
        assertEquals(WatchStatus.Unwatched, c.status(c.item("2")!!))
        assertEquals(WatchStatus.Unwatched, c.status(c.item("10")!!))

        val one = catalog(Json.watch(102, position = 1_590_000))
        assertEquals("in progress, none watched", WatchStatus.Partial, one.status(one.item("10")!!))
        assertEquals(WatchStatus.Partial, one.status(one.item("11")!!))
        assertEquals(WatchStatus.Unwatched, one.status(one.item("12")!!))
    }

    @Test
    fun aContainerIsWatchedOnlyOnceEveryEpisodeUnderItIs() {
        val season = arrayOf(Json.watch(101, watched = true), Json.watch(102, watched = true))
        val c = catalog(*season)
        assertEquals(WatchStatus.Watched, c.status(c.item("11")!!))
        assertEquals("other seasons remain", WatchStatus.Partial, c.status(c.item("10")!!))
        val all =
            catalog(
                *season,
                Json.watch(201, watched = true),
                Json.watch(202, watched = true),
                Json.watch(301, watched = true),
            )
        assertEquals(WatchStatus.Watched, all.status(all.item("10")!!))
    }

    @Test
    fun aShowWhoseNextEpisodeIsUnstartedHasNoBar() {
        val c = catalog(Json.watch(101, watched = true))
        assertEquals("102", c.start(c.item("10")!!)?.itemId)
        assertNull(c.resumeProgress(c.item("10")!!))
        assertNull(c.resumeProgress(c.item("101")!!))
    }

    @Test
    fun byTitleFollowsTheServersSortTitleElseTheTitleShown() {
        val c =
            Catalog(
                listOf(
                        Json.item("1", "movie", "The Matrix", sort = "Matrix"),
                        Json.item("2", "movie", "A Quiet Place", sort = "Quiet Place"),
                        Json.item("3", "movie", "Die Hard", sort = "Die Hard"),
                        Json.item(
                            "4",
                            "movie",
                            "2001: A Space Odyssey",
                            sort = "2001: A Space Odyssey",
                        ),
                        Json.item("5", "movie", "Brazil"),
                        Json.item("6", "movie", "the Lobster", sort = "lobster"),
                        Json.item("10", "show", "The Wire", sort = "Wire"),
                        Json.item("11", "show", "Atlanta"),
                    )
                    .map(::item),
            )
        assertEquals(
            listOf("4", "5", "3", "6", "1", "2"),
            c.grid(ItemKind.movie, sort = GridSort.Title).map { it.id },
        )
        assertEquals(listOf("11", "10"), c.grid(ItemKind.show, sort = GridSort.Title).map { it.id })
        assertEquals("The Matrix", Catalog.title(c.item("1")!!))
    }

    @Test
    fun downloadedKeepsTitlesOnTheDeviceAndComposesWithOtherFilters() {
        val c = catalog(Json.watch(1, watched = true))
        val here = setOf("1", "3", "10")
        assertEquals(listOf("1", "2", "3"), c.grid(ItemKind.movie).map { it.id })
        assertEquals(listOf("1", "3"), c.grid(ItemKind.movie, downloaded = here).map { it.id })
        assertEquals(listOf("10"), c.grid(ItemKind.show, downloaded = here).map { it.id })
        assertEquals(
            listOf("3"),
            c.grid(ItemKind.movie, Filters(setOf(ListFilter.Unwatched)), downloaded = here).map {
                it.id
            },
        )
        assertEquals(
            listOf("1"),
            c.grid(ItemKind.movie, Filters(pick = "1"), downloaded = here).map { it.id },
        )
        assertEquals(
            emptyList<String>(),
            c.grid(ItemKind.movie, downloaded = emptySet()).map { it.id },
        )
    }

    @Test
    fun gridFiltersSortsAndCounts() {
        val c = catalog(Json.watch(1, watched = true), Json.watch(101, position = 1000))
        assertEquals(listOf("1", "2", "3"), c.grid(ItemKind.movie).map { it.id })
        assertEquals(
            listOf("2", "3"),
            c.grid(ItemKind.movie, Filters(setOf(ListFilter.Unwatched))).map { it.id },
        )
        assertEquals(
            listOf("2"),
            c.grid(ItemKind.movie, Filters(audience = Audience.kids)).map { it.id },
        )
        assertEquals(
            listOf("3", "1", "2"),
            c.grid(ItemKind.movie, sort = GridSort.Title).map { it.id },
        )
        assertEquals(
            listOf("3", "1", "2"),
            c.grid(ItemKind.movie, sort = GridSort.Year).map { it.id },
        )
        assertEquals(listOf("1"), c.grid(ItemKind.movie, Filters(pick = "1")).map { it.id })
        assertEquals(
            listOf("10"),
            c.grid(ItemKind.show, Filters(setOf(ListFilter.InProgress))).map { it.id },
        )
        assertEquals(
            listOf("20"),
            c.grid(ItemKind.show, Filters(audience = Audience.kids)).map { it.id },
        )
        val started = catalog(Json.watch(2, position = 1000))
        assertEquals(
            listOf("2"),
            started.grid(ItemKind.movie, Filters(setOf(ListFilter.InProgress))).map { it.id },
        )
        assertEquals(
            listOf("Unwatched", "In progress", "Favorites"),
            ListFilter.entries.map { it.label },
        )
        assertEquals(listOf("Drama"), c.genres(ItemKind.show).map { it.name })
        assertEquals(5, c.unwatchedCount("10"))
    }

    @Test
    fun theFavoritesChipKeepsOnlyTheGridsStarredTitles() {
        val c = catalog()
        val starred = setOf("3", "10", "101")
        assertEquals(
            listOf("3"),
            c.grid(ItemKind.movie, Filters(setOf(ListFilter.Favorites)), favorites = starred).map {
                it.id
            },
        )
        assertEquals(
            listOf("10"),
            c.grid(ItemKind.show, Filters(setOf(ListFilter.Favorites)), favorites = starred).map {
                it.id
            },
        )
        assertTrue(c.grid(ItemKind.movie, Filters(setOf(ListFilter.Favorites))).isEmpty())
        assertEquals(3, c.grid(ItemKind.movie, favorites = starred).size)
    }

    @Test
    fun filtersCombineAndEachTakesItsOwnPart() {
        val c = catalog(Json.watch(1, watched = true), Json.watch(3, position = 1000))
        val starred = setOf("1", "2")
        val unwatched = Filters(setOf(ListFilter.Unwatched))
        assertEquals(listOf("2", "3"), c.grid(ItemKind.movie, unwatched).map { it.id })
        assertEquals(
            listOf("2"),
            c.grid(ItemKind.movie, unwatched.flip(ListFilter.Favorites), favorites = starred).map {
                it.id
            },
        )
        assertTrue(c.grid(ItemKind.movie, unwatched.copy(pick = "1")).isEmpty())
        assertEquals(
            listOf("3"),
            c.grid(ItemKind.movie, unwatched.flip(ListFilter.InProgress)).map { it.id },
        )
        assertEquals(Filters(), unwatched.flip(ListFilter.Unwatched))
        assertEquals(0, Filters().count)
        assertEquals(2, unwatched.copy(pick = "1").count)
    }

    @Test
    fun lastWatchedPutsTheLatestPlayedFirstAndTheUnplayedLast() {
        val c =
            catalog(
                Json.watch(1, watched = true, played = "2025-05-01T00:00:00Z"),
                Json.watch(3, position = 1000, played = "2025-06-01T00:00:00Z"),
                Json.watch(401, watched = true, played = "2025-04-01T00:00:00Z"),
                Json.watch(102, position = 1000, played = "2025-07-01T00:00:00Z"),
            )
        assertEquals(
            listOf("3", "1", "2"),
            c.grid(ItemKind.movie, sort = GridSort.LastWatched).map { it.id },
        )
        assertEquals(
            listOf("10", "20"),
            c.grid(ItemKind.show, sort = GridSort.LastWatched).map { it.id },
        )
        assertEquals(
            listOf("Recently added", "Title", "Released", "Last watched"),
            GridSort.entries.map { it.label },
        )
    }

    private fun shown(
        kind: ItemKind,
        audience: Audience?,
        genre: String? = null,
        from: Catalog = catalog(),
    ) = from.grid(kind, Filters(pick = genre, audience = audience)).map { it.id }

    @Test
    fun theForPickKeepsTheTitlesShownForThatAudience() {
        assertEquals(listOf("1", "2", "3"), shown(ItemKind.movie, null))
        assertEquals(emptyList<String>(), shown(ItemKind.movie, Audience.adults))
        assertEquals(listOf("1", "3"), shown(ItemKind.movie, Audience.everyone))
        assertEquals(listOf("2"), shown(ItemKind.movie, Audience.kids))
        assertEquals(listOf("10"), shown(ItemKind.show, Audience.adults))
        assertEquals(emptyList<String>(), shown(ItemKind.show, Audience.everyone))
        assertEquals(listOf("20"), shown(ItemKind.show, Audience.kids))
    }

    @Test
    fun theForPickCombinesWithGenreAndTheToggles() {
        assertEquals(listOf("1"), shown(ItemKind.movie, Audience.everyone, genre = "1"))
        assertEquals(emptyList<String>(), shown(ItemKind.movie, Audience.kids, genre = "1"))
        assertEquals(listOf("10"), shown(ItemKind.show, Audience.adults, genre = "1"))
        val watched = catalog(Json.watch(1, watched = true))
        assertEquals(
            listOf("3"),
            watched
                .grid(
                    ItemKind.movie,
                    Filters(setOf(ListFilter.Unwatched), audience = Audience.everyone),
                )
                .map { it.id },
        )
        assertEquals(2, Filters(pick = "1", audience = Audience.kids).count)
        assertEquals(1, Filters(audience = Audience.kids).count)
    }

    @Test
    fun forKidsAlsoReachesTheKidsTitlesHeldApartAndNoOtherForDoes() {
        val c = holding()
        assertEquals(listOf("5", "2"), shown(ItemKind.movie, Audience.kids, from = c))
        assertEquals(listOf("30"), shown(ItemKind.show, Audience.kids, genre = "9", from = c))
        for (audience in listOf(null, Audience.adults, Audience.everyone)) {
            assertEquals(
                shown(ItemKind.movie, audience),
                shown(ItemKind.movie, audience, from = c),
            )
            assertEquals(shown(ItemKind.show, audience), shown(ItemKind.show, audience, from = c))
        }
    }

    @Test
    fun theKidsPickFollowsTheShownAudienceNotTheRating() {
        // Flow is rated R with the override on; Alien is rated PG with it off.
        assertEquals(
            listOf("2"),
            catalog().grid(ItemKind.movie, Filters(audience = Audience.kids)).map { it.id },
        )
    }

    private val held =
        listOf(
                Json.item("5", "movie", "Cars", added = "2025-06-01T00:00:00Z", kids = true),
                Json.item(
                    "30",
                    "show",
                    "Bing",
                    added = "2025-06-02T00:00:00Z",
                    genres = """[{"id":"9","name":"Animation"}]""",
                    kids = true,
                ),
                Json.item("31", "season", "Season 1", parent = 30, season = 1, kids = true),
                Json.item(
                    "501",
                    "episode",
                    "Shoes",
                    parent = 31,
                    season = 1,
                    episode = 1,
                    kids = true,
                ),
            )
            .map(::item)

    private fun holding(vararg watch: String) = Catalog(items, watch.map(::watch), held)

    @Test
    fun heldKidsTitlesShowOnlyUnderThePillAndOpenLikeAnyTitle() {
        val c = holding(Json.watch(501, position = 1000))
        assertEquals(
            listOf("5", "2"),
            c.grid(ItemKind.movie, Filters(audience = Audience.kids)).map { it.id },
        )
        assertEquals(
            listOf("30", "20"),
            c.grid(ItemKind.show, Filters(audience = Audience.kids)).map { it.id },
        )
        assertTrue(
            "5" !in c.grid(ItemKind.movie, Filters(setOf(ListFilter.Unwatched))).map { it.id },
        )
        assertTrue(
            "30" !in c.grid(ItemKind.show, Filters(setOf(ListFilter.InProgress))).map { it.id },
        )

        assertEquals("Bing", Catalog.title(c.item("30")!!))
        assertEquals(listOf("31"), c.children("30").map { it.id })
        assertEquals(listOf("501"), c.episodes("30").map { it.id })
        assertEquals("30", c.show(c.item("501")!!)?.id)
        assertEquals(1, c.unwatchedCount("30"))
        assertTrue(c.isInProgress("501"))
    }

    @Test
    fun heldKidsTitlesNeverReachTheFilters() {
        val c = holding(Json.watch(501, position = 1000))
        assertEquals(listOf("Drama"), c.genres(ItemKind.show).map { it.name })
        assertEquals(
            c.grid(ItemKind.show).map { it.id },
            catalog().grid(ItemKind.show).map { it.id },
        )
        assertEquals(
            catalog().grid(ItemKind.movie).map { it.id },
            c.grid(ItemKind.movie).map { it.id },
        )
    }

    @Test
    fun aHeldTitleChangedInPlaceKeepsTheHeldOnesAndLeavesThePillWhenNoLongerKids() {
        val c = holding()
        assertEquals(
            listOf("5", "2"),
            c.grid(ItemKind.movie, Filters(audience = Audience.kids)).map { it.id },
        )
        val off = c.with(item(Json.item("5", "movie", "Cars", kids = false)))
        assertEquals(
            listOf("2"),
            off.grid(ItemKind.movie, Filters(audience = Audience.kids)).map { it.id },
        )
        assertEquals(
            listOf("30", "20"),
            off.grid(ItemKind.show, Filters(audience = Audience.kids)).map { it.id },
        )
    }

    @Test
    fun aStoredChoiceIsReadBackByNameElseTheDefault() {
        assertEquals(GridSort.Year, enumNamed("Year", GridSort.RecentlyAdded))
        assertEquals(GridSort.RecentlyAdded, enumNamed("Gone", GridSort.RecentlyAdded))
        assertEquals(GridSort.Title, enumNamed(null, GridSort.Title))
    }

    @Test
    fun homeCaptionsNameTheShowAndTheTimeLeft() {
        val c =
            catalog(
                Json.watch(202, position = 21 * 60_000L),
                Json.watch(1, position = 94 * 60_000L),
            )
        val episode = c.item("202")!!
        assertEquals("Severance", c.heading(episode))
        assertEquals("S2 E2 · 23m left", c.leftCaption(episode))
        assertEquals("S2 E2 · Goodbye · 23m left", c.leftCaption(episode, named = true))
        assertEquals("1h 12m left", c.leftCaption(c.item("1")!!))
    }

    @Test
    fun aTileThatPlaysAtOnceSaysSo() {
        val c = catalog()
        assertEquals("Play Severance, S2 E2", c.playLabel(c.item("202")!!))
        assertEquals("Play ${c.heading(c.item("1")!!)}", c.playLabel(c.item("1")!!))
    }

    @Test
    fun captionsReadRuntimeFirst() {
        val c = catalog()
        assertEquals("2h 46m · 2024", c.caption(c.item("1")!!))
        assertEquals("50m · 2 seasons", c.caption(c.item("10")!!))
        assertEquals(
            "7m · 1 season",
            c.caption(
                c.item("20")!!.copy(metadata = c.item("20")!!.metadata?.copy(runtimeMinutes = 7)),
            ),
        )
        assertEquals("2 episodes", c.caption(c.item("11")!!))
        assertEquals("57m · Severance", c.caption(c.item("101")!!))
        assertEquals("Severance", c.caption(c.item("301")!!))
    }

    @Test
    fun aShowsPlayTargetFollowsTheFourCases() {
        fun label(scope: String, vararg watch: String) = catalog(*watch).playTarget(scope)?.label
        assertEquals("Play S1E1", label("10"))
        assertEquals("Resume S1E2", label("10", Json.watch(102, position = 60_000)))
        assertEquals(
            "Play S1E2",
            label("10", Json.watch(101, watched = true, played = "2025-05-01T00:00:00Z")),
        )
        assertEquals("Play S2E2", label("12", Json.watch(201, watched = true)))
        assertEquals(
            "Play S1E1",
            label(
                "10",
                Json.watch(101, watched = true),
                Json.watch(102, watched = true),
                Json.watch(201, watched = true),
                Json.watch(202, watched = true),
            ),
        )
        assertEquals(
            "Play S1E1",
            label("11", Json.watch(101, watched = true), Json.watch(102, watched = true)),
        )
    }

    @Test
    fun detailHeadersNameTheKindsAsTheStandardSays() {
        val c = catalog()
        assertEquals("Dune (2024)", c.detailTitle(c.item("1")!!))
        assertEquals("PG-13", c.rating(c.item("1")!!))
        assertEquals("2h 46m · Drama", c.facts(c.item("1")!!))
        assertEquals("Season 2", c.detailTitle(c.item("12")!!))
        assertEquals("2 episodes", c.facts(c.item("12")!!))
        assertEquals("1. Good News", c.detailTitle(c.item("101")!!))
        assertEquals("57m", c.facts(c.item("101")!!))
        assertEquals("50m · 2 seasons · Drama", c.facts(c.item("10")!!))
        assertNull(c.rating(c.item("101")!!))
    }
}
