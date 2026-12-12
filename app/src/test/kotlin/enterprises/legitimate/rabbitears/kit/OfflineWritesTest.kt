package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.SkipSeconds
import enterprises.legitimate.rabbitears.api.models.SyncActionBatch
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
 * A launch with a replica already on disk and no server, as CatalogOfflineTest has it, for the
 * household's own lists: each shows from the replica, a write shows at once, and the queued action
 * replays once the server is back.
 */
class OfflineWritesTest {
    private val fixture = ReplicaFixture()
    private val server = FakeServer()
    private val store = MemoryCredentialStore()
    private val downloads = DownloadStore(Files.createTempDirectory("downloads").toFile())
    private val sent = mutableListOf<SyncActionBatch>()

    @After
    fun tearDown() = runBlocking {
        fixture.remove()
        downloads.wipe()
    }

    private val me =
        Json.me(1, Json.account("\"1\"", "Avery"))
            .replace("\"1\"", "\"${uid(1)}\"")
            .replace("\"activeProfileId\":1", "\"activeProfileId\":\"${uid(1)}\"")

    /** Avery's app, restored offline over a replica of [rows]. */
    private suspend fun offline(rows: (SQLiteConnection) -> Unit): AppModel {
        fixture
            .v1 { db ->
                db.account(1, "Avery")
                rows(db)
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
        return app
    }

    /** Brings the server back, then answers what replays as accepted; the actions sent so far. */
    private suspend fun reconnect(app: AppModel): List<String> {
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
        app.sync!!.engine.catchUp()
        assertFalse(app.offline)
        assertEquals(listOf(0L), queued(app.sync!!))
        return synchronized(sent) {
            sent.flatMap { b -> b.actions.map { "${it.operationId} ${it.method} ${it.path}" } }
        }
    }

    private suspend fun queued(session: SyncSession) =
        session.replica.read { db ->
            db.rows("SELECT count(*) FROM queue.action") { it.getLong(0) }
        }

    @Test
    fun playlistsShowAndAnAddWaitsInTheQueueUntilTheServerIsBack() = runBlocking {
        val app = offline { db ->
            db.item(20, "movie", "Dune", rating = "PG-13")
            db.edition(120, of = 20, ms = 9_960_000)
            db.playlist(4, "Movie night")
        }
        val session = app.sync!!
        val model =
            PlaylistsModel(app.api!!, session.replica, session.queue, app.activeProfile!!.id)
        model.load()
        assertEquals(listOf("Movie night"), model.playlists.map { it.name })

        assertTrue(model.add(uid(20), uid(4)))

        assertEquals(1, model.playlists.single().itemCount)
        assertEquals(listOf(uid(20)), model.entries(uid(4))!!.map { it.itemId })
        assertEquals(listOf(1L), queued(session))

        assertEquals(
            listOf("addPlaylistEntry POST /profiles/${uid(1)}/playlists/${uid(4)}/entries"),
            reconnect(app),
        )
        assertEquals("the replica keeps the entry", 1, model.entries(uid(4))!!.size)
        assertEquals(PlaylistKind.movies, model.playlists.single().kind)
    }

    @Test
    fun favoritesShowAndAStarWaitsInTheQueueUntilTheServerIsBack() = runBlocking {
        val app = offline { db ->
            db.item(20, "movie", "Dune", rating = "PG-13")
            db.item(21, "movie", "Arrival", rating = "PG")
            db.execute("INSERT INTO favorite VALUES (?, ?, 1000)", idBytes(1), idBytes(21))
        }
        val session = app.sync!!
        val model = FavoritesModel(session.replica, session.queue, app.activeProfile!!.id)
        model.load()
        assertEquals(listOf(uid(21)), model.of(FavoriteKind.movie))

        model.set(uid(20), true)

        assertEquals(listOf(20, 21).map(::uid), model.of(FavoriteKind.movie))
        assertEquals(listOf(1L), queued(session))

        val sent = reconnect(app)
        assertEquals(
            listOf("putFavorite PUT /profiles/${uid(1)}/favorites/${uid(20)}"),
            sent.map { it.substringBefore('?') },
        )
        model.load()
        assertTrue("the replica keeps the star", uid(20) in model)
    }

    @Test
    fun friendsShowAndARemovalWaitsInTheQueueUntilTheServerIsBack() = runBlocking {
        val app = offline { db ->
            db.friend(10, "Bea")
            db.friend(11, "Cy")
            db.friendship(10, 1)
            db.friendship(1, 11)
            db.visible(1, 10, 11)
        }
        val session = app.sync!!
        val model =
            FriendsModel(
                app.api!!,
                session.replica,
                session.queue,
                session.engine,
                app.activeProfile!!.id,
                adult = true,
            )
        model.load()
        assertEquals(listOf("Bea", "Cy"), model.friends.map { it.name })

        model.remove(model.friends.first())

        assertEquals(listOf("Cy"), model.friends.map { it.name })
        assertNull(model.error)
        assertEquals(listOf(1L), queued(session))

        assertEquals(listOf("deleteFriend DELETE /friends/${uid(10)}"), reconnect(app))
        model.load()
        assertEquals("the replica keeps the removal", listOf("Cy"), model.friends.map { it.name })
    }

    @Test
    fun audienceMarksShowAtOnceAndWaitInTheQueueUntilTheServerIsBack() = runBlocking {
        val app = offline { db ->
            db.item(20, "movie", "Dune", rating = "PG-13")
            db.item(21, "movie", "Arrival", rating = "PG-13")
            db.item(22, "movie", "Up", rating = "G")
            db.library(4, "youtube")
            db.channel(30, "Crafts")
        }
        val session = app.sync!!
        val catalog = CatalogModel(app.api!!, session.replica, session.queue, uid(1))
        catalog.load()
        val youtube = YouTubeModel(app.api!!, session.replica, session.queue, uid(1))

        catalog.setAudience(catalog.catalog.item(uid(20))!!, Audience.kids)
        catalog.setAudience(listOf(catalog.catalog.item(uid(21))!!), Audience.kids)
        catalog.useRating(uid(22))
        assertTrue(youtube.setAudience(uid(30), Audience.everyone))

        assertNull(catalog.error)
        assertEquals(true, catalog.catalog.item(uid(20))!!.kidsContent)
        assertEquals(true, catalog.catalog.item(uid(21))!!.kidsContent)
        assertNull(catalog.catalog.item(uid(22))!!.audience)
        assertEquals(Audience.everyone, youtube.channel(uid(30))?.channel?.audience)
        assertEquals(listOf(4L), queued(session))
        assertEquals(
            listOf(
                "setAudience PUT /items/${uid(20)}/audience",
                "setAudiences PUT /items/audience/batch",
                "clearAudience DELETE /items/${uid(22)}/audience",
                "setAudience PUT /items/${uid(30)}/audience",
            ),
            reconnect(app),
        )
    }

    @Test
    fun profilePreferencesShowAtOnceFromTheReplicaAndWaitInTheQueue() = runBlocking {
        val app = offline {}
        val avery = app.activeProfile!!

        app.setPreferences(avery, color = "#2e6b5b", autoplay = false)
        app.setPreferences(app.activeProfile!!, hideKidsContent = true)
        app.setPreferences(app.activeProfile!!, skipForward = SkipSeconds._30)
        app.setPreferences(app.activeProfile!!, audioLanguage = "fra", subtitleLanguage = "eng")

        val now = app.activeProfile!!
        assertEquals("fra", now.audioLanguage)
        assertEquals("eng", now.subtitleLanguage)
        assertEquals("#2E6B5B", now.color)
        assertEquals(false, now.autoplay)
        assertEquals(true, now.hideKidsContent)
        assertEquals(SkipSeconds._30, now.skipForwardSeconds)
        assertEquals(listOf(4L), queued(app.sync!!))
        assertEquals(
            List(4) { "setProfilePreferences PUT /profiles/${uid(1)}/preferences" },
            reconnect(app),
        )
        val bodies = synchronized(sent) { sent.flatMap { b -> b.actions.map { "${it.body}" } } }
        for ((body, set) in
            bodies.zip(
                listOf(
                    """"color":"#2E6B5B","hideKidsContent":null,"autoplay":false""",
                    """"hideKidsContent":true""",
                    """"skipForwardSeconds":30""",
                    """"audioLanguage":"fra","subtitleLanguage":"eng"""",
                ),
            )) assertTrue(body, set in body)
    }

    @Test
    fun aBlankLanguageClearsOnlyThatLanguageAndAnAbsentOneKeepsIt() = runBlocking {
        val app = offline {}
        app.setPreferences(app.activeProfile!!, audioLanguage = "fra", subtitleLanguage = "eng")
        app.setPreferences(app.activeProfile!!, audioLanguage = "")
        assertNull(app.activeProfile!!.audioLanguage)
        assertEquals("eng", app.activeProfile!!.subtitleLanguage)
        app.setPreferences(app.activeProfile!!, autoplay = true)
        assertEquals("eng", app.activeProfile!!.subtitleLanguage)
        assertNull(app.activeProfile!!.audioLanguage)
    }
}
