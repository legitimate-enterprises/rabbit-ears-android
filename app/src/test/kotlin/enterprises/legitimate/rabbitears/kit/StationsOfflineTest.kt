package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.SyncActionBatch
import java.io.IOException
import java.nio.file.Files
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A launch with a replica already on disk and no server, as CatalogOfflineTest's: stations and
 * occasions read from it, and a station made offline waits in the queue until the server is back.
 */
class StationsOfflineTest {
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
    fun aColdStartWithNoServerShowsTheStationsAndAMadeOneWaitsInTheQueueUntilItIsBack() =
        runBlocking {
            fixture
                .v1 { db ->
                    db.account(1, "Avery")
                    db.item(20, "movie", "Dune", rating = "PG-13")
                    db.station(5, "The Big Screen")
                    db.program(
                        20,
                        5,
                        20,
                        starts = "2026-11-15T14:00:00Z",
                        ends = "2026-11-15T15:52:00Z",
                    )
                }
                .close()
            val app = launch()
            val session = app.sync!!
            val model =
                StationsModel(app.api!!, session.replica, session.queue, app.activeProfile!!.id)
            model.load()
            assertEquals(listOf("The Big Screen"), model.stations.map { it.name })
            assertEquals(
                listOf(uid(20)),
                model.schedule(uid(5), LocalDate.of(2026, 11, 15))?.map { it.itemId },
            )

            val made = model.create("Kitchen Radio", PlaylistKind.music)!!

            assertEquals(
                "kept at the end until the next load",
                listOf("The Big Screen", "Kitchen Radio"),
                model.stations.map { it.name },
            )
            model.load()
            assertEquals(listOf("Kitchen Radio", "The Big Screen"), model.stations.map { it.name })
            assertEquals(listOf(1L), queued(session))
            assertTrue(server.called("POST /stations").isEmpty())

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
                listOf("createStation /stations ${made.id}"),
                synchronized(sent) {
                    sent.flatMap { b ->
                        b.actions.map {
                            "${it.operationId} ${it.path} ${it.body?.jsonObject?.get("id")?.jsonPrimitive?.content}"
                        }
                    }
                },
            )
        }

    /** Create and add: the entry goes on the made station's own playlist behind its creation. */
    @Test
    fun aTitleAddedToAStationMadeOfflineWaitsInTheQueueBehindIt() = runBlocking {
        fixture
            .v1 { db ->
                db.account(1, "Avery")
                db.item(20, "movie", "Dune", rating = "PG-13")
            }
            .close()
        val app = launch()
        val session = app.sync!!
        val profile = app.activeProfile!!.id
        val made =
            StationsModel(app.api!!, session.replica, session.queue, profile)
                .create("Movie Night", PlaylistKind.movies)!!
        val playlists = PlaylistsModel(app.api!!, session.replica, session.queue, profile)

        assertTrue(playlists.error, playlists.add(uid(20), made.playlistId))
        assertEquals(listOf(uid(20)), playlists.entries(made.playlistId)?.map { it.itemId })
        assertEquals(
            listOf("createStation", "addPlaylistEntry"),
            session.replica.read { db ->
                db.rows("SELECT operation_id FROM queue.action ORDER BY seq") { it.getText(0) }
            },
        )
        assertTrue(server.calls.none { "playlists" in it.route })
    }

    @Test
    fun aColdStartWithNoServerShowsTheOccasionsInSeason() = runBlocking {
        fixture
            .v1 { db ->
                db.account(1, "Avery")
                db.item(20, "movie", "Elf", rating = "PG")
                db.occasion(
                    idBytes(1),
                    "Christmas",
                    month = 12,
                    day = 25,
                    before = 30,
                    after = 5,
                    members = listOf(idBytes(20)),
                )
            }
            .close()
        val app = launch()
        val model =
            OccasionsModel(app.sync!!.replica, app.activeProfile!!.id) {
                LocalDate.of(2026, 12, 24)
            }
        model.load()
        assertEquals(listOf("Christmas"), model.shelves.map { it.occasion.name })
        assertEquals(listOf(uid(20)), model.shelves.single().items.map { it.id })
        assertTrue("nothing is asked of the server", server.calls.none { "occasions" in it.route })
    }

    private suspend fun queued(session: SyncSession) =
        session.replica.read { db ->
            db.rows("SELECT count(*) FROM queue.action") { it.getLong(0) }
        }
}
