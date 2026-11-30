package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.ItemKind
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
 * A launch with a replica already on disk and no server: the app, its sync session and the catalog
 * as the shell wires them, over a server that refuses every connection until it comes back.
 */
class CatalogOfflineTest {
    private val fixture = ReplicaFixture()
    private val server = FakeServer()
    private val store = MemoryCredentialStore()
    private val downloads = DownloadStore(Files.createTempDirectory("downloads").toFile())

    @After
    fun tearDown() = runBlocking {
        fixture.remove()
        downloads.wipe()
    }

    /** Avery's Me as the last launch kept it, with the replica's ids. */
    private val me =
        Json.me(1, Json.account("\"1\"", "Avery"))
            .replace("\"1\"", "\"${uid(1)}\"")
            .replace("\"activeProfileId\":1", "\"activeProfileId\":\"${uid(1)}\"")

    @Test
    fun aColdStartWithNoServerShowsTheCatalogAndAMarkWaitsInTheQueueUntilItIsBack() = runBlocking {
        fixture
            .v1 { db ->
                db.account(1, "Avery")
                db.item(20, "movie", "Dune", rating = "PG-13")
                db.item(10, "show", "Severance", rating = "TV-MA")
                db.item(11, "season", "Season 1", parent = 10, season = 1)
                db.item(12, "episode", "Good News", parent = 11, season = 1, episode = 1)
            }
            .close()
        fixture.keepMe(me)
        store.server = "https://192.168.1.20"
        store.token = "t1"
        server.before = { throw IOException("connection refused") }
        val app =
            AppModel(store, "Pixel 9", server.http, downloads, replicaDirectory = fixture.directory)

        app.restore()
        if (app.phase == AppModel.Phase.ChoosingProfile) app.choose(app.profiles.single())

        assertEquals(AppModel.Phase.Browsing, app.phase)
        assertTrue(app.offline)
        val session = app.sync!!
        val profile = app.activeProfile!!
        val model =
            CatalogModel(
                app.api!!,
                session.replica,
                session.queue,
                profile.id,
                hideKidsContent = profile.hideKidsContent == true,
            )
        model.load()
        assertEquals(listOf(uid(20)), model.catalog.grid(ItemKind.movie).map { it.id })
        assertEquals(listOf(uid(10)), model.catalog.grid(ItemKind.show).map { it.id })
        assertEquals(listOf(uid(12)), model.catalog.episodes(uid(10)).map { it.id })

        model.setWatched(true, model.catalog.item(uid(20))!!)

        assertTrue(model.catalog.isWatched(uid(20)))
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
            listOf("putWatchState ${uid(20)}"),
            synchronized(sent) {
                sent.flatMap { b ->
                    b.actions.map { "${it.operationId} ${it.path.substringAfterLast('/')}" }
                }
            },
        )
        assertTrue("the replica keeps the mark", model.catalog.isWatched(uid(20)))
    }

    @Test
    fun aColdStartWithNoServerSearchesTheReplica() = runBlocking {
        val app = coldStart { db ->
            db.account(1, "Avery")
            db.item(20, "movie", "Dune", rating = "PG-13")
            db.item(10, "show", "Dune Show", rating = "TV-MA")
            db.person(5, "Denis Dune", tmdb = 99)
        }
        val session = app.sync!!
        val model = CatalogModel(app.api!!, session.replica, session.queue, app.activeProfile!!.id)
        val found = model.search("dune")!!
        assertEquals(listOf(uid(20)), found.movies.map { it.id })
        assertEquals(listOf(uid(10)), found.shows.map { it.id })
        assertEquals(listOf(uid(5)), found.people.map { it.id })
    }

    @Test
    fun aColdStartWithNoServerReadsTheCollectionsAndAFilmsNeighbors() = runBlocking {
        val app = coldStart { db ->
            db.account(1, "Avery")
            db.item(30, "movie", "The Fellowship of the Ring", rating = "PG", year = 2001)
            db.item(31, "movie", "The Two Towers", rating = "PG-13", year = 2002)
            db.collection(6, "The Lord of the Rings", "tmdb")
            db.collect(30, 6)
            db.collect(31, 6)
            db.collection(7, "Movie night")
            db.collect(30, 7)
            db.collect(31, 7)
        }
        val session = app.sync!!
        val profile = app.activeProfile!!.id
        val collections = CollectionsModel(app.api!!, session.replica, profile)
        collections.load()
        assertEquals("by name", listOf(uid(7), uid(6)), collections.collections.map { it.id })
        assertEquals(listOf(uid(30), uid(31)), collections.movies(uid(6))?.map { it.id })
        assertEquals(listOf(uid(7), uid(6)), collections.ofMovie(uid(31)).map { it.id })
        val related =
            CatalogModel(app.api!!, session.replica, session.queue, profile).related(uid(31))!!
        assertEquals(uid(30), related.previous?.id)
        assertEquals(
            listOf("The Lord of the Rings", "Movie night"),
            Catalog.related(related).map { it.collection.name },
        )
    }

    @Test
    fun aColdStartWithAReplicaAndNothingDownloadedOpensTheShell() = runBlocking {
        fixture.v1 { it.account(1, "Avery") }.close()
        fixture.keepMe(me)
        store.server = "https://192.168.1.20"
        store.token = "t1"
        server.before = { throw IOException("connection refused") }
        val app = AppModel(store, "Pixel 9", server.http, replicaDirectory = fixture.directory)

        app.restore()

        assertEquals(AppModel.Phase.Browsing, app.phase)
        assertTrue(app.offline)
        assertEquals(uid(1), app.activeProfile?.id)
        assertEquals("t1", store.token)
    }

    @Test
    fun aColdStartWithNoServerOffersTheNextEpisodeWithAFile() = runBlocking {
        val app = coldStart { db ->
            db.account(1, "Avery")
            db.item(10, "show", "Severance", rating = "TV-MA")
            db.item(11, "season", "Season 1", parent = 10, season = 1)
            db.item(12, "episode", "Good News", parent = 11, season = 1, episode = 1)
            db.item(13, "episode", "Half Loop", parent = 11, season = 1, episode = 2)
            db.item(14, "episode", "In Perpetuity", parent = 11, season = 1, episode = 3)
            for ((n, missing) in listOf(12 to false, 13 to true, 14 to false)) {
                db.edition(100 + n, of = n)
                db.file(100 + n, 100 + n, missing)
            }
        }
        assertEquals(
            UpNextPlay("Severance · S1 E3 · In Perpetuity", uid(14), null, null),
            upNext(app.sync!!.replica, app.activeProfile!!.id, uid(12), null),
        )
    }

    /**
     * A launch over a replica of [rows] with the server refusing every connection, browsing as the
     * profile it kept.
     */
    private suspend fun coldStart(rows: (SQLiteConnection) -> Unit): AppModel {
        fixture.v1(rows = rows).close()
        fixture.keepMe(me)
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

    private suspend fun queued(session: SyncSession) =
        session.replica.read { db ->
            db.rows("SELECT count(*) FROM queue.action") { it.getLong(0) }
        }
}
