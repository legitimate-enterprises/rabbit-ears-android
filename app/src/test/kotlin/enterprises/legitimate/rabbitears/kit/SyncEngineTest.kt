package enterprises.legitimate.rabbitears.kit

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class SyncEngineTest {
    private val fixture = ReplicaFixture()
    private lateinit var replica: Replica
    private val server = FakeServer()
    private val flushes = AtomicInteger()
    private val signOuts = AtomicInteger()

    @Before fun setUp() = runBlocking { replica = fixture.open() }

    @After fun tearDown() = runBlocking { fixture.remove() }

    private fun engine(
        replica: Replica = this.replica,
        flush: suspend () -> Unit = { flushes.incrementAndGet() },
        signOut: suspend () -> Unit = { signOuts.incrementAndGet() },
    ) = SyncEngine(replica, server.api("tok"), flush, signOut)

    /**
     * Answers getSyncChanges by its query, as "schema=1&afterVersion=5"; the rest go to the routes.
     */
    private fun changes(answer: (String) -> Pair<Int, String>?) {
        server.respond = {
            if (it.url.encodedPath.endsWith("/sync/changes")) answer(query(it.url.query)) else null
        }
    }

    /** The query as the server reads it, decoded. */
    private fun query(raw: String?) = raw.orEmpty()

    private fun serve(version: Long, titles: List<String> = emptyList(), rows: String = "") {
        val file = SyncFixture.snapshot(fixture.downloads, version, titles, rows)
        server.file = { if (it.url.encodedPath.endsWith("/sync/snapshot")) file else null }
    }

    private suspend fun adopt(
        version: Long,
        titles: List<String> = emptyList(),
        rows: String = "",
    ) =
        replica.adopt(
            SyncFixture.snapshot(fixture.downloads, version, titles, rows),
            ReplicaSearch::build,
        )

    private val queries
        get() = server.called("GET /sync/changes").map { query(it.query) }

    private fun queries(route: String) = server.called(route).map { query(it.query) }

    private suspend fun rows(sql: String, replica: Replica = this.replica): List<String> =
        replica.read { db ->
            db.rows(sql) { s ->
                (0 until s.getColumnCount()).joinToString(" ") { i ->
                    when (val v = s.value(i)) {
                        null -> "nil"
                        // A uid(n) id reads as its n, so a text id never passes for one.
                        is ByteArray -> number(v) ?: v.contentToString()
                        else -> "$v"
                    }
                }
            }
        }

    /** n of an id uid(n). */
    private fun number(bytes: ByteArray): String? {
        val text = if (bytes.size == 16) Uid.text(bytes) else return null
        if (!text.startsWith("00000000-0000-7000-8000-")) return null
        return text.takeLast(12).toLong(16).toString()
    }

    private suspend fun state(replica: Replica = this.replica) =
        rows("SELECT version, cursor FROM sync_state", replica)

    private suspend fun search(query: String) = replica.read { ReplicaSearch.items(query, it) }

    private fun error(status: Int, code: String) =
        status to """{"code":"$code","message":"$code"}"""

    private fun movie(n: Int, title: String) =
        SyncFixture.Table(
            "item",
            """["id","kind","parsed_title"]""",
            """[[${id(n)},"movie","$title"]]""",
        )

    private fun id(n: Int) = SyncFixture.id(n)

    @Test
    fun aColdStartTakesASnapshotThenCatchesUpFromItsVersion() = runBlocking {
        serve(version = 9, titles = listOf("Antenna", "Bunny"))
        changes {
            if ("afterVersion=" in it) 200 to SyncFixture.diff(9)
            else 200 to SyncFixture.mode("snapshot")
        }

        engine().catchUp()

        assertEquals(listOf("schema=1", "schema=1&afterVersion=9"), queries)
        assertEquals(listOf("schema=1"), queries("GET /sync/snapshot"))
        assertEquals("Bearer tok", server.calls.first().auth)
        assertEquals(listOf("Antenna", "Bunny"), rows("SELECT parsed_title FROM item ORDER BY id"))
        assertEquals(listOf("9 nil"), state())
        assertEquals("the snapshot is indexed before it is current", listOf(uid(2)), search("unn"))
        assertEquals("no download is left behind", emptyList<String>(), fixture.strays())
        assertEquals(1, flushes.get())
    }

    @Test
    fun aDiffUpsertsRowsAndDeletesTombstonesByEveryKeyShape() = runBlocking {
        adopt(
            version = 5,
            titles = listOf("Antenna", "Bunny"),
            rows =
                """
                UPDATE item SET kids_content = 1 WHERE id = ${sqlId(1)};
                INSERT INTO item_metadata VALUES (${sqlId(1)}, 'remote', 'Antenna', 'Old');
                INSERT INTO item_genre VALUES (${sqlId(1)}, ${sqlId(10)}, 'tmdb'), (${sqlId(1)}, ${sqlId(11)}, 'local');
                INSERT INTO watch_state VALUES (${sqlId(1)}, ${sqlId(1)}, 0, 0, 1700000000000),
                    (${sqlId(1)}, ${sqlId(2)}, 9, 0, 1700000000000);
                INSERT INTO occasion_phrase VALUES (${sqlId(3)}, 'Merry'), (${sqlId(3)}, 'Jolly');
                INSERT INTO account_card VALUES (${sqlId(2)}, 'Robin', 'kid', 'teal'),
                    (${sqlId(4)}, 'Sam', 'kid', NULL);
                """,
        )
        changes {
            200 to
                SyncFixture.diff(
                    version = 8,
                    tables =
                        listOf(
                            SyncFixture.Table(
                                "item",
                                """["id","kind","parsed_title"]""",
                                """[[${id(1)},"movie","Cable"],[${id(3)},"movie","Dish"]]""",
                            ),
                            SyncFixture.Table(
                                "item_metadata",
                                """["item_id","source","title","overview"]""",
                                """[[${id(1)},"remote","Cable",null]]""",
                            ),
                            SyncFixture.Table(
                                "watch_state",
                                """["account_id","item_id","position_ms","watched","changed_at"]""",
                                """[[${id(1)},${id(1)},500,1,1800000000000]]""",
                            ),
                            SyncFixture.Table(
                                "item_genre",
                                """["item_id","genre_id","source"]""",
                                """[[${id(1)},${id(12)},"tmdb"],[${id(1)},${id(11)},"local"]]""",
                            ),
                            SyncFixture.Table(
                                "account_card",
                                """["id","name","kind","color"]""",
                                """[[${id(2)},"Robin","kid",null]]""",
                            ),
                        ),
                    tombstones =
                        listOf(
                            "item" to "[[${id(2)}]]",
                            "watch_state" to "[[${id(1)},${id(2)}]]",
                            "item_genre" to """[[${id(1)},${id(10)},"tmdb"]]""",
                            "occasion_phrase" to """[[${id(3)},"Merry"]]""",
                            "account_card" to "[[${id(4)}]]",
                        ),
                )
        }

        engine().catchUp()

        assertEquals(listOf("schema=1&afterVersion=5"), queries)
        assertEquals(
            "a column the page leaves out keeps its value",
            listOf("1 Cable 1", "3 Dish nil"),
            rows("SELECT id, parsed_title, kids_content FROM item ORDER BY id"),
        )
        assertEquals(listOf("1 remote Cable nil"), rows("SELECT * FROM item_metadata"))
        assertEquals(listOf("1 1 500 1 1800000000000"), rows("SELECT * FROM watch_state"))
        assertEquals(
            listOf("1 11 local", "1 12 tmdb"),
            rows("SELECT * FROM item_genre ORDER BY genre_id"),
        )
        assertEquals(listOf("3 Jolly"), rows("SELECT * FROM occasion_phrase"))
        assertEquals(
            "a people table is written under its private name",
            listOf("2 Robin kid nil"),
            rows("SELECT * FROM private_account_card"),
        )
        assertEquals(listOf("8 nil"), state())
        assertEquals(listOf(uid(1)), search("cab"))
        assertEquals(listOf(uid(3)), search("dish"))
        assertEquals(emptyList<String>(), search("bunny"))
    }

    @Test
    fun aPassStoppedBetweenPagesResumesAtItsCursorAfterARestart() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna"))
        val cursor = "p2+/="
        var failing = true
        changes { query ->
            when (query) {
                "schema=1&afterVersion=5" ->
                    200 to SyncFixture.diff(5, cursor, listOf(movie(3, "Dish")))
                "schema=1&afterVersion=5&after=$cursor" ->
                    if (failing) error(500, "internal")
                    else 200 to SyncFixture.diff(8, tables = listOf(movie(4, "Eel")))
                else -> null
            }
        }

        assertTrue("the second page failed", runCatching { engine().catchUp() }.isFailure)
        assertEquals("the watermark stays at since mid-pass", listOf("5 $cursor"), state())
        assertEquals(listOf("1", "3"), rows("SELECT id FROM item ORDER BY id"))

        replica.close()
        failing = false
        val restarted = fixture.open()
        engine(restarted).catchUp()

        assertEquals("schema=1&afterVersion=5&after=$cursor", queries.last())
        assertEquals(listOf("1", "3", "4"), rows("SELECT id FROM item ORDER BY id", restarted))
        assertEquals(listOf("8 nil"), state(restarted))
    }

    @Test
    fun aPageNamingWhatTheReplicaLacksIsRefusedWhole() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna"))
        val item = """["id","kind","parsed_title"]"""
        val pages =
            listOf(
                SyncFixture.diff(
                    8,
                    tables =
                        listOf(
                            movie(3, "Dish"),
                            SyncFixture.Table("secret", """["id"]""", "[[${id(1)}]]"),
                        ),
                ),
                SyncFixture.diff(
                    8,
                    tables =
                        listOf(
                            SyncFixture.Table(
                                "item",
                                """["id","kind","parsed_title","path"]""",
                                """[[${id(3)},"movie","D","/x"]]""",
                            ),
                        ),
                ),
                SyncFixture.diff(
                    8,
                    tables =
                        listOf(
                            movie(3, "Dish"),
                            SyncFixture.Table("sync_state", """["version"]""", "[[99]]"),
                        ),
                ),
                SyncFixture.diff(
                    8,
                    tables =
                        listOf(
                            movie(3, "Dish"),
                            SyncFixture.Table("item_shown", """["item_id"]""", "[[${id(3)}]]"),
                        ),
                ),
                SyncFixture.diff(
                    8,
                    tables =
                        listOf(
                            SyncFixture.Table(
                                "item",
                                """["kind","parsed_title"]""",
                                """[["movie","Dish"]]""",
                            ),
                        ),
                ),
                SyncFixture.diff(
                    8,
                    tables = listOf(SyncFixture.Table("item", item, """[[${id(3)},"movie"]]""")),
                ),
                SyncFixture.diff(
                    8,
                    tables = listOf(movie(3, "Dish")),
                    tombstones = listOf("watch_state" to "[[${id(1)}]]"),
                ),
                SyncFixture.diff(
                    8,
                    tables = listOf(movie(3, "Dish")),
                    tombstones = listOf("meta" to """[["a"]]"""),
                ),
                // An id cell that is not a canonical UUIDv7 string.
                SyncFixture.diff(
                    8,
                    tables =
                        listOf(
                            movie(3, "Dish"),
                            SyncFixture.Table("item", item, """[["ABC","movie","X"]]"""),
                        ),
                ),
                SyncFixture.diff(
                    8,
                    tables = listOf(SyncFixture.Table("item", item, """[[4,"movie","X"]]""")),
                ),
                SyncFixture.diff(
                    8,
                    tables = listOf(movie(3, "Dish")),
                    tombstones = listOf("item" to """[["${uid(0xab).uppercase()}"]]"""),
                ),
            )
        for (page in pages) {
            changes { 200 to page }

            try {
                engine().catchUp()
                fail("applied $page")
            } catch (e: SyncEngine.Failure) {}

            assertEquals(page, listOf("1"), rows("SELECT id FROM item ORDER BY id"))
            assertEquals(page, listOf("5 nil"), state())
        }
    }

    @Test
    fun theServerAskingForASnapshotMidLifeReplacesTheReplica() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna"))
        serve(version = 12, titles = listOf("Zed"))
        changes {
            if (it == "schema=1&afterVersion=5") 200 to SyncFixture.mode("snapshot")
            else 200 to SyncFixture.diff(12)
        }

        engine().catchUp()

        assertEquals(listOf("schema=1&afterVersion=5", "schema=1&afterVersion=12"), queries)
        assertEquals(listOf("Zed"), rows("SELECT parsed_title FROM item"))
        assertEquals(listOf("12 nil"), state())
        assertEquals(listOf(uid(1)), search("zed"))
    }

    @Test
    fun anUnsupportedClientStopsSyncingOnceAndKeepsItsReplica() = runBlocking {
        val excluded =
            listOf(
                SyncFixture.mode("unsupported", SyncFixture.ranges(schemaMax = 1)),
                SyncFixture.diff(
                    8,
                    tables = listOf(movie(3, "Dish")),
                    ranges = SyncFixture.ranges("99.0.0", "100.0.0"),
                ),
                SyncFixture.diff(
                    8,
                    tables = listOf(movie(3, "Dish")),
                    ranges = SyncFixture.ranges("0.9.0", "0.20.10"),
                ),
            )
        for (answer in excluded) {
            adopt(version = 5, titles = listOf("Antenna"))
            changes { 200 to answer }
            val before = queries.size
            val engine = engine()
            assertFalse(engine.unsupported)

            engine.catchUp()
            engine.catchUp()

            assertTrue(answer, engine.unsupported)
            assertEquals("asked once, then not again", before + 1, queries.size)
            assertEquals(answer, listOf("1"), rows("SELECT id FROM item ORDER BY id"))
            assertEquals(listOf("5 nil"), state())
        }
        assertEquals("nothing is flushed once unsupported", excluded.size, flushes.get())
    }

    @Test
    fun aNewerServerWithinTheRangesStillSyncs() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna"))
        changes {
            200 to
                SyncFixture.diff(8, ranges = SyncFixture.ranges("0.9.2", "0.104.0", schemaMax = 3))
        }
        val engine = engine()

        engine.catchUp()

        assertFalse(engine.unsupported)
        assertEquals(listOf("8 nil"), state())
    }

    @Test
    fun aFailedSnapshotDownloadLeavesNothingBehind() = runBlocking {
        changes { 200 to SyncFixture.mode("snapshot") }
        server.error("GET /sync/snapshot", 500, "internal")

        assertTrue("the snapshot failed", runCatching { engine().catchUp() }.isFailure)

        assertTrue(replica.isEmpty)
        assertEquals(emptyList<String>(), fixture.strays())
    }

    @Test
    fun idStringsAreStoredAsBlobsThatJoinAndTheirTombstonesDeleteThem() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna", "Bunny"))
        changes {
            200 to
                SyncFixture.diff(
                    version = 8,
                    tables =
                        listOf(
                            SyncFixture.Table(
                                "item",
                                """["id","kind","parsed_title","parent_id"]""",
                                """[[${id(3)},"season","S1",${id(1)}]]""",
                            ),
                            SyncFixture.Table(
                                "item_metadata",
                                """["item_id","source","title","overview"]""",
                                """[[${id(3)},"remote","Season",null]]""",
                            ),
                            SyncFixture.Table(
                                "server_info",
                                """["id","name","metadata_source","metadata_mode"]""",
                                """[[1,"Den","tmdb","remote"]]""",
                            ),
                            SyncFixture.Table(
                                "account",
                                """["id","kind","name","has_pin"]""",
                                """[[${id(4)},"kid","Robin",1]]""",
                            ),
                        ),
                    tombstones = listOf("item" to "[[${id(2)}]]"),
                )
        }

        engine().catchUp()

        assertEquals(
            listOf("blob 16 blob"),
            rows(
                "SELECT typeof(id), length(id), typeof(parent_id) FROM item WHERE parsed_title = 'S1'",
            ),
        )
        assertEquals(
            "the row joins its parent and its metadata",
            listOf("S1 Antenna Season"),
            rows(
                "SELECT c.parsed_title, p.parsed_title, s.title FROM item c JOIN item p ON p.id = c.parent_id " +
                    "JOIN item_shown s ON s.item_id = c.id",
            ),
        )
        assertEquals(
            "the string key deletes the blob row",
            listOf("1", "3"),
            rows("SELECT id FROM item ORDER BY id"),
        )
        assertEquals(
            "an integer key",
            listOf("1 integer Den"),
            rows("SELECT id, typeof(id), name FROM server_info"),
        )
        assertEquals(
            "an untyped column",
            listOf("integer"),
            rows("SELECT typeof(has_pin) FROM account"),
        )
        assertEquals(listOf("8 nil"), state())
    }

    @Test
    fun theDoorbellCatchesUpOnEntryAndOnEachRing() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna"))
        var rings = 0
        server.respond = { request ->
            val query = query(request.url.query)
            when {
                request.url.encodedPath.endsWith("/sync/changes") ->
                    if (query == "schema=1&afterVersion=5")
                        200 to SyncFixture.diff(6, tables = listOf(movie(3, "Dish")))
                    else 200 to SyncFixture.diff(7)
                request.url.encodedPath.endsWith("/sync/version") ->
                    when (++rings) {
                        1 -> 200 to """{"changed":false,"ranges":${SyncFixture.ranges()}}"""
                        2 -> 200 to """{"changed":true,"ranges":${SyncFixture.ranges()}}"""
                        else -> error(401, "unauthorized")
                    }
                else -> null
            }
        }

        engine().follow()

        assertEquals(listOf("schema=1&afterVersion=5", "schema=1&afterVersion=6"), queries)
        assertEquals(
            listOf("afterVersion=6", "afterVersion=6", "afterVersion=7"),
            queries("GET /sync/version"),
        )
        assertEquals("a device the server no longer knows is signed out", 1, signOuts.get())
    }

    @Test
    fun theSyncWireCarriesOnlyTheNamesOfTheSpecItWasBuiltAgainst() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna"))
        var rings = 0
        server.respond = { request ->
            val query = query(request.url.query)
            when {
                request.url.encodedPath.endsWith("/sync/changes") ->
                    if (query == "schema=1&afterVersion=5") 200 to SyncFixture.diff(5, "p2")
                    else 200 to SyncFixture.diff(6)
                request.url.encodedPath.endsWith("/sync/version") ->
                    if (++rings == 1)
                        200 to """{"changed":false,"ranges":${SyncFixture.ranges()}}"""
                    else error(401, "unauthorized")
                else -> null
            }
        }

        engine().follow()

        fun keys(raw: String) = raw.split("&").map { it.substringBefore("=") }
        assertEquals(
            "getSyncChanges sends afterVersion and after, never since or cursor beside them",
            listOf(listOf("schema", "afterVersion"), listOf("schema", "afterVersion", "after")),
            queries.map(::keys),
        )
        assertEquals(
            "waitSyncVersion sends afterVersion, never after beside it",
            listOf(listOf("afterVersion"), listOf("afterVersion")),
            queries("GET /sync/version").map(::keys),
        )
    }

    @Test
    fun anUnauthorizedPullSignsOutAndStops() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna"))
        changes { error(401, "unauthorized") }

        engine().follow(sleep = { fail("no retry") })

        assertEquals(1, signOuts.get())
        assertEquals(1, queries.size)
    }

    @Test
    fun everyFailureButA401BacksOffUpToThirtySeconds() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna"))
        val failures =
            listOf(
                500 to "internal",
                404 to "not_found",
                400 to "bad_request",
                403 to "forbidden",
                409 to "conflict",
                429 to "too_many_requests",
                503 to "unavailable",
            )
        var asked = 0
        changes {
            failures.getOrNull(asked++)?.let { (status, code) -> error(status, code) }
                ?: (401 to "<html>401 Authorization Required</html>")
        }
        val slept = mutableListOf<Long>()

        engine().follow(sleep = { slept += it })

        assertEquals(listOf(1, 2, 4, 8, 16, 30, 30).map { it * 1_000L }, slept)
        assertEquals("a proxy's 401 stops without signing out", 0, signOuts.get())
    }

    @Test
    fun aWakeCutsTheBackoffShort() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna"))
        var asked = 0
        changes { if (++asked == 1) error(500, "internal") else 200 to SyncFixture.diff(6) }
        server.error("GET /sync/version", 401, "unauthorized")
        val sleeping = CompletableDeferred<Unit>()
        val done = CompletableDeferred<Unit>()
        val engine = engine(signOut = { done.complete(Unit) })

        val following =
            launch(Dispatchers.Default) {
                engine.follow(
                    sleep = {
                        sleeping.complete(Unit)
                        awaitCancellation()
                    },
                )
            }
        sleeping.await()
        engine.wake()

        withTimeout(5_000) { done.await() }
        following.join()
        assertEquals(listOf("schema=1&afterVersion=5", "schema=1&afterVersion=5"), queries)
    }

    @Test
    fun catchUpsAtOnceShareOnePass() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna"))
        changes { 200 to SyncFixture.diff(8) }
        server.before = { Thread.sleep(100) }
        val engine = engine()

        listOf(
                async(Dispatchers.Default) { engine.catchUp() },
                async(Dispatchers.Default) { engine.catchUp() },
            )
            .awaitAll()
        engine.catchUp()

        assertEquals(listOf("schema=1&afterVersion=5", "schema=1&afterVersion=8"), queries)
        assertEquals(2, flushes.get())
    }

    /**
     * A pass the session started on its own coroutine, joined by a pull: the pull's next catch-up
     * is a pass of its own, though the starter has not resumed yet.
     */
    @Test
    fun aCatchUpAskedOnceThePassItJoinedEndsRunsAnother() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna"))
        changes { 200 to SyncFixture.diff(8) }
        val engine = engine()
        val starter = launch { engine.catchUp() }
        yield()

        engine.catchUp()
        engine.catchUp()
        starter.join()

        assertEquals(listOf("schema=1&afterVersion=5", "schema=1&afterVersion=8"), queries)
    }

    @Test
    fun aPageMeetingUnsentActionsIsDroppedUntilAFlushEmptiesTheQueue() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna"))
        replica.seed { it.execute(ReplicaFixture.enqueue("a")) }
        changes { 200 to SyncFixture.diff(8, tables = listOf(movie(3, "Dish"))) }
        val replica = replica

        engine(
                flush = {
                    if (flushes.incrementAndGet() == 2)
                        replica.seed { it.execute("DELETE FROM queue.action") }
                },
            )
            .catchUp()

        assertEquals(2, flushes.get())
        assertEquals(
            "the dropped page is read again",
            listOf("schema=1&afterVersion=5", "schema=1&afterVersion=5"),
            queries,
        )
        assertEquals(listOf("1", "3"), rows("SELECT id FROM item ORDER BY id"))
        assertEquals(listOf("8 nil"), state())
    }

    @Test
    fun aQueuedErrorReportDropsNoPage() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna"))
        replica.seed { it.execute(ReplicaFixture.enqueueReport("r")) }
        changes { 200 to SyncFixture.diff(8, tables = listOf(movie(3, "Dish"))) }

        engine().catchUp()

        assertEquals("a report writes no row a page could overwrite", 1, flushes.get())
        assertEquals(listOf("1", "3"), rows("SELECT id FROM item ORDER BY id"))
    }

    @Test
    fun aLocalResetSnapshotsAgainAndKeepsWhatTheQueueHolds() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna"))
        replica.seed { it.execute(ReplicaFixture.keep("a")) }
        serve(version = 12, titles = listOf("Zed"))
        changes {
            if ("afterVersion=" in it) 200 to SyncFixture.diff(12)
            else 200 to SyncFixture.mode("snapshot")
        }
        val queues = mutableListOf<List<String>>()

        engine(flush = { queues += fixture.kept() }).reset()

        assertEquals("the queue outlives the reset", listOf(listOf("a")), queues)
        assertEquals(listOf("a"), fixture.kept())
        assertEquals(listOf("schema=1", "schema=1&afterVersion=12"), queries)
        assertEquals(listOf("Zed"), rows("SELECT parsed_title FROM item"))
        assertEquals(listOf("12 nil"), state())
    }

    @Test
    fun eachJsonScalarKindKeepsItsSqliteStorageClass() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna"))
        changes {
            200 to
                SyncFixture.diff(
                    version = 6,
                    tables =
                        listOf(
                            SyncFixture.Table(
                                "watch_state",
                                """["account_id","item_id","position_ms","watched","changed_at"]""",
                                """[[${id(1)},${id(1)},2.5,1,9007199254740993],[${id(1)},${id(2)},-3,0,5]]""",
                            ),
                            SyncFixture.Table(
                                "account_card",
                                """["id","name","kind","color"]""",
                                """[[${id(2)},"Robin","kid",null]]""",
                            ),
                        ),
                )
        }

        engine().catchUp()

        assertEquals(
            "a fraction is REAL, an integer INTEGER and exact",
            listOf("real 2.5 9007199254740993", "integer -3 5"),
            rows(
                "SELECT typeof(position_ms), position_ms, changed_at FROM watch_state ORDER BY item_id",
            ),
        )
        assertEquals(
            listOf("Robin null"),
            rows("SELECT name, typeof(color) FROM private_account_card"),
        )
    }

    @Test
    fun aBooleanOrNestedCellIsRefusedWhole() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna"))
        for (cell in listOf("true", "[1]", """{"a":1}""")) {
            changes {
                200 to
                    SyncFixture.diff(
                        8,
                        tables =
                            listOf(
                                SyncFixture.Table(
                                    "item",
                                    """["id","kind","parsed_title"]""",
                                    """[[${id(3)},"movie",$cell]]""",
                                ),
                            ),
                    )
            }

            try {
                engine().catchUp()
                fail("applied $cell")
            } catch (e: SyncEngine.Failure) {}

            assertEquals(cell, listOf("Antenna"), rows("SELECT parsed_title FROM item"))
        }
    }

    /** Every change the replica emits, in order, from now. */
    private fun CoroutineScope.heard(): Channel<Replica.Change> {
        val changes = Channel<Replica.Change>(Channel.UNLIMITED)
        launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
            replica.changes.collect { changes.send(it) }
        }
        return changes
    }

    private val watchColumns = """["account_id","item_id","position_ms","watched","changed_at"]"""

    private fun watchKey(profile: Int, item: Int) = listOf<Any>(uid(profile), uid(item))

    @Test
    fun aCommittedPageEmitsExactlyTheKeysItChangedIncludingDeletions() = runBlocking {
        adopt(
            version = 5,
            titles = listOf("Antenna"),
            rows =
                """
                INSERT INTO account_card VALUES (${sqlId(2)}, 'Robin', 'kid', 'teal');
                INSERT INTO watch_state VALUES (${sqlId(1)}, ${sqlId(1)}, 1, 0, 5),
                    (${sqlId(1)}, ${sqlId(2)}, 9, 0, 5);
                """,
        )
        val changes = heard()
        changes {
            200 to
                SyncFixture.diff(
                    6,
                    tables =
                        listOf(
                            SyncFixture.Table(
                                "watch_state",
                                watchColumns,
                                "[[${id(1)},${id(1)},7,0,6],[${id(1)},${id(2)},9,0,5]," +
                                    "[${id(1)},${id(3)},4,0,6]]",
                            ),
                        ),
                    tombstones = listOf("account_card" to "[[${id(2)}],[${id(3)}]]"),
                )
        }

        engine().catchUp()

        assertEquals(
            listOf(
                Replica.Change(
                    Replica.Group.Watched,
                    mapOf("watch_state" to setOf(watchKey(1, 1), watchKey(1, 3))),
                ),
                Replica.Change(
                    Replica.Group.Household,
                    mapOf("account_card" to setOf(listOf<Any>(uid(2)))),
                ),
            ),
            List(2) { withTimeout(5_000) { changes.receive() } },
        )
        assertTrue(changes.isEmpty)
        coroutineContext.cancelChildren()
    }

    @Test
    fun anIdenticalSyncedRowIsNotWrittenAndEmitsNothing() = runBlocking {
        adopt(
            version = 5,
            titles = listOf("Antenna"),
            rows = "INSERT INTO watch_state VALUES (${sqlId(1)}, ${sqlId(1)}, 1, 0, 5);",
        )
        val changes = heard()
        changes {
            200 to
                SyncFixture.diff(
                    6,
                    tables =
                        listOf(
                            SyncFixture.Table(
                                "watch_state",
                                watchColumns,
                                "[[${id(1)},${id(1)},1,0,5]]",
                            ),
                            movie(1, "Antenna"),
                        ),
                )
        }

        engine().catchUp()

        assertEquals(listOf("6 nil"), state())
        assertTrue(changes.isEmpty)
        coroutineContext.cancelChildren()
    }

    @Test
    fun aDeferredOrRolledBackPageEmitsNothing() = runBlocking {
        adopt(version = 5, titles = listOf("Antenna"))
        replica.seed { it.execute(ReplicaFixture.enqueue("a")) }
        val changes = heard()
        changes { 200 to SyncFixture.diff(8, tables = listOf(movie(3, "Dish"))) }
        val replica = replica
        var deferred: Boolean? = null

        engine(
                flush = {
                    if (flushes.incrementAndGet() == 2) {
                        deferred = changes.isEmpty
                        replica.seed { it.execute("DELETE FROM queue.action") }
                    }
                },
            )
            .catchUp()
        assertEquals("the page met unsent actions", true, deferred)
        assertEquals(Replica.Group.Library, withTimeout(5_000) { changes.receive() }.group)

        changes {
            200 to
                SyncFixture.diff(
                    9,
                    tables =
                        listOf(
                            movie(4, "Echo"),
                            SyncFixture.Table("item", """["id","kind"]""", "[[${id(5)}]]"),
                        ),
                )
        }
        try {
            engine().catchUp()
            fail("applied a short row")
        } catch (e: SyncEngine.Failure) {}
        assertTrue("a rolled-back page", changes.isEmpty)
        coroutineContext.cancelChildren()
    }
}
