package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.SyncActionBatch
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A launch with a replica already on disk and no server, as CatalogOfflineTest's: music and YouTube
 * read from it, and a video marked offline waits in the queue until the server is back.
 */
class MusicOfflineTest {
    private val fixture = ReplicaFixture()
    private val server = FakeServer()
    private val store = MemoryCredentialStore()
    private val downloads = DownloadStore(Files.createTempDirectory("downloads").toFile())

    @After
    fun tearDown() = runBlocking {
        fixture.remove()
        downloads.wipe()
    }

    private val me =
        Json.me(1, Json.account("\"1\"", "Avery"))
            .replace("\"1\"", "\"${uid(1)}\"")
            .replace("\"activeProfileId\":1", "\"activeProfileId\":\"${uid(1)}\"")

    private suspend fun launch(): AppModel {
        downloads.setMe(me)
        store.server = "https://192.168.1.20"
        store.token = "t1"
        server.before = { throw IOException("connection refused") }
        val app =
            AppModel(store, "Pixel 9", server.http, downloads, replicaDirectory = fixture.directory)
        app.restore()
        if (app.phase == AppModel.Phase.ChoosingProfile) app.choose(app.profiles.single())
        assertEquals(AppModel.Phase.Browsing, app.phase)
        assertTrue(app.offline)
        return app
    }

    @Test
    fun aColdStartWithNoServerShowsTheMusic() = runBlocking {
        fixture
            .v1 { db ->
                db.account(1, "Avery")
                db.library(3, "music")
                db.artist(40, "Radiohead")
                db.album(50, "In Rainbows", artist = 40, year = 2007)
                db.song(1, "15 Step", album = 50, track = 1)
            }
            .close()
        val app = launch()
        val model = MusicModel(app.api!!, app.sync!!.replica, app.activeProfile!!.id)
        model.loadAlbums()
        model.loadArtists()
        model.loadSongs()
        assertEquals(listOf(uid(50)), model.albums?.map { it.id })
        assertEquals(listOf(uid(40)), model.artists?.map { it.id })
        assertEquals(listOf(uid(1)), model.album(uid(50))?.songs?.map { it.id })
        assertTrue(server.called("GET /music/albums").isEmpty())
    }

    @Test
    fun aColdStartWithNoServerShowsTheVideosAndAMarkWaitsInTheQueueUntilItIsBack() = runBlocking {
        fixture
            .v1 { db ->
                db.account(1, "Avery")
                db.library(4, "youtube")
                db.channel(60, "Workbench Weekly")
                db.video(70, "Lathes", channel = 60, published = "2026-11-14T09:00:00Z")
            }
            .close()
        val app = launch()
        val session = app.sync!!
        val model = YouTubeModel(app.api!!, session.replica, session.queue, app.activeProfile!!.id)
        model.loadChannels()
        assertEquals(listOf(uid(60)), model.channels?.map { it.id })
        val video = model.videos(VideoSort.Newest).single()

        assertTrue(model.setWatched(video, true))

        assertEquals(true, model.video(uid(70))?.watched)
        assertEquals(listOf(1L), queued(session))

        val sent = mutableListOf<SyncActionBatch>()
        server.on("GET /me", body = me)
        server.respond = { request ->
            when {
                request.url.encodedPath.endsWith("/sync/actions") ->
                    ActionQueueCase.answer(
                        ActionQueueCase.decode(
                                Buffer().also { request.body!!.writeTo(it) }.readUtf8(),
                            )
                            .also { synchronized(sent) { sent += it } },
                    )
                request.url.encodedPath.endsWith("/sync/changes") -> 200 to SyncFixture.diff(1)
                else -> null
            }
        }
        server.before = {}

        app.reconnect()
        session.engine.catchUp()

        assertFalse(app.offline)
        assertEquals(listOf(0L), queued(session))
        assertEquals(
            listOf("putWatchState ${uid(70)}"),
            synchronized(sent) {
                sent.flatMap { b ->
                    b.actions.map { "${it.operationId} ${it.path.substringAfterLast('/')}" }
                }
            },
        )
        assertEquals("the replica keeps the mark", true, model.video(uid(70))?.watched)
    }

    private suspend fun queued(session: SyncSession) =
        session.replica.read { db ->
            db.rows("SELECT count(*) FROM queue.action") { it.getLong(0) }
        }
}
