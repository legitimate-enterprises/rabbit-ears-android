package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.DownloadTitle
import enterprises.legitimate.rabbitears.api.models.Playlist
import enterprises.legitimate.rabbitears.kit.AppModel.Phase
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Avery, an adult, and Sam, a kid, over a replica on disk: which profile this device may switch to
 * without a server, and what the server is told once it is back.
 */
class ProfileSwitchTest {
    private val fixture = ReplicaFixture()
    private val server = FakeServer()
    private val store = MemoryCredentialStore()
    private val downloads = DownloadStore(Files.createTempDirectory("downloads").toFile())

    @After
    fun tearDown() = runBlocking {
        fixture.remove()
        downloads.wipe()
    }

    /** The household as the server last answered it: neither profile has a PIN. */
    private fun me(active: Int = 1) =
        Json.me(1, Json.account("\"1\"", "Avery"), Json.account("\"3\"", "Sam", kind = "kid"))
            .replace("\"1\"", "\"${uid(1)}\"")
            .replace("\"3\"", "\"${uid(3)}\"")
            .replace("\"activeProfileId\":1", "\"activeProfileId\":\"${uid(active)}\"")

    /** Avery's app restored offline over a replica of [rows], switched to Who's watching. */
    private suspend fun whoIsWatchingOffline(rows: (SQLiteConnection) -> Unit): AppModel {
        fixture
            .v1 { db ->
                db.account(1, "Avery")
                db.item(20, "movie", "Dune", rating = "PG")
                rows(db)
            }
            .close()
        fixture.keepMe(me())
        store.server = "https://192.168.1.20"
        store.token = "t1"
        server.before = { throw IOException("connection refused") }
        val app =
            AppModel(store, "Pixel 9", server.http, downloads, replicaDirectory = fixture.directory)
        app.restore()
        assertEquals(Phase.Browsing, app.phase)
        assertTrue(app.offline)
        app.switchProfile()
        return app
    }

    private fun AppModel.sam() = profiles.single { it.id == uid(3) }

    private fun SQLiteConnection.pin(profile: Int, has: Boolean) =
        execute("UPDATE account SET has_pin = ? WHERE id = ?", has, idBytes(profile))

    /** The server back, with [active] its active profile, accepting every replayed action. */
    private fun serverBack(active: Int = 1) {
        server.on("GET /me", body = me(active))
        server.on("POST /profiles/${uid(3)}/unlock", 204)
        server.on("POST /me/lock", 204)
        server.respond = { request ->
            when {
                request.url.encodedPath.endsWith("/sync/actions") ->
                    ActionQueueCase.answer(
                        ActionQueueCase.decode(
                            Buffer().also { request.body!!.writeTo(it) }.readUtf8(),
                        ),
                    )
                request.url.encodedPath.endsWith("/sync/changes") -> 200 to SyncFixture.diff(1)
                else -> null
            }
        }
        server.before = {}
    }

    private fun routes(vararg kept: String) =
        synchronized(server.calls) { server.calls.map { it.route }.filter { it in kept } }

    @Test
    fun offlineAProfileTheReplicaLaterGaveAPinIsRefusedThoughTheKeptHouseholdHasNone() =
        runBlocking {
            val app = whoIsWatchingOffline { db ->
                db.account(3, "Sam", kind = "kid")
                db.pin(3, true)
            }
            assertFalse(app.sam().hasPin)

            val refused = runCatching { app.choose(app.sam()) }.exceptionOrNull()

            assertEquals(AppError.PinNeedsServer, refused)
            assertEquals(Phase.ChoosingProfile, app.phase)
        }

    @Test
    fun offlineAProfileTheReplicaLacksIsTakenToHaveAPin() = runBlocking {
        val app = whoIsWatchingOffline {}

        val refused = runCatching { app.choose(app.sam()) }.exceptionOrNull()

        assertEquals(AppError.PinNeedsServer, refused)
    }

    @Test
    fun offlineAProfileTheReplicaSaysHasNoPinIsSwitchedTo() = runBlocking {
        val app = whoIsWatchingOffline { db -> db.account(3, "Sam", kind = "kid") }

        app.choose(app.sam())

        assertEquals(Phase.Browsing, app.phase)
        assertEquals(uid(3), app.activeProfile?.id)
    }

    /** Fran's playlist, shared with Avery and downloaded for her; Sam may not see Fran. */
    @Test
    fun offlineASharedDownloadedPlaylistShowsAgainAfterSwitchingAwayAndBack() = runBlocking {
        val app = whoIsWatchingOffline { db ->
            db.account(3, "Sam", kind = "kid")
            db.friend(9, "Fran")
            db.visible(1, 3, 9)
            db.visible(3, 1)
            db.playlist(40, "Fran's mix", owner = 9)
            db.entry(41, playlist = 40, item = 20, rank = "a")
            db.share(40, 1, "read")
        }
        downloads.put(
            uid(1),
            DownloadTarget(playlistId = uid(40)),
            "Fran's mix",
            listOf(
                DownloadTitle(
                    uid(20),
                    DownloadTitle.Kind.movie,
                    uid(1),
                    available = true,
                    watched = false,
                    positionMs = 0,
                    runtimeMs = 1,
                ),
            ),
        )
        suspend fun mix(): Playlist? {
            val session = app.sync!!
            val model =
                PlaylistsModel(app.api!!, session.replica, session.queue, app.activeProfile!!.id)
            model.load()
            return model.playlists.firstOrNull { it.id == uid(40) }
        }
        val avery = app.profiles.single { it.id == uid(1) }

        app.choose(avery)
        assertEquals("Shared by Fran", mix()?.sharedBy)
        app.switchProfile()
        app.choose(app.sam())
        assertNull(mix())
        app.switchProfile()
        app.choose(avery)

        assertEquals(uid(1), app.activeProfile?.id)
        assertEquals("Shared by Fran", mix()?.sharedBy)
    }

    @Test
    fun backOnlineTheProfileChosenOfflineIsUnlockedAfterTheQueueIsSent() = runBlocking {
        val app = whoIsWatchingOffline { db -> db.account(3, "Sam", kind = "kid") }
        val session = app.sync!!
        app.choose(app.sam())
        FavoritesModel(session.replica, session.queue, uid(3)).set(uid(20), true)
        serverBack(active = 1)

        app.reconnect()

        assertFalse(app.offline)
        assertEquals(Phase.Browsing, app.phase)
        assertEquals(uid(3), app.activeProfile?.id)
        assertEquals(
            listOf("POST /sync/actions", "POST /profiles/${uid(3)}/unlock"),
            routes("POST /sync/actions", "POST /profiles/${uid(3)}/unlock").distinct(),
        )
    }

    /**
     * Avery browsing online switched to Sam while a reverse proxy answers 502 to the queue and the
     * lock, as while the server restarts, with Avery's change unsent.
     */
    private suspend fun switchedToSamWhileTheServerFails(): AppModel {
        val app = whoIsWatchingOffline { db -> db.account(3, "Sam", kind = "kid") }
        app.choose(app.profiles.single { it.id == uid(1) })
        serverBack(active = 1)
        app.reconnect()
        val session = app.sync!!
        server.respond = {
            if (it.url.encodedPath.endsWith("/sync/actions")) 502 to "Bad Gateway" else null
        }
        server.on("POST /me/lock", 502, "Bad Gateway")
        FavoritesModel(session.replica, session.queue, uid(1)).set(uid(20), true)
        app.switchProfile()
        app.choose(app.sam())
        return app
    }

    @Test
    fun aSwitchTheServerFailedOnIsMadeThereOnceItAnswers() = runBlocking {
        val app = switchedToSamWhileTheServerFails()

        assertEquals(uid(3), app.activeProfile?.id)
        assertTrue("the server still answers as Avery", app.offline)
        serverBack(active = 1)
        server.calls.clear()
        app.reconnect()
        assertFalse(app.offline)
        assertEquals(
            listOf("POST /sync/actions", "POST /profiles/${uid(3)}/unlock"),
            routes("POST /sync/actions", "POST /profiles/${uid(3)}/unlock").distinct(),
        )
    }

    @Test
    fun aLockedAnswerAfterThatSwitchAsksWhoIsWatchingOnline() = runBlocking {
        val app = switchedToSamWhileTheServerFails()
        server.error("GET /libraries", 403, "device_locked")

        runCatching { app.signedIn().call { libraries.listLibraries() } }

        assertEquals(Phase.ChoosingProfile, app.phase)
        assertFalse("the server answered", app.offline)
    }

    @Test
    fun backOnlineAProfileTheServerNoLongerUnlocksReturnsToWhoIsWatching() = runBlocking {
        val app = whoIsWatchingOffline { db -> db.account(3, "Sam", kind = "kid") }
        app.choose(app.sam())
        serverBack(active = 1)
        server.error("POST /profiles/${uid(3)}/unlock", 403, "forbidden")

        app.reconnect()

        assertFalse(app.offline)
        assertEquals(Phase.ChoosingProfile, app.phase)
    }

    @Test
    fun switchingAwayOnlineSendsTheQueueBeforeTheDeviceLocks() = runBlocking {
        val app = whoIsWatchingOffline { db -> db.account(3, "Sam", kind = "kid") }
        app.choose(app.sam())
        serverBack(active = 1)
        app.reconnect()
        val session = app.sync!!
        session.engine.catchUp()
        server.calls.clear()
        FavoritesModel(session.replica, session.queue, uid(3)).set(uid(20), false)

        app.switchProfile()

        assertEquals(
            listOf("POST /sync/actions", "POST /me/lock"),
            routes("POST /sync/actions", "POST /me/lock").distinct(),
        )
    }
}
