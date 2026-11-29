package enterprises.legitimate.rabbitears.kit

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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

    @Before
    fun setUp() {
        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":${Json.me()}}""")
        server.on("POST /me/lock", 204)
        server.on("POST /auth/sign-out", 204)
        server.on("GET /me", body = Json.me())
        server.respond = { request ->
            when {
                request.url.encodedPath.endsWith("/sync/changes") ->
                    if ("since=" in request.url.query.orEmpty()) 200 to SyncFixture.diff(1)
                    else 200 to SyncFixture.mode("snapshot")
                else -> null
            }
        }
        val snapshot = fixture.v1File()
        server.file = { if (it.url.encodedPath.endsWith("/sync/snapshot")) snapshot else null }
    }

    @After fun tearDown() = runBlocking { fixture.remove() }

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
    fun eachCommitToTheReplicaMovesItsGroupsCount() = runBlocking {
        val sync = synced()
        val live = app.live
        until { live.library > 0 && live.favorites > 0 }
        fun counts() =
            listOf(
                live.library,
                live.watched,
                live.playlists,
                live.stations,
                live.household,
                live.favorites,
            )
        val before = counts()
        assertEquals(
            "a new replica changes every group",
            emptyList<Int>(),
            before.filter { it == 0 },
        )

        sync.replica.write {
            it.execute(
                "INSERT INTO watch_state(account_id, item_id, position_ms, watched, play_count, changed_at) " +
                    "VALUES (${sqlId(1)}, ${sqlId(20)}, 5, 0, 0, 0)",
            )
        }
        until { live.watched > before[1] }
        sync.replica.write {
            it.execute(
                "INSERT INTO playlist(id, account_id, name) VALUES (${sqlId(1)}, ${sqlId(1)}, 'Road')",
            )
        }
        until { live.playlists > before[2] }
        sync.replica.write {
            it.execute("INSERT INTO account(id, kind, name) VALUES (${sqlId(9)}, 'kid', 'Sam')")
        }
        until { live.household > before[4] }
        sync.replica.write {
            it.execute("INSERT INTO favorite VALUES (${sqlId(1)}, ${sqlId(20)}, 0)")
        }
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
    }

    @Test
    fun aSignOutDeletesTheReplicaAndTheQueue() = runBlocking {
        val sync = synced()
        sync.replica.write { it.execute(ReplicaFixture.keep("a")) }

        app.signOut()

        assertEquals(AppModel.Phase.SignedOut, app.phase)
        assertFalse(fixture.directory.exists())
        assertNull(app.sync)
        assertEquals(1, server.called("POST /auth/sign-out").size)
    }

    @Test
    fun aLaunchOpensWhatIsKeptAndASignInStartsFromNothing() = runBlocking {
        fixture.v1().apply { write { it.execute(ReplicaFixture.keep("a")) } }.close()
        server.respond = { null }
        server.error("GET /sync/changes", 500, "internal")
        store.server = "https://192.168.1.20"
        store.token = "t1"

        app.restore()

        assertEquals("kept across launches", false, app.sync?.replica?.isEmpty)
        assertEquals(listOf("a"), fixture.kept())

        app.signIn("192.168.1.20", "a@example.com", "x")
        assertEquals(
            "another server or household's queue is not kept",
            emptyList<String>(),
            fixture.kept(),
        )
    }

    @Test
    fun aLaunchOverAnOutdatedReplicaDropsItAndKeepsTheQueue() = runBlocking {
        fixture
            .v1 { it.execute("DROP VIEW profile_art") }
            .apply { write { it.execute(ReplicaFixture.keep("a")) } }
            .close()
        server.respond = { null }
        server.error("GET /sync/changes", 500, "internal")
        store.server = "https://192.168.1.20"
        store.token = "t1"

        app.restore()

        assertEquals(true, app.sync?.replica?.isEmpty)
        assertEquals(listOf("a"), fixture.kept())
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

        assertEquals(listOf("after=1"), server.called("GET /sync/version").map { it.query })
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
        server.error("GET /sync/changes", 403, "forbidden")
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
