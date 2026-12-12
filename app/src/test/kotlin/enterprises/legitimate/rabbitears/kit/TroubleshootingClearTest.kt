package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.DownloadQuality
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.DownloadTitle
import enterprises.legitimate.rabbitears.kit.AppModel.Phase
import java.io.IOException
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What each of Troubleshooting's removals takes from a device browsing as Avery, and keeps. */
class TroubleshootingClearTest {
    private val fixture = ReplicaFixture()
    private val cacheDir = Files.createTempDirectory("http").toFile()
    private val cache = Cache(cacheDir, 1 shl 20)
    private val server = FakeServer(OkHttpClient.Builder().cache(cache).build())
    private val store = MemoryCredentialStore()
    private val downloadsDir = Files.createTempDirectory("downloads").toFile()
    private val downloads = DownloadStore(downloadsDir)
    private val base = "https://192.168.1.20"
    private var chosen = 0

    private val me =
        Json.me(1, Json.account("\"1\"", "Avery"), Json.account("\"2\"", "Gary"))
            .replace(Json.account("1", "Helga"), Json.account("\"1\"", "Avery"))
            .replace("\"1\"", "\"${uid(1)}\"")
            .replace("\"2\"", "\"${uid(2)}\"")
            .replace("\"activeProfileId\":1", "\"activeProfileId\":\"${uid(1)}\"")

    @After
    fun tearDown() {
        runBlocking { fixture.remove() }
        cache.close()
        cacheDir.deleteRecursively()
        downloadsDir.deleteRecursively()
    }

    /**
     * Browsing as Avery with a kept library, a download, a choice, an HTTP cache and one unsent
     * change.
     */
    private suspend fun browsing(): AppModel {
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
        store.serverName = "Den"
        store.setProfileMemory("$base/${uid(1)}", ProfileMemory(remember = true, skipPin = false))
        server.on(
            "GET /health",
            body =
                """{"status":"ok","version":"0.48.1","serverName":"Den","setupRequired":false,"passwordReset":false}""",
        )
        server.on("GET /me", body = me)
        server.on("POST /me/lock", 204)
        server.on("POST /auth/sign-out", 204)
        server.on("POST /profiles/${uid(1)}/unlock", 204)
        server.error("GET /sync/changes", 500, "internal")
        downloads.put(
            uid(1),
            DownloadTarget(itemId = uid(20)),
            "Dune",
            DownloadQuality.original,
            listOf(
                DownloadTitle(
                    uid(20),
                    DownloadTitle.Kind.movie,
                    "1",
                    available = true,
                    watched = false,
                    positionMs = 0,
                    sizeBytes = 100,
                ),
            ),
        )
        downloads.media("20.mkv").apply { parentFile!!.mkdirs() }.writeText("movie")
        downloads.setTitle(uid(20)) { it.copy(file = "20.mkv", state = TitleState.OnDevice) }
        downloads.setSettings(uid(1), ProfileDownloadSettings(dontAskBig = true))
        downloads.setDevice(DeviceDownloadSettings(wifiOnly = false, keepsWatched = false))
        val app =
            AppModel(
                store,
                "Pixel 9",
                server.http,
                downloads,
                replicaDirectory = fixture.directory,
                forgetChoices = { chosen = 0 },
            )
        chosen = 1
        app.restore()
        assertEquals(Phase.Browsing, app.phase)
        app.sync!!.replica.write { it.execute(ReplicaFixture.enqueue("a1")) }
        assertEquals(1, app.unsentChanges())
        return app
    }

    private fun posts(route: String) = server.called("POST $route").size

    @Test
    fun clearingCachedDataDropsTheReplicaAndTheUnsentChangesAndReadsThemAgain() = runBlocking {
        val app = browsing()
        val before = server.called("GET /me").size
        val replica = app.sync!!.replica
        app.clear(Clearing.Cache)
        assertTrue("the replica was dropped", app.sync!!.replica !== replica)
        assertEquals(0, app.unsentChanges())
        assertEquals(emptyList<String>(), fixture.queuedActions())
        assertEquals("Me is asked for again", before + 1, server.called("GET /me").size)
        assertEquals("the unsent change was not waited on", 0, posts("/sync/actions"))
        assertTrue("the splash says the library updates", app.sync!!.outdated)
    }

    @Test
    fun clearingCachedDataKeepsTheSignInTheProfileTheDownloadsAndTheChoices() = runBlocking {
        val app = browsing()
        app.clear(Clearing.Cache)
        assertEquals(Phase.Browsing, app.phase)
        assertEquals(uid(1), app.activeProfile?.id)
        assertEquals("t1", store.token)
        assertEquals(base, store.server)
        assertEquals("Den", store.serverName)
        assertEquals("0.48.1", app.serverVersion)
        assertEquals(
            ProfileMemory(remember = true, skipPin = false),
            store.profileMemory("$base/${uid(1)}"),
        )
        assertEquals(TitleState.OnDevice, downloads.title(uid(20))?.state)
        assertTrue(downloads.media("20.mkv").exists())
        assertTrue(downloads.settings(uid(1)).dontAskBig)
        assertFalse(downloads.device.wifiOnly)
        assertEquals(1, chosen)
        assertEquals("not signed out", 0, posts("/auth/sign-out"))
    }

    /** Caches one real response, as a fetched poster would be. */
    private fun prime() {
        ServerSocket(0).use { socket ->
            val serving = thread {
                socket.accept().use { client ->
                    val input = client.getInputStream().bufferedReader()
                    while (input.readLine().orEmpty().isNotEmpty()) {}
                    client
                        .getOutputStream()
                        .write(
                            ("HTTP/1.1 200 OK\r\nCache-Control: max-age=600\r\n" +
                                    "Content-Length: 2\r\nConnection: close\r\n\r\nok")
                                .toByteArray(),
                        )
                }
            }
            OkHttpClient.Builder()
                .cache(cache)
                .build()
                .newCall(
                    Request.Builder().url("http://127.0.0.1:${socket.localPort}/poster").build(),
                )
                .execute()
                .use { it.body.string() }
            serving.join()
        }
        assertTrue("a response was cached", cache.size() > 0)
    }

    @Test
    fun clearingCachedDataEmptiesTheHttpCache() = runBlocking {
        val app = browsing()
        prime()
        app.clear(Clearing.Cache)
        assertEquals(0L, cache.size())
    }

    @Test
    fun clearingAllLocalDataAlsoRemovesTheDownloadsButNotWhatWasChosen() = runBlocking {
        val app = browsing()
        app.clear(Clearing.All)
        downloads.flush()
        assertEquals(Phase.Browsing, app.phase)
        assertTrue(downloads.state.requests.isEmpty())
        assertNull(downloads.title(uid(20)))
        assertFalse(downloads.media("20.mkv").exists())
        assertTrue(downloads.settings(uid(1)).dontAskBig)
        assertFalse(downloads.device.wifiOnly)
        assertEquals("t1", store.token)
        assertEquals(0, app.unsentChanges())
    }

    @Test
    fun aProfileTheServerNoLongerHasGoesToWhoIsWatching() = runBlocking {
        val app = browsing()
        server.on(
            "GET /me",
            body =
                me.replace(
                    "\"activeProfileId\":\"${uid(1)}\"",
                    "\"activeProfileId\":\"${uid(2)}\"",
                ),
        )
        app.clear(Clearing.Cache)
        assertEquals(Phase.ChoosingProfile, app.phase)
    }

    @Test
    fun aServerThatRefusesTheDeviceAfterwardSignsOut() = runBlocking {
        val app = browsing()
        server.error("GET /me", 401, "unauthorized")
        app.clear(Clearing.Cache)
        assertEquals(Phase.SignedOut, app.phase)
        assertNull(store.token)
    }

    @Test
    fun aServerOutOfReachAfterwardLeavesTheRetryScreen() = runBlocking {
        val app = browsing()
        server.before = { if (it == "GET /me") throw IOException("no route to host") }
        app.clear(Clearing.Cache)
        assertEquals(Phase.Unreachable, app.phase)
        assertEquals("t1", store.token)
    }

    @Test
    fun cachedDataIsNotClearedOffline() = runBlocking {
        val app = browsing()
        server.before = { throw IOException("no route to host") }
        runCatching { app.api!!.call { libraries.listLibraries(1, 0) } }
        assertTrue(app.offline)
        val replica = app.sync!!.replica
        val refused = runCatching { app.clear(Clearing.Cache) }.exceptionOrNull()
        assertEquals(AppError.Unreachable, refused)
        assertTrue("nothing was removed", app.sync!!.replica === replica)
        assertEquals(1, app.unsentChanges())
        assertEquals(Phase.Browsing, app.phase)
    }

    @Test
    fun aResetSignsOutWithEverythingForgottenAndTheUnsentChangesDropped() = runBlocking {
        val app = browsing()
        app.clear(Clearing.Reset)
        downloads.flush()
        assertEquals(Phase.SignedOut, app.phase)
        assertNull(store.token)
        assertNull(store.server)
        assertNull(store.serverName)
        assertEquals(ProfileMemory(), store.profileMemory("$base/${uid(1)}"))
        assertNull(app.api)
        assertEquals("", app.lastServer)
        assertFalse("the replica went with its queue", fixture.directory.exists())
        assertTrue(downloads.state.requests.isEmpty())
        assertFalse(downloads.media("20.mkv").exists())
        assertFalse(downloads.settings(uid(1)).dontAskBig)
        assertEquals(DeviceDownloadSettings(wifiOnly = true, keepsWatched = true), downloads.device)
        assertEquals(0, chosen)
        assertEquals(0L, cache.size())
        assertEquals("the unsent change was not waited on", 0, posts("/sync/actions"))
        assertEquals("the server was told", 1, posts("/auth/sign-out"))
    }

    @Test
    fun aResetWorksOffline() = runBlocking {
        val app = browsing()
        server.before = { throw IOException("no route to host") }
        runCatching { app.api!!.call { libraries.listLibraries(1, 0) } }
        assertTrue(app.offline)
        app.clear(Clearing.Reset)
        assertEquals(Phase.SignedOut, app.phase)
        assertNull(store.token)
        assertFalse(fixture.directory.exists())
        assertEquals("no server to tell", 0, posts("/auth/sign-out"))
    }
}
