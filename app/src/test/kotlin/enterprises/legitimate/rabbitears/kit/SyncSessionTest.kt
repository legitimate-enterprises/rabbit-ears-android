package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.SyncActionBatch
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * An app model over a replica directory of its own, whose server serves a v1 snapshot at version 1
 * and then has no changes.
 */
class SyncSessionTest {
    private val fixture = ReplicaFixture()
    private val server = FakeServer()
    private val store = MemoryCredentialStore()
    private val app = AppModel(store, "Pixel 9", server.http, replicaDirectory = fixture.directory)

    /** Answers each batch sent to /sync/actions. */
    @Volatile
    private var replay: (SyncActionBatch) -> Pair<Int, String> = { ActionQueueCase.answer(it) }

    @Before
    fun setUp() {
        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":${Json.me()}}""")
        server.on("POST /me/lock", 204)
        server.on("POST /auth/sign-out", 204)
        server.on("GET /me", body = Json.me())
        server.respond = { request ->
            when {
                request.url.encodedPath.endsWith("/sync/changes") ->
                    if ("afterVersion=" in request.url.query.orEmpty()) 200 to SyncFixture.diff(1)
                    else 200 to SyncFixture.mode("snapshot")
                request.url.encodedPath.endsWith("/sync/actions") ->
                    replay(
                        ActionQueueCase.decode(
                            Buffer().also { request.body!!.writeTo(it) }.readUtf8(),
                        ),
                    )
                else -> null
            }
        }
        val snapshot = fixture.v1File()
        server.file = { if (it.url.encodedPath.endsWith("/sync/snapshot")) snapshot else null }
    }

    @After
    fun tearDown() = runBlocking {
        ClientErrors.shared = null
        fixture.remove()
    }

    private suspend fun until(condition: suspend () -> Boolean) {
        repeat(300) {
            if (condition()) return
            delay(10)
        }
    }

    /** Signed in, with the first snapshot adopted. */
    private suspend fun synced(): SyncSession {
        app.signIn("192.168.1.20", "a@example.com", "x")
        val sync = app.sync!!
        // Joins the catch-up the sign-in started, which ends with the snapshot in.
        sync.engine.catchUp()
        assertFalse("snapshot adopted", sync.replica.isEmpty)
        return sync
    }

    @Test
    fun aSignInOpensTheReplicaAndTakesASnapshotBeforeAnyViewFollows() = runBlocking {
        synced()
        assertEquals(listOf("schema=1"), server.called("GET /sync/snapshot").map { it.query })
        assertTrue(server.called("GET /sync/version").isEmpty())
    }

    @Test
    fun eachCommitToTheReplicaMovesItsGroupsCountOrTellsItsWatchChanges() = runBlocking {
        val sync = synced()
        val live = app.live
        until { live.library > 0 && live.favorites > 0 }
        // As choosing a profile sets it.
        val me = uid(1)
        live.profile = me
        val watches = mutableListOf<Set<String>?>()
        val hearing =
            launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
                live.watchChanges.collect { watches += it }
            }
        fun counts() =
            listOf(
                live.library,
                watches.size,
                live.playlists,
                live.stations,
                live.household,
                live.favorites,
            )
        val before = counts()
        assertEquals(
            "a new replica changes every counted group",
            emptyList<Int>(),
            before.filterIndexed { i, count -> i != 1 && count == 0 },
        )

        suspend fun commit(sql: String, table: String, vararg keys: List<Any>) =
            sync.replica.write {
                it.execute(sql)
                Replica.Written(Unit, Replica.Changed.Rows(mapOf(table to keys.toSet())))
            }
        commit(
            "INSERT INTO watch_state(account_id, item_id, position_ms, watched, play_count, changed_at) " +
                "VALUES (${sqlId(2)}, ${sqlId(21)}, 5, 0, 0, 0)",
            "watch_state",
            listOf(uid(2), uid(21)),
        )
        commit(
            "INSERT INTO watch_state(account_id, item_id, position_ms, watched, play_count, changed_at) " +
                "VALUES (${sqlId(1)}, ${sqlId(20)}, 5, 0, 0, 0)",
            "watch_state",
            listOf(me, uid(20)),
            listOf(uid(2), uid(20)),
        )
        until { watches.size > before[1] }
        assertEquals("only the active profile's rows are heard", listOf(setOf(uid(20))), watches)
        commit(
            "INSERT INTO playlist(id, account_id, name) VALUES (${sqlId(1)}, ${sqlId(1)}, 'Road')",
            "playlist",
            listOf(uid(1)),
        )
        until { live.playlists > before[2] }
        commit(
            "INSERT INTO account(id, kind, name) VALUES (${sqlId(9)}, 'kid', 'Sam')",
            "account",
            listOf(uid(9)),
        )
        until { live.household > before[4] }
        commit(
            "INSERT INTO favorite VALUES (${sqlId(1)}, ${sqlId(20)}, 0)",
            "favorite",
            listOf(uid(1), uid(20)),
        )
        until { live.favorites > before[5] }

        assertEquals(
            listOf(
                before[0],
                before[1] + 1,
                before[2] + 1,
                before[3],
                before[4] + 1,
                before[5] + 1,
            ),
            counts(),
        )
        hearing.cancel()
    }

    @Test
    fun aSignOutSendsWhatIsQueuedThenDeletesTheReplicaAndTheQueue() = runBlocking {
        val sync = synced()
        sync.replica.seed { it.execute(ReplicaFixture.enqueue("a")) }

        app.signOut()

        assertEquals(AppModel.Phase.SignedOut, app.phase)
        assertEquals(
            listOf("POST /sync/actions", "POST /auth/sign-out"),
            server.calls
                .map { it.route }
                .filter { it == "POST /sync/actions" || it == "POST /auth/sign-out" },
        )
        assertFalse(fixture.directory.exists())
        assertNull(app.sync)
    }

    @Test
    fun aSignOutDuringTheFirstSnapshotLeavesNoReplicaBehind() = runBlocking {
        val downloading = CompletableDeferred<Unit>()
        server.before = {
            if (it == "GET /sync/snapshot") {
                downloading.complete(Unit)
                Thread.sleep(500)
            }
        }
        app.signIn("192.168.1.20", "a@example.com", "x")
        downloading.await()

        app.signOut()
        delay(1_000)

        assertFalse(fixture.directory.exists())
    }

    @Test
    fun aSignOutWaitsOutAQueueTheServerDoesNotAnswerForThreeSecondsAtMost() = runBlocking {
        val sync = synced()
        sync.replica.seed { it.execute(ReplicaFixture.enqueue("a")) }
        server.before = { if (it == "POST /sync/actions") Thread.sleep(10_000) }

        val started = System.nanoTime()
        app.signOut()
        val waited = (System.nanoTime() - started) / 1_000_000

        assertTrue("$waited ms", waited in SyncSession.LAST_FLUSH..SyncSession.LAST_FLUSH + 2_000)
        assertFalse(fixture.directory.exists())
    }

    @Test
    fun anEndWaitsForTheQueuesRequestInFlight() = runBlocking {
        val sync = synced()
        sync.replica.seed { it.execute(ReplicaFixture.enqueue("a")) }
        val sending = CompletableDeferred<Unit>()
        val answered = AtomicBoolean(false)
        server.before = {
            if (it == "POST /sync/actions") {
                sending.complete(Unit)
                Thread.sleep(500)
                answered.set(true)
            }
        }
        launch(Dispatchers.Default) { runCatching { sync.queue.flush() } }
        sending.await()

        sync.end(wipe = false)

        assertTrue("the request in flight ended first", answered.get())
    }

    @Test
    fun aSignInDuringASignOutWaitsForItsWipe() = runBlocking {
        val sync = synced()
        sync.replica.seed { it.execute(ReplicaFixture.enqueue("a")) }
        val sending = CompletableDeferred<Unit>()
        server.before = {
            if (it == "POST /sync/actions") {
                sending.complete(Unit)
                Thread.sleep(1_000)
            }
        }
        val signingOut = launch(Dispatchers.Default) { app.signOut() }
        sending.await()

        app.signIn("192.168.1.20", "a@example.com", "x")
        signingOut.join()

        val next = app.sync!!
        next.engine.catchUp()
        assertFalse("the next session's snapshot stays", next.replica.isEmpty)
        assertTrue(fixture.directory.exists())
    }

    @Test
    fun aDoorbellAnsweredAfterASignOutLeavesTheNextSessionSignedIn() = runBlocking {
        val sync = synced()
        server.error("GET /sync/version", 401, "unauthorized")
        val ringing = CompletableDeferred<Unit>()
        val answer = CountDownLatch(1)
        server.before = {
            if (it == "GET /sync/version") {
                ringing.complete(Unit)
                answer.await()
            }
        }
        sync.follow()
        ringing.await()
        app.signOut()
        app.signIn("192.168.1.20", "a@example.com", "x")

        answer.countDown()
        delay(500)

        assertTrue(app.phase != AppModel.Phase.SignedOut)
        assertTrue(fixture.directory.exists())
    }

    @Test
    fun aFlushTheServerAnswersUnauthorizedSignsTheDeviceOut() = runBlocking {
        val sync = synced()
        sync.replica.seed { it.execute(ReplicaFixture.enqueue("a")) }
        replay = { 401 to """{"code":"unauthorized","message":"Signed out."}""" }

        sync.follow()

        until { app.phase == AppModel.Phase.SignedOut }
        assertEquals(AppModel.Phase.SignedOut, app.phase)
        assertNull(app.sync)
    }

    @Test
    fun anActionRefusedAsAClientBugIsReportedAndOthersAreNot() = runBlocking {
        val sync = synced()
        val scope = CoroutineScope(Job())
        val file = File(fixture.downloads.apply { mkdirs() }, "errors.json")
        val errors = ClientErrors(file, "1", "16", { true }, scope)
        ClientErrors.shared = errors
        replay = {
            ActionQueueCase.answer(
                it,
                rejecting = mapOf("putWatchState" to "not_replayable", "recordPlay" to "forbidden"),
            )
        }
        sync.replica.seed { db ->
            db.execute(ReplicaFixture.enqueue("a"))
            db.execute(ReplicaFixture.enqueue("b").replace("'putWatchState'", "'recordPlay'"))
        }

        sync.queue.flush()

        assertEquals(
            "forbidden is no client bug",
            listOf("sync.replay putWatchState was rejected as not_replayable"),
            errors.entries
                .filter { it.context == "sync.replay" }
                .map { "${it.context} ${it.message}" },
        )
        until { app.live.notice != null }
        assertEquals(
            "the person is told as before",
            true,
            app.live.notice?.startsWith("Couldn’t save"),
        )
        scope.cancel()
    }

    @Test
    fun aRefusedActionIsNamedInPlainWords() = runBlocking {
        val sync = synced()
        replay = { ActionQueueCase.answer(it, rejecting = mapOf("putWatchState" to "forbidden")) }
        sync.replica.seed { it.execute(ReplicaFixture.enqueue("a")) }

        sync.queue.flush()

        until { app.live.notice != null }
        assertEquals("Couldn’t save watch progress.", app.live.notice)
        assertEquals("Couldn’t save a playlist share.", SyncSession.rejected("createPlaylistShare"))
        assertEquals("Couldn’t save a favorite.", SyncSession.rejected("putFavorite"))
        assertEquals("Couldn’t save a favorite.", SyncSession.rejected("deleteFavorite"))
        assertEquals("Couldn’t save a change.", SyncSession.rejected("lockDevice"))
    }

    @Test
    fun aLaunchOpensWhatIsKeptAndASignInStartsFromNothing() = runBlocking {
        fixture.v1().apply { seed { it.execute(ReplicaFixture.keep("a")) } }.close()
        server.respond = { null }
        server.error("GET /sync/changes", 500, "internal")
        store.server = "https://192.168.1.20"
        store.token = "t1"

        app.restore()

        assertEquals("kept across launches", false, app.sync?.replica?.isEmpty)
        until { fixture.kept().size == 2 }
        assertEquals(listOf("a", "me https://192.168.1.20"), fixture.kept())

        app.signIn("192.168.1.20", "a@example.com", "x")
        until { fixture.kept().isNotEmpty() }
        assertEquals(
            "another server or household's queue is not kept",
            listOf("me https://192.168.1.20"),
            fixture.kept(),
        )
    }

    @Test
    fun aLaunchOverAnOutdatedReplicaDropsItAndKeepsTheQueue() = runBlocking {
        fixture
            .v1 { it.execute("DROP VIEW profile_art") }
            .apply { seed { it.execute(ReplicaFixture.keep("a")) } }
            .close()
        server.respond = { null }
        server.error("GET /sync/changes", 500, "internal")
        store.server = "https://192.168.1.20"
        store.token = "t1"

        app.restore()

        assertEquals(true, app.sync?.replica?.isEmpty)
        until { fixture.kept().size == 2 }
        assertEquals(listOf("a", "me https://192.168.1.20"), fixture.kept())
    }

    @Test
    fun movingHouseholdTakesANewSnapshot() = runBlocking {
        val households = """"households":[{"id":"1","name":"Jo"},{"id":"7","name":"Mark"}]"""
        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":${Json.me()},$households}""")
        server.on("PUT /me/household", 204)
        val sync = synced()

        app.chooseHousehold(app.households.last())

        until { server.called("GET /sync/snapshot").size == 2 }
        assertEquals("the new household's replica", 2, server.called("GET /sync/snapshot").size)
        assertFalse(sync.replica.isEmpty)
    }

    @Test
    fun aMoveWaitsForWhatIsQueuedToReachTheServerAndGoesOnceItHas() = runBlocking {
        val households = """"households":[{"id":"1","name":"Jo"},{"id":"7","name":"Mark"}]"""
        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":${Json.me()},$households}""")
        server.on("PUT /me/household", 204)
        val sync = synced()
        sync.replica.seed { it.execute(ReplicaFixture.enqueue("a")) }
        replay = { 503 to """{"code":"unavailable","message":"Down."}""" }

        val refused = runCatching { app.chooseHousehold(app.households.last()) }.exceptionOrNull()

        assertEquals(
            "Changes made here haven’t reached the server yet. Try again once it’s back.",
            refused?.message,
        )
        assertTrue("it stays put", server.called("PUT /me/household").isEmpty())
        assertEquals(AppModel.Phase.ChoosingHousehold, app.phase)

        replay = { ActionQueueCase.answer(it) }
        app.chooseHousehold(app.households.last())

        assertEquals(1, server.called("PUT /me/household").size)
        assertTrue(sync.replica.read { db -> db.rows("SELECT 1 FROM queue.action") {} }.isEmpty())
    }

    @Test
    fun aServerThatNoLongerSyncsWithThisBuildIsToldOnce() = runBlocking {
        server.respond = {
            if (it.url.encodedPath.endsWith("/sync/changes")) 200 to SyncFixture.mode("unsupported")
            else null
        }

        app.signIn("192.168.1.20", "a@example.com", "x")
        val sync = app.sync!!
        until { app.live.notice != null }

        assertEquals("Update Rabbit Ears to keep this device in sync.", app.live.notice)
        assertTrue(sync.engine.unsupported)
    }

    /** From now on the server's ranges are [ranges], and it refuses every action replayed. */
    private fun excluding(ranges: String) {
        replay = {
            ActionQueueCase.answer(it, rejecting = mapOf("putWatchState" to "unsupported_version"))
        }
        val respond = server.respond
        server.respond = { request ->
            if (request.url.encodedPath.endsWith("/sync/changes"))
                200 to SyncFixture.diff(2, ranges = ranges)
            else respond(request)
        }
    }

    @Test
    fun aServerThatNoLongerSyncsWithThisBuildIsToldThoughAChangeIsQueued() = runBlocking {
        val sync = synced()
        sync.replica.seed { it.execute(ReplicaFixture.enqueue("a")) }
        excluding(SyncFixture.ranges("99.0.0", "100.0.0"))

        sync.follow()
        until { app.live.notice != null }
        sync.unfollow()

        assertEquals("Update Rabbit Ears to keep this device in sync.", app.live.notice)
        assertTrue(sync.engine.unsupported)
    }

    @Test
    fun aServerOlderThanThisBuildIsToldToBeUpdated() = runBlocking {
        val sync = synced()
        sync.replica.seed { it.execute(ReplicaFixture.enqueue("a")) }
        excluding(SyncFixture.ranges("0.21.0", "0.52.0"))

        sync.follow()
        until { app.live.notice != null }
        sync.unfollow()

        assertEquals("Update the Rabbit Ears server to keep this device in sync.", app.live.notice)
    }

    @Test
    fun aQueueLostToDamageIsToldAtOpen() = runBlocking {
        fixture.closedWithAKeptValue()
        ReplicaFixture.breakHeader(fixture.queue)
        store.server = "https://192.168.1.20"
        store.token = "t1"

        app.restore()

        assertEquals("Some changes made offline were lost.", app.live.notice)
    }

    @Test
    fun everyViewFollowingSharesOneSyncLoop() = runBlocking {
        val sync = synced()
        server.before = { if (it == "GET /sync/version") Thread.sleep(1_000) }
        server.on(
            "GET /sync/version",
            body = """{"changed":false,"ranges":${SyncFixture.ranges()}}""",
        )

        sync.follow()
        sync.follow()
        until { server.called("GET /sync/version").isNotEmpty() }
        delay(100)

        assertEquals(listOf("afterVersion=1"), server.called("GET /sync/version").map { it.query })
        sync.unfollow()
        sync.unfollow()
    }

    /**
     * Views come and go on threads of their own while each loop they start is refused and ends on
     * its own thread; then one view follows a loop that keeps going, and stops it.
     */
    @Test
    fun loopsEndingAsViewsComeAndGoLeaveOneLoopTheLastViewStops() = runBlocking {
        val sync = synced()
        server.respond = { null }
        server.on("GET /sync/changes", 401, "<html>401 Authorization Required</html>")
        (1..8)
            .map {
                launch(Dispatchers.Default) {
                    repeat(500) {
                        sync.follow()
                        sync.unfollow()
                    }
                }
            }
            .joinAll()
        // A pass outlives the loops that joined it; this waits out the last of them.
        runCatching { sync.engine.catchUp() }
        server.on("GET /sync/changes", body = SyncFixture.diff(1))
        server.before = { if (it == "GET /sync/version") Thread.sleep(20) }
        server.on(
            "GET /sync/version",
            body = """{"changed":false,"ranges":${SyncFixture.ranges()}}""",
        )
        fun rings() = server.called("GET /sync/version").size

        sync.follow()
        until { rings() > 0 }
        sync.unfollow()
        delay(200)
        val after = rings()
        delay(300)

        assertTrue("a loop follows the view", after > 0)
        assertEquals("no loop outlives the last view", after, rings())
    }

    @Test
    fun aDoorbellTheServerAnswersUnauthorizedSignsTheDeviceOut() = runBlocking {
        val sync = synced()
        server.error("GET /sync/version", 401, "unauthorized")

        sync.follow()

        until { app.phase == AppModel.Phase.SignedOut }
        assertEquals(AppModel.Phase.SignedOut, app.phase)
        assertNull(app.sync)
        until { !fixture.directory.exists() }
        assertFalse(fixture.directory.exists())
    }
}
