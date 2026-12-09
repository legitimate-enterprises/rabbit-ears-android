package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.ItemMetadata
import enterprises.legitimate.rabbitears.api.models.WatchState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fixture schema is the server's, and the mappers build from its rows what the server's REST
 * answers carry for the same rows, as this client decodes them.
 */
class ReplicaRowsTest {
    private val fixture = ReplicaFixture()

    @After fun tearDown() = runBlocking { fixture.remove() }

    @Test
    fun anOrderRunsBackwardsTermByTermWithRowsLackingAValueStillLast() {
        assertEquals(
            "dur IS NULL, dur, v.id DESC",
            ReplicaRows.reversed("dur IS NULL, dur DESC, v.id"),
        )
        assertEquals(
            "COALESCE(m.published_at, 0), v.parsed_title COLLATE NOCASE DESC",
            ReplicaRows.reversed("COALESCE(m.published_at, 0) DESC, v.parsed_title COLLATE NOCASE"),
        )
    }

    @Test
    fun anInMemoryOrderRunsBackwardsWithRowsLackingAValueStillLast() {
        val years = listOf(1999, null, 2024, 1980)
        fun order(reversed: Boolean) =
            ReplicaRows.ordered(compareByDescending<Int?> { it ?: 0 }, reversed) { it == null }
        assertEquals(listOf(2024, 1999, 1980, null), years.sortedWith(order(false)))
        assertEquals(listOf(1980, 1999, 2024, null), years.sortedWith(order(true)))
    }

    @Test
    fun theV1SchemaRunsOnTheBundledSqliteAndEveryViewReads() {
        ReplicaFixture.driver.open(":memory:").use { db ->
            db.script(resource("v1.sql"))
            db.script(resource("sample.sql"))
            val views =
                db.rows("SELECT name FROM sqlite_master WHERE type = 'view' ORDER BY name") {
                    it.getText(0)
                }
            assertEquals(
                listOf(
                    "credit_shown",
                    "item_file",
                    "item_genre_shown",
                    "item_keyword_shown",
                    "item_shown",
                    "kids_item",
                    "membership",
                    "metadata_setting",
                    "music_album",
                    "music_artist",
                    "music_song",
                    "occasion_member",
                    "playlist_reach",
                    "playlist_row",
                    "profile_art",
                    "profile_audience",
                    "profile_collection_art",
                    "profile_home_row",
                    "profile_item",
                    "profile_item_open",
                    "profile_playlist",
                    "profile_station",
                ),
                views,
            )
            for (view in views) db.rows("SELECT * FROM $view LIMIT 1") {}
            val shown =
                db.rows("SELECT count(*) FROM profile_item WHERE account_id = ${sqlId(103)}") {
                    it.getLong(0)
                }
            assertTrue("the sample's views find rows", shown.single() > 0)
            assertEquals(listOf("3.50.1"), db.rows("SELECT sqlite_version()") { it.getText(0) })
        }
    }

    /** Each row carries the art addresses profile_art names for the profile reading it. */
    @Test
    fun everyRowCarriesTheArtTheReplicaNamesForItsProfile() = runBlocking {
        val replica = fixture.v1 { db ->
            db.account(1, "Avery")
            db.account(2, "Robin", kind = "kid")
            db.item(10, "movie", "Dune", rating = "G")
            db.item(11, "show", "Andor", rating = "TV-G")
            db.item(12, "season", "Season 1", parent = 11, season = 1)
            db.item(13, "episode", "One", parent = 12, season = 1, episode = 1)
            db.art(10, poster = "dune", backdrop = "dune-wide")
            db.art(11, poster = "andor")
        }
        val found = replica.read { ReplicaRows.items(it, listOf(uid(10), uid(13)), uid(1)) }
        assertEquals(listOf(address("dune"), address("andor")), found.map { it.posterUrl })
        assertEquals(
            listOf(address("dune-wide", store = "w1280"), null),
            found.map { it.backdropUrl },
        )
    }

    /**
     * A poster in the server's own store shows by its file name, as the server shows it to all but
     * an admin; TMDB's path is shown whole, and so is the address the image is at.
     */
    @Test
    fun anItemsStoredArtShowsByItsFileNameAndTmdbsWhole() = runBlocking {
        val replica = fixture.v1 { db ->
            db.account(1, "Avery")
            db.preferLocal()
            db.item(10, "movie", "Dune")
            db.item(11, "movie", "Heat")
            db.art(10, poster = "dune", backdrop = "dune-wide")
            db.execute(
                "INSERT INTO item_metadata(item_id, source, status, poster_path, backdrop_path) " +
                    "VALUES (?, 'local', 'matched', 'local/heat.jpg', 'local/heat-wide.jpg')",
                idBytes(11),
            )
        }
        val found = replica.read { ReplicaRows.items(it, listOf(uid(10), uid(11)), uid(1)) }
        assertEquals(listOf("/dune.jpg", "heat.jpg"), found.map { it.metadata?.posterPath })
        assertEquals(
            listOf("/dune-wide.jpg", "heat-wide.jpg"),
            found.map { it.metadata?.backdropPath },
        )
        assertEquals("/api/v2/artwork/local/heat.jpg", found.last().posterUrl)
    }

    private suspend fun items(replica: Replica, vararg ids: Int): Map<String, Item> =
        replica.read { db -> ReplicaRows.items(db, ids.map(::uid), uid(103)) }.associateBy { it.id }

    /** The replica keeps no instants of an item's row: both are its addedAt. */
    private fun item(fields: String, library: Int = 1, genres: String = "[]"): Item =
        decode(
            """{"libraryId":${jsonId(library)},"addedAt":"1970-01-01T00:00:00Z",""" +
                """"createdAt":"1970-01-01T00:00:00Z","modifiedAt":"1970-01-01T00:00:00Z",""" +
                """"genres":$genres,$fields}""",
        )

    /** The sample's server settings show local metadata first, then TMDB's. */
    @Test
    fun theSamplesItemsReadAsTheServerAnswersThem() = runBlocking {
        val replica = fixture.v1(sample = true)
        val found = items(replica, 1, 2, 3, 8, 9, 11, 17)
        assertEquals(
            "the rating is the local row's, the provider and status the remote row's",
            item(
                """"id":${jsonId(2)},"kind":"movie","parsedTitle":"PG Movie",""" +
                    """"sortTitle":"PG Movie","shownAudience":"everyone","kidsContent":false,""" +
                    """"metadata":{"provider":"tmdb","status":"unmatched","contentRating":"PG"}""",
            ),
            found[uid(2)],
        )
        assertEquals(
            item(
                """"id":${jsonId(3)},"kind":"movie","parsedTitle":"PG-13 Movie",""" +
                    """"sortTitle":"PG-13 Movie","shownAudience":"everyone","kidsContent":false,""" +
                    """"metadata":{"status":"unmatched","contentRating":"PG-13"}""",
            ),
            found[uid(3)],
        )
        assertEquals(
            item(
                """"id":${jsonId(1)},"kind":"movie","parsedTitle":"G Movie",""" +
                    """"sortTitle":"G Movie","shownAudience":"kids","kidsContent":true,""" +
                    """"metadata":{"status":"unmatched","contentRating":"G"}""",
                genres = """[{"id":${jsonId(1)},"name":"Drama"}]""",
            ),
            found[uid(1)],
        )
        assertEquals("rated R, marked for kids", true, found[uid(9)]?.kidsContent)
        assertEquals(Audience.kids, found[uid(9)]?.audience)
        assertEquals(Audience.kids, found[uid(9)]?.shownAudience)
        assertEquals("rated G, marked for everyone", false, found[uid(8)]?.kidsContent)
        assertEquals(Audience.everyone, found[uid(8)]?.audience)
        assertEquals(Audience.everyone, found[uid(8)]?.shownAudience)
        assertEquals(true, found[uid(17)]?.kidsContent)
        assertEquals(
            "only movies and shows say whether they are kids' content",
            item(
                """"id":${jsonId(11)},"parentId":${jsonId(10)},"kind":"season",""" +
                    """"parsedTitle":"Tots"""",
                library = 2,
            ),
            found[uid(11)],
        )
    }

    @Test
    fun everyFieldOfAnItemComesFromItsOwnColumn() = runBlocking {
        val replica = fixture.v1 { db ->
            db.script(
                """
                INSERT INTO item(id, library_id, parent_id, kind, parsed_title, parsed_year, season_number,
                    episode_number, added_at, audience) VALUES
                    (${sqlId(31)}, ${sqlId(4)}, ${sqlId(30)}, 'episode', 'Dune Day', 2023, 2, 7, 1714521600250,
                        NULL),
                    (${sqlId(32)}, ${sqlId(4)}, NULL, 'movie', 'Dune Two', 2024, NULL, NULL, 1714521600000, NULL),
                    (${sqlId(33)}, ${sqlId(4)}, NULL, 'movie', 'Leap', NULL, NULL, NULL, 0, NULL);
                INSERT INTO item_metadata(item_id, source, provider, provider_id, status, title, overview,
                    release_date, runtime_minutes, content_rating, poster_path, backdrop_path) VALUES
                    (${sqlId(31)}, 'remote', 'tmdb', 693134, 'matched', 'Arrakis', 'Sand.', '2024-02-27', 166,
                        'PG-13', '/p.jpg', '/b.jpg'),
                    (${sqlId(32)}, 'remote', 'tmdb', 5, 'matched', '', '', '2024', NULL, '', NULL, NULL),
                    (${sqlId(33)}, 'remote', 'tmdb', 6, 'matched', NULL, NULL, '2023-02-29', NULL, 'G', NULL, NULL);
                INSERT INTO genre(id, name, tmdb_id) VALUES (${sqlId(878)}, 'Science Fiction', 878),
                    (${sqlId(12)}, 'adventure', NULL);
                INSERT INTO item_genre(item_id, genre_id, source) VALUES (${sqlId(31)}, ${sqlId(878)}, 'remote'),
                    (${sqlId(31)}, ${sqlId(12)}, 'remote'), (${sqlId(32)}, ${sqlId(12)}, 'local');
                INSERT INTO edition(id, item_id) VALUES (${sqlId(1)}, ${sqlId(31)}), (${sqlId(2)}, ${sqlId(32)});
                INSERT INTO edition_file(edition_id, media_file_id) VALUES (${sqlId(1)}, ${sqlId(1)}),
                    (${sqlId(2)}, ${sqlId(2)}), (${sqlId(2)}, ${sqlId(3)});
                INSERT INTO media_file(id, missing_at)
                    VALUES (${sqlId(1)}, 5), (${sqlId(2)}, 5), (${sqlId(3)}, NULL);
                """
                    .trimIndent() + "\n",
            )
            for (id in 31..33) db.shown(id)
        }
        val found = items(replica, 31, 32, 33)
        assertEquals(
            "its only file is missing",
            decode<Item>(
                """{"id":${jsonId(31)},"libraryId":${jsonId(4)},"parentId":${jsonId(30)},""" +
                    """"kind":"episode","parsedTitle":"Dune Day","parsedYear":2023,""" +
                    """"seasonNumber":2,"episodeNumber":7,"addedAt":"2024-05-01T00:00:00.25Z",""" +
                    """"createdAt":"2024-05-01T00:00:00.25Z","modifiedAt":"2024-05-01T00:00:00.25Z",""" +
                    """"genres":[{"id":${jsonId(12)},"name":"adventure"},""" +
                    """{"id":${jsonId(878)},"name":"Science Fiction","tmdbId":878}],""" +
                    """"metadata":{"provider":"tmdb","providerId":693134,"status":"matched",""" +
                    """"title":"Arrakis","overview":"Sand.","releaseDate":"2024-02-27",""" +
                    """"runtimeMinutes":166,"contentRating":"PG-13","posterPath":"/p.jpg",""" +
                    """"backdropPath":"/b.jpg"},"unavailable":true}""",
            ),
            found[uid(31)],
        )
        assertNull("one of its files is there", found[uid(32)]?.unavailable)
        assertEquals(
            "empty text and a date that is not a day are left out",
            ItemMetadata(
                ItemMetadata.Status.matched,
                ItemMetadata.Provider.tmdb,
                providerId = 5,
            ),
            found[uid(32)]?.metadata,
        )
        assertEquals(
            "the remote row hides the local genres",
            emptyList<Any>(),
            found[uid(32)]?.genres,
        )
        assertEquals("unrated is not kids' content", false, found[uid(32)]?.kidsContent)
        assertNull("no such day", found[uid(33)]?.metadata?.releaseDate)
        assertEquals(true, found[uid(33)]?.kidsContent)
    }

    @Test
    fun theLocalShownAudienceAgreesWithTheServersOnTheSample() = runBlocking {
        val replica = fixture.v1(sample = true)
        val shown = replica.read { db ->
            db.rows("SELECT COUNT(*) FROM item WHERE shown_audience IS NOT NULL") { it.getLong(0) }
        }
        val differing = replica.read { db ->
            db.rows(
                "SELECT COUNT(*) FROM item WHERE shown_audience IS NOT " +
                    ReplicaRows.shownAudienceSql("audience"),
            ) {
                it.getLong(0)
            }
        }
        assertTrue("the sample has movies and shows", shown.single() > 5)
        assertEquals(listOf(0L), differing)
    }

    @Test
    fun aWatchStateReadsAsTheServerAnswersIt() = runBlocking {
        val replica =
            fixture.v1(sample = true) { db ->
                db.execute(
                    "INSERT INTO watch_state VALUES (?, ?, 61000, 1, 3, 1777593600250, 1777680000000, ?)",
                    idBytes(101),
                    idBytes(20),
                    idBytes(6),
                )
            }
        val states = replica.read { db ->
            db.rows(
                "SELECT * FROM watch_state WHERE account_id IN (?, ?) ORDER BY item_id",
                idBytes(101),
                idBytes(103),
            ) {
                ReplicaRows.watchState(it.row())
            }
        }
        assertEquals(
            listOf(
                decode<WatchState>(
                    """{"itemId":${jsonId(2)},"positionMs":7,"watched":false,"playCount":0,""" +
                        """"changedAt":"1970-01-01T00:00:00Z"}""",
                ),
                decode(
                    """{"itemId":${jsonId(20)},"positionMs":61000,"editionId":${jsonId(6)},""" +
                        """"watched":true,"playCount":3,"lastPlayedAt":"2026-05-01T00:00:00.25Z",""" +
                        """"changedAt":"2026-05-02T00:00:00Z"}""",
                ),
            ),
            states,
        )
    }

    private inline fun <reified T> decode(json: String): T =
        Serializer.kotlinxSerializationJson.decodeFromString(json)
}

/** uid(n) as a JSON string. */
private fun jsonId(n: Int) = "\"${uid(n)}\""
