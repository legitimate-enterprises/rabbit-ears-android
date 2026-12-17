package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.kit.AppModel.Phase
import java.io.IOException
import java.util.concurrent.CountDownLatch
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A launch opens on the Me kept from the last one and the replica, and the server's answers update
 * them in place once they come.
 */
class KeptLaunchTest {
    private val fixture = ReplicaFixture()
    private val server = FakeServer()
    private val store = MemoryCredentialStore()
    private val base = "https://192.168.1.20"

    /** Avery's Me, with Gary in the household too, as the server and the last launch know it. */
    private val me =
        Json.me(1, Json.account("\"1\"", "Avery"), Json.account("\"2\"", "Gary"))
            .replace(Json.account("1", "Helga"), Json.account("\"1\"", "Avery"))
            .replace("\"1\"", "\"${uid(1)}\"")
            .replace("\"2\"", "\"${uid(2)}\"")
            .replace("\"activeProfileId\":1", "\"activeProfileId\":\"${uid(1)}\"")

    @After fun tearDown() = runBlocking { fixture.remove() }

    /**
     * The next launch's model over the kept replica and Me, its server holding every answer until
     * [gate] opens.
     */
    private suspend fun relaunch(
        remembering: Boolean = true,
        gate: CountDownLatch = CountDownLatch(0),
    ): AppModel {
        fixture
            .v1 { db ->
                db.account(1, "Avery")
                db.account(2, "Gary")
                db.item(20, "movie", "Dune")
            }
            .close()
        fixture.keepMe(me, base)
        store.server = base
        store.token = "t1"
        store.setProfileMemory("$base/${uid(1)}", ProfileMemory(remember = remembering))
        server.on("GET /me", body = me)
        server.on("POST /me/lock", 204)
        server.on("POST /profiles/${uid(1)}/unlock", 204)
        server.error("GET /sync/changes", 500, "internal")
        server.before = { gate.await() }
        return AppModel(store, "Pixel 9", server.http, replicaDirectory = fixture.directory)
    }

    private val posts
        get() =
            synchronized(server.calls) {
                server.calls
                    .filter { it.route.startsWith("POST ") }
                    .map { it.route.removePrefix("POST ") }
            }

    private fun catalog(app: AppModel): CatalogModel {
        val session = app.sync!!
        return CatalogModel(app.api!!, session.replica, session.queue, uid(1))
    }

    private suspend fun soon(done: () -> Boolean) {
        repeat(400) {
            if (done()) return
            delay(5)
        }
    }

    @Test
    fun aLaunchBrowsesTheKeptLibraryBeforeTheServerAnswers() = runBlocking {
        val gate = CountDownLatch(1)
        try {
            val next = relaunch(gate = gate)
            val launch = launch(Dispatchers.Default) { next.restore() }
            soon { next.phase == Phase.Browsing }
            assertEquals("before the server answered Me", Phase.Browsing, next.phase)
            assertEquals(uid(1), next.activeProfile?.id)
            val catalog = catalog(next)
            val started = TimeSource.Monotonic.markNow()
            catalog.load()
            assertTrue(started.elapsedNow() < 1.seconds)
            assertEquals("Dune", catalog.catalog.item(uid(20))?.parsedTitle)
            gate.countDown()
            launch.join()
            assertEquals(Phase.Browsing, next.phase)
            assertEquals("the server still had Avery active", emptyList<String>(), posts)
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun aLaunchShowsWhoIsWatchingBeforeTheServerAnswersAndUnlocksOnlyAfterTheLock() = runBlocking {
        val gate = CountDownLatch(1)
        try {
            val next = relaunch(remembering = false, gate = gate)
            val launch = launch(Dispatchers.Default) { next.restore() }
            soon { next.phase == Phase.ChoosingProfile }
            assertEquals(
                "before the server answered Me or the lock",
                Phase.ChoosingProfile,
                next.phase,
            )
            assertEquals(listOf(uid(1), uid(2)), next.profiles.map { it.id })
            val pick =
                async(Dispatchers.Default) { next.choose(next.profiles.first { it.id == uid(1) }) }
            delay(50)
            gate.countDown()
            pick.await()
            launch.join()
            assertEquals(Phase.Browsing, next.phase)
            assertFalse(next.locked)
            assertEquals(listOf("/me/lock", "/profiles/${uid(1)}/unlock"), posts)
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun withTheServerUnreachableALaunchKeepsBrowsingTheKeptLibrary() = runBlocking {
        val next = relaunch()
        server.before = { throw IOException("connection refused") }
        next.restore()
        assertEquals(Phase.Browsing, next.phase)
        assertTrue(next.offline)
        val catalog = catalog(next)
        catalog.load()
        assertEquals("Dune", catalog.catalog.item(uid(20))?.parsedTitle)
    }

    @Test
    fun theServersMeReplacesTheKeptOneInPlace() = runBlocking {
        val next = relaunch()
        server.on("GET /me", body = me.replace("\"Avery\"", "\"Ava\""))
        next.restore()
        assertEquals(Phase.Browsing, next.phase)
        assertEquals("Ava", next.activeProfile?.name)
        assertFalse(next.offline)
    }

    @Test
    fun aServerAnsweringAsAnotherProfileTakesTheLaunchAsItWouldHaveGone() = runBlocking {
        val next = relaunch()
        server.on("GET /me", body = me.dropLast(1) + ""","locked":true}""")
        next.restore()
        assertEquals(Phase.Browsing, next.phase)
        assertEquals(uid(1), next.activeProfile?.id)
        assertFalse(next.locked)
        assertEquals(listOf("/profiles/${uid(1)}/unlock"), posts)
    }

    @Test
    fun aRevokedTokenFoundAfterTheKeptLaunchSignsOut() = runBlocking {
        val next = relaunch()
        server.error("GET /me", 401, "unauthorized")
        next.restore()
        assertEquals(Phase.SignedOut, next.phase)
        assertNull(store.token)
        assertNull(next.me)
        assertNull("nor the kept Me", Replica(fixture.directory).kept(AppModel.keptMe(base)))
    }

    /**
     * The sync writer holds the queue's lock as the household is read again; the caller's thread
     * goes on to let it go, and the next launch out of reach opens on what was read.
     */
    @Test
    fun theHouseholdReadAgainIsKeptOffTheCallersThread() = runBlocking {
        val app = relaunch()
        app.restore()
        server.on("GET /me", body = me.replace("\"Avery\"", "\"Ava\""))
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val writer =
            launch(Dispatchers.IO) {
                app.sync!!.replica.write {
                    held.countDown()
                    release.await()
                    Replica.Written(Unit, Replica.Changed.NONE)
                }
            }
        held.await()
        // Runs on this thread, which a keep made here would hold until it gives up.
        val releasing = launch {
            delay(300)
            release.countDown()
        }

        app.reload()
        releasing.join()
        writer.join()

        server.before = { throw IOException("connection refused") }
        val next = AppModel(store, "Pixel 9", server.http, replicaDirectory = fixture.directory)
        next.restore()
        assertTrue(next.offline)
        assertEquals("Ava", next.activeProfile?.name)
    }

    /** A sign-out whose screen goes while a Me is still being kept ends the session regardless. */
    @Test
    fun aSignOutCancelledWhileAMeIsKeptStillEndsTheSession() = runBlocking {
        val app = relaunch()
        app.restore()
        val replica = app.sync!!.replica
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val writer =
            launch(Dispatchers.IO) {
                replica.write {
                    held.countDown()
                    release.await()
                    Replica.Written(Unit, Replica.Changed.NONE)
                }
            }
        held.await()
        app.reload()
        val signingOut = launch { app.signOut() }
        yield()
        signingOut.cancel()
        release.countDown()
        writer.join()
        signingOut.join()

        val before = app.live.household
        replica.write {
            it.execute("INSERT INTO account(id, kind, name) VALUES (${sqlId(9)}, 'kid', 'Sam')")
            Replica.Written(Unit, Replica.Changed.Rows(mapOf("account" to setOf(listOf(uid(9))))))
        }
        delay(500)
        assertEquals("the ended session no longer follows its replica", before, app.live.household)
    }

    @Test
    fun lockingAndUnlockingLeaveTheKeptAnswersStanding() = runBlocking {
        val next = relaunch(remembering = false)
        next.restore()
        next.choose(next.profiles.first { it.id == uid(1) })
        val slow = CountDownLatch(1)
        try {
            server.before = { slow.await() }
            val catalog = catalog(next)
            val started = TimeSource.Monotonic.markNow()
            catalog.load()
            assertTrue("answered from what is kept", started.elapsedNow() < 1.seconds)
            assertEquals("Dune", catalog.catalog.item(uid(20))?.parsedTitle)
        } finally {
            slow.countDown()
        }
    }
}
