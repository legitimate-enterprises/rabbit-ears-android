package enterprises.legitimate.rabbitears.kit

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The newest released server is older than this build: it answers 0.48.1 and its sync ranges end
 * there, so no replica is ever taken, and it has no /track-languages.
 */
class OlderServerTest {
    private val fixture = ReplicaFixture()
    private val server = FakeServer()
    private val app =
        AppModel(
            MemoryCredentialStore(),
            "Pixel 9",
            server.http,
            replicaDirectory = fixture.directory,
        )

    @After fun tearDown() = runBlocking { fixture.remove() }

    private suspend fun signedIn(): SyncSession {
        server.on(
            "GET /health",
            body =
                """{"status":"ok","version":"0.48.1","setupRequired":false,"passwordReset":false}""",
        )
        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":${Json.me()}}""")
        server.on("GET /me", body = Json.me())
        server.on("POST /auth/sign-out", 204)
        server.error("GET /track-languages", 404, "not_found")
        server.respond = {
            if (it.url.encodedPath.endsWith("/sync/changes"))
                200 to SyncFixture.mode("unsupported", SyncFixture.ranges("0.9.0", "0.48.1"))
            else null
        }
        app.signIn("192.168.1.20", "a@example.com", "x")
        return app.sync!!.also { it.engine.catchUp() }
    }

    @Test
    fun preferencesOpensWithNoReplicaAndShowsNoHomeRows() = runBlocking {
        val sync = signedIn()
        assertTrue(sync.engine.unsupported)
        assertTrue(sync.replica.isEmpty)

        val rows =
            HomeRowsModel(sync.replica, sync.queue, app.activeProfile?.id ?: app.me!!.account.id)
        rows.load()

        assertEquals(emptyList<Any>(), rows.rows)
    }

    private fun api() = Api(ServerEndpoint("http://192.168.1.20:8477"), "t1", server.http)

    @Test
    fun aServerWithoutTheLanguageListHidesThePickers() = runBlocking {
        server.error("GET /track-languages", 404, "not_found")
        assertEquals(Languages.Absent, listLanguages(api()))
    }

    @Test
    fun aServerThatListsLanguagesOffersThem() = runBlocking {
        server.on("GET /track-languages", body = """{"audio":["eng"],"subtitle":["fra"]}""")
        assertEquals(
            Languages.Listed(listOf("eng"), listOf("fra")),
            listLanguages(api()),
        )
    }

    @Test
    fun aServerThatFailsLeavesThePickersToTheProfilesOwnChoice() = runBlocking {
        server.error("GET /track-languages", 500, "internal")
        assertEquals(Languages.Unread, listLanguages(api()))
    }

    @Test
    fun noScreenLoaderThrowsWithoutAReplica() = runBlocking {
        val sync = signedIn()
        val api = app.api!!
        val replica = sync.replica
        val queue = sync.queue
        val me = app.me!!.account.id
        FavoritesModel(replica, queue, me).load()
        CollectionsModel(replica, me).load()
        PlaylistsModel(api, replica, queue, me).load()
        StationsModel(api, replica, queue, me).load()
        FriendsModel(api, replica, queue, sync.engine, me, adult = true).load()
        MusicModel(api, replica, me).apply {
            loadAlbums()
            loadArtists()
        }
        YouTubeModel(api, replica, queue, me).loadChannels()
    }
}
