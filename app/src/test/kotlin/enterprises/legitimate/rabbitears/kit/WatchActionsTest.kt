package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Each watch-state action leaves the row the server's watch-state repository stores, and queues the
 * call that replays it.
 */
class WatchActionsTest : ActionQueueCase() {
    /** The queue's now, as the replica stores it. */
    private val now = NOW.toEpochMilli()

    /**
     * Avery an adult (1) and Kit a kid to TV-PG (3). Dune (20) has a tagged cut on disk (5), an
     * untagged one gone (6) and an untagged one on disk (7). Alpha (10) is TV-PG and Night (16)
     * TV-MA; Shop (50) is a kids' channel; an album (60) is not watched.
     */
    private suspend fun library(rows: (SQLiteConnection) -> Unit = {}): Replica = fixture.v1 { db ->
        db.account(1, "Avery")
        db.account(3, "Kit", kind = "kid", movies = "PG", tv = "TV-PG")
        db.item(20, "movie", "Dune", rating = "PG-13")
        db.edition(5, of = 20, tag = "Extended")
        db.file(50, edition = 5)
        db.edition(6, of = 20)
        db.file(60, edition = 6, missing = true)
        db.edition(7, of = 20)
        db.file(70, edition = 7)
        db.item(10, "show", "Alpha", rating = "TV-PG")
        db.item(11, "season", "Season 1", parent = 10, season = 1, rating = "TV-PG")
        db.item(13, "episode", "Second", parent = 11, season = 1, episode = 2, rating = "TV-PG")
        db.item(12, "episode", "Pilot", parent = 11, season = 1, episode = 1, rating = "TV-PG")
        db.item(14, "season", "Season 2", parent = 10, season = 2)
        db.item(15, "episode", "Dark", parent = 14, season = 2, episode = 1)
        db.item(16, "show", "Night", rating = "TV-MA")
        db.item(17, "season", "Season 1", parent = 16, season = 1)
        db.item(18, "episode", "Late", parent = 17, season = 1, episode = 1)
        db.execute("INSERT INTO library(id, name, kind) VALUES (${sqlId(2)}, 'Youtube', 'youtube')")
        db.script(
            """
                INSERT INTO item(id, library_id, parent_id, kind, parsed_title, added_at) VALUES
                    (${sqlId(50)}, ${sqlId(2)}, NULL, 'channel', 'Shop', 0),
                    (${sqlId(52)}, ${sqlId(2)}, ${sqlId(50)}, 'video', 'B', 0),
                    (${sqlId(51)}, ${sqlId(2)}, ${sqlId(50)}, 'video', 'A', 0);
                UPDATE item SET kids_content = 1 WHERE id = ${sqlId(50)};
                INSERT INTO item(id, library_id, kind, parsed_title, added_at)
                    VALUES (${sqlId(60)}, ${sqlId(1)}, 'album', 'Hits', 0);
                """
                .trimIndent() + "\n",
        )
        rows(db)
    }

    /**
     * position, watched, play count, last played, changed, and the edition as its uid(n) number.
     */
    private suspend fun state(replica: Replica, item: Int, profile: Int = 1): List<Long?>? =
        replica.read { db ->
            db.rows(
                    "SELECT position_ms, watched, play_count, last_played_at, changed_at, edition_id " +
                        "FROM watch_state WHERE account_id = ? AND item_id = ?",
                    idBytes(profile),
                    idBytes(item),
                ) { s ->
                    (0 until 5).map { if (s.isNull(it)) null else s.getLong(it) } +
                        (if (s.isNull(5)) null else Uid.text(s.getBlob(5)).takeLast(12).toLong(16))
                }
                .firstOrNull()
        }

    /** A stored state: position, watched, play count, last played, changed, edition uid(n). */
    private fun store(
        item: Int,
        values: List<Long?>,
        profile: Int = 1,
    ): (SQLiteConnection) -> Unit = { db ->
        db.execute(
            "INSERT INTO watch_state VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            idBytes(profile),
            idBytes(item),
            *values.take(5).toTypedArray(),
            values[5]?.let { idBytes(it.toInt()) },
        )
    }

    private fun JsonObject.text(key: String) =
        get(key)?.takeIf { it != JsonNull }?.jsonPrimitive?.content

    private fun body() = sent().first().getValue("body").jsonObject

    /** Each queued action is a call of the spec's route for its operation. */
    private suspend fun assertRoutes(replica: Replica) {
        val queued = replica.read { db ->
            db.rows("SELECT operation_id, method, path FROM queue.action") {
                Triple(it.getText(0), it.getText(1), it.getText(2))
            }
        }
        for ((operation, method, path) in queued) {
            val route = Spec.routes.getValue(operation)
            val template =
                Regex(
                    route.path
                        .split(Regex("\\{[^}]+}"))
                        .joinToString("[^/]+", transform = Regex::escape),
                )
            assertEquals(operation, route.method, method)
            assertTrue(
                "$path is $operation's ${route.path}",
                template.matches(path.substringBefore("?")),
            )
        }
    }

    @Test
    fun aMarkResumesInTheDefaultCutAndCountsAPlayWhenItBecomesWatched() = runBlocking {
        val replica = library()
        val queue = queue(replica)
        queue.putWatchState(false, positionMs = 600_123, item = uid(20), profileId = uid(1))
        assertEquals(
            "the untagged cut on disk",
            listOf(600_123L, 0, 0, now, now, 7),
            state(replica, 20),
        )
        queue.putWatchState(true, edition = uid(5), item = uid(20), profileId = uid(1))
        assertEquals(listOf(0L, 1, 1, now, now, 5), state(replica, 20))
        queue.putWatchState(true, item = uid(20), profileId = uid(1))
        assertEquals(
            "already watched is no new play",
            listOf(0L, 1, 1, now, now, 7),
            state(replica, 20),
        )
        assertRoutes(replica)

        queue.flush()
        assertEquals(
            List(3) { "/profiles/${uid(1)}/watch-state/${uid(20)}" },
            sent().map { it.text("path") },
        )
        assertEquals("false", body().text("watched"))
        assertEquals("600123", body().text("positionMs"))
        assertNull(body().text("editionId"))
        assertEquals("2027-01-15T08:00:00.123Z", body().text("at"))
        assertEquals(emptyList<String>(), queued(replica))
    }

    @Test
    fun aMarkOverAStateChangedLaterChangesNothing() = runBlocking {
        val later = now + 1
        val replica = library(store(20, listOf(42, 0, 3, later, later, 6)))
        queue(replica).putWatchState(true, item = uid(20), profileId = uid(1))
        assertEquals(listOf(42L, 0, 3, later, later, 6), state(replica, 20))
    }

    @Test
    fun aSelectionMarksEachEpisodeTheProfileMaySeeEachVideoAndKeepsTheCut() = runBlocking {
        val replica = library(store(12, listOf(42, 0, 2, 9, 9, 5), profile = 3))
        val queue = queue(replica)
        queue.putWatchStates(true, listOf(uid(10), uid(50), uid(12)), uid(3), replica)
        assertEquals(listOf(0L, 1, 3, now, now, 5), state(replica, 12, profile = 3))
        assertEquals(listOf(0L, 1, 1, now, now, null), state(replica, 13, profile = 3))
        assertEquals(1L, state(replica, 15, profile = 3)?.get(1))
        assertEquals(1L, state(replica, 51, profile = 3)?.get(1))
        assertRoutes(replica)

        queue.flush()
        assertEquals(
            listOf("/profiles/${uid(3)}/watch-state/batch"),
            sent().map { it.text("path") },
        )
        assertEquals(
            "each once, episodes by number",
            listOf(12, 13, 15, 51, 52).map(::uid),
            body().getValue("itemIds").jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals("true", body().text("watched"))
    }

    @Test
    fun aLargeSelectionGoesInActionsOfAtMostTheItemsLimit() = runBlocking {
        val replica = library { db ->
            for (number in 1..ActionQueue.ITEMS_LIMIT + 6) {
                db.item(
                    1000 + number,
                    "episode",
                    "E$number",
                    parent = 11,
                    season = 1,
                    episode = number,
                )
            }
        }
        val queue = queue(replica)
        queue.putWatchStates(false, listOf(uid(11)), uid(1), replica)
        val touched = replica.read { db ->
            db.rows("SELECT COUNT(*) FROM queue.action_touch GROUP BY action ORDER BY action") {
                it.getLong(0)
            }
        }
        assertEquals(listOf(ActionQueue.ITEMS_LIMIT.toLong(), 8L), touched)
        queue.flush()
        assertEquals(emptyList<String>(), notices.toList())
    }

    @Test
    fun aSelectionWithATitleTheProfileMayNotSeeOrAnAlbumQueuesNothing() = runBlocking {
        val replica = library()
        val queue = queue(replica)
        try {
            queue.putWatchStates(true, listOf(uid(12), uid(18)), uid(3), replica)
            fail("Night is past Kit's ceiling")
        } catch (e: WatchRefusal.NotFound) {}
        try {
            queue.putWatchStates(true, listOf(uid(60)), uid(1), replica)
            fail("albums are not watched")
        } catch (e: WatchRefusal.NotWatchable) {}
        assertNull(state(replica, 12, profile = 3))
        assertEquals(emptyList<String>(), queued(replica))
    }

    @Test
    fun forgettingKeepsAStateChangedLater() = runBlocking {
        val replica = library { db ->
            store(20, listOf(1, 0, 1, 1, now, 7))(db)
            store(12, listOf(1, 0, 1, 1, now + 1, null))(db)
        }
        val queue = queue(replica)
        queue.deleteWatchState(uid(20), uid(1))
        queue.deleteWatchState(uid(12), uid(1))
        assertNull(state(replica, 20))
        assertNotNull(state(replica, 12))
        assertRoutes(replica)
        queue.flush()
        assertEquals(
            "/profiles/${uid(1)}/watch-state/${uid(20)}?at=2027-01-15T08%3A00%3A00.123Z",
            sent().first().text("path"),
        )
    }

    @Test
    fun aDismissForgetsOnlyWhereToResumeUnlessTheStateIsLaterOrNotInProgress() = runBlocking {
        val earlier = now - 60_000
        val replica = library { db ->
            store(20, listOf(600_000, 1, 2, earlier, earlier, 7))(db)
            store(12, listOf(500, 0, 1, earlier, now + 1, null))(db)
            store(13, listOf(0, 1, 1, earlier, earlier, null))(db)
        }
        val queue = queue(replica)
        for (item in listOf(20, 12, 13)) queue.dismissWatchState(uid(item), uid(1))
        assertEquals(
            "watched, plays, last play and cut stay",
            listOf(0L, 1, 2, earlier, now, 7),
            state(replica, 20),
        )
        assertEquals(listOf(500L, 0, 1, earlier, now + 1, null), state(replica, 12))
        assertEquals(listOf(0L, 1, 1, earlier, earlier, null), state(replica, 13))
        assertRoutes(replica)
        queue.flush()
        assertEquals("DELETE", sent().first().text("method"))
        assertEquals(
            "/profiles/${uid(1)}/watch-state/${uid(20)}/position?at=2027-01-15T08%3A00%3A00.123Z",
            sent().first().text("path"),
        )
    }

    @Test
    fun aPlayAddsOneKeepsTheLaterLastPlayAndWatchesOnlyOverAnOlderState() = runBlocking {
        val earlier = now - 60_000
        val replica = library { db ->
            store(20, listOf(500, 0, 2, now, earlier, 5))(db)
            store(12, listOf(500, 0, 2, earlier, now + 5, 5))(db)
        }
        val queue = queue(replica)
        val ended = Instant.ofEpochMilli(earlier + 1000)
        queue.recordPlay(uid(20), null, uid(1), ended)
        assertEquals(
            "the default cut, the later last play",
            listOf(0L, 1, 3, now, earlier + 1000, 7),
            state(replica, 20),
        )
        queue.recordPlay(uid(12), uid(6), uid(1), ended)
        assertEquals(listOf(500L, 0, 3, earlier + 1000, now + 5, 5), state(replica, 12))
        queue.recordPlay(uid(13), null, uid(1), Instant.parse("4001-01-01T00:00:00Z"))
        assertEquals(
            "a time ahead is now; no cut has a file",
            listOf(0L, 1, 1, now, now, null),
            state(replica, 13),
        )
        assertRoutes(replica)

        queue.flush()
        assertEquals(
            "/profiles/${uid(1)}/watch-state/${uid(20)}/plays",
            sent().first().text("path"),
        )
        assertNull(body().text("editionId"))
        assertNotNull(body().text("at"))
    }
}

/** Rows of sync schema 1. Instants are Unix milliseconds. */
private fun SQLiteConnection.item(
    id: Int,
    kind: String,
    title: String,
    parent: Int? = null,
    season: Int? = null,
    episode: Int? = null,
    rating: String? = null,
) {
    execute(
        "INSERT INTO item(id, library_id, parent_id, kind, parsed_title, season_number, " +
            "episode_number, added_at) VALUES (?, ?, ?, ?, ?, ?, ?, 1767225600000)",
        idBytes(id),
        idBytes(1),
        parent?.let(::idBytes),
        kind,
        title,
        season,
        episode,
    )
    execute(
        "INSERT INTO item_metadata(item_id, source, provider, status, content_rating) " +
            "VALUES (?, 'remote', 'tmdb', 'matched', ?)",
        idBytes(id),
        rating,
    )
}

/** A profile of household uid(7); a kid's ceilings are the server's ratings, as PG or TV-Y7. */
private fun SQLiteConnection.account(
    id: Int,
    name: String,
    kind: String = "adult",
    movies: String? = null,
    tv: String? = null,
) =
    execute(
        "INSERT INTO account(id, kind, name, is_admin, household_id, filter_mode, movie_ceiling, " +
            "tv_ceiling, created_at, modified_at, hide_kids_content, no_autoplay, has_pin, pending) " +
            "VALUES (?, ?, ?, 0, ${sqlId(7)}, 'ratings', ?, ?, 0, 0, 0, 0, 0, 0)",
        idBytes(id),
        kind,
        name,
        movies,
        tv,
    )

private fun SQLiteConnection.edition(id: Int, of: Int, tag: String? = null) =
    execute("INSERT INTO edition(id, item_id, tag) VALUES (?, ?, ?)", idBytes(id), idBytes(of), tag)

private fun SQLiteConnection.file(id: Int, edition: Int, missing: Boolean = false) {
    execute(
        "INSERT INTO media_file(id, size_bytes, missing_at) VALUES (?, 1000, ?)",
        idBytes(id),
        if (missing) 1 else null,
    )
    execute(
        "INSERT INTO edition_file(edition_id, media_file_id) VALUES (?, ?)",
        idBytes(edition),
        idBytes(id),
    )
}
