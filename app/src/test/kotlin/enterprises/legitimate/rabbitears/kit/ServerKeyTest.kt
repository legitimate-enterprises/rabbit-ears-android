package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.kit.AppError.NoServer.Kind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rules 2 to 4: what is kept of a server's key, and the order a sign-in tries an address in. */
class ServerKeyTest {
    private val id = PinnedTrustTest.SERVER_ID
    private val store = MemoryCredentialStore()

    @After
    fun tearDown() {
        ServerRoute.current = null
    }

    private fun meWithKey(pin: String) =
        Json.me().dropLast(1) +
            ""","serverKey":{"serverId":"$id","spkiSha256":"$pin","certificate":"PEM"}}"""

    @Test
    fun aSessionStoredOverPlainHttpMovesToTlsWithTheKeyItsMeNamesAndDropsItsOptIn() = runBlocking {
        val server = FakeServer()
        val urls = mutableListOf<String>()
        server.respond = {
            urls += it.url.toString()
            null
        }
        val pin = TlsServer.FIXTURE_PINS.getValue("p384")
        store.server = "http://192.168.1.20:8477"
        store.token = "t1"
        store.allowPlainHttp("http://192.168.1.20:8477")
        server.on("GET /me", body = meWithKey(pin))
        server.on("POST /me/lock", 204)

        val app = AppModel(store, "Pixel 9", server.http)
        app.restore()
        assertNotEquals("nobody is signed out", AppModel.Phase.SignedOut, app.phase)
        assertEquals("t1", store.token)
        assertEquals("http://192.168.1.20:8477/api/v2/me", urls.first())
        assertEquals(id, store.serverId)
        assertEquals(pin, store.serverPin)
        assertFalse(store.plainHttp("http://192.168.1.20:8477"))
        assertEquals("http://192.168.1.20:8477", store.server)

        urls.clear()
        app.signedIn().call { system.getHealth() }
        assertEquals(listOf("https://192.168.1.20:8477/api/v2/health"), urls)

        // With the opt-in gone, a check finding only plain http asks for it again.
        server.respond = { request ->
            if (request.url.scheme == "https") throw java.net.ConnectException("refused")
            null
        }
        assertFalse(app.check("192.168.1.20").allowed)
    }

    @Test
    fun aPublicServerKeepsItsKeyAndIsStillTrustedAsThePlatformTrustsIt() = runBlocking {
        val server = FakeServer()
        val urls = mutableListOf<String>()
        server.respond = {
            urls += it.url.toString()
            null
        }
        store.server = "https://media.example.com"
        store.token = "t1"
        server.on("GET /me", body = meWithKey("ab".repeat(32)))
        server.on("POST /me/lock", 204)
        val app = AppModel(store, "Pixel 9", server.http)
        app.restore()
        assertEquals("ab".repeat(32), store.serverPin)
        urls.clear()
        app.signedIn().call { system.getHealth() }
        assertEquals(listOf("https://media.example.com/api/v2/health"), urls)
    }

    private fun tls(fixture: String = "p384", me: (pin: String) -> String = ::meWithKey) =
        TlsServer(fixture).apply {
            routes["GET /health"] = 200 to PinnedTrustTest.HEALTH
            routes["POST /auth/sign-in"] = 201 to """{"token":"t1","me":${me(pin)}}"""
            routes["POST /me/lock"] = 204 to ""
        }

    @Test
    fun overTheWireALanServerIsTrustedByTheKeyItPresentsAndSignedInOverTls() = runBlocking {
        tls().use { server ->
            val app = AppModel(store, "Pixel 9")
            val found = app.check("127.0.0.1:${server.port}")
            assertEquals(ServerEndpoint("https://127.0.0.1:${server.port}"), found.endpoint)
            assertEquals(server.pin, found.pin)
            assertTrue("never the Not encrypted prompt", found.allowed)

            app.signIn("127.0.0.1:${server.port}", "a@example.com", "pw")
            assertEquals("http://127.0.0.1:${server.port}", store.server)
            assertEquals(server.pin, store.serverPin)
            assertEquals(id, store.serverId)
            assertEquals("t1", store.token)
            assertTrue(server.seen.toString(), "POST /me/lock Bearer t1" in server.seen)
        }
    }

    @Test
    fun overTheWireASignInWhoseMeNamesAnotherKeyIsRefusedAndNothingKept() = runBlocking {
        tls { meWithKey(TlsServer.FIXTURE_PINS.getValue("rsa2048")) }
            .use { server ->
                val app = AppModel(store, "Pixel 9")
                val error = runCatching {
                    app.signIn("127.0.0.1:${server.port}", "a@example.com", "pw")
                }
                assertEquals(AppError.KeyMismatch, error.exceptionOrNull())
                assertNull(store.server)
                assertNull(store.token)
                assertNull(store.serverPin)
                assertFalse(server.seen.toString(), server.seen.any { "Bearer" in it })
            }
    }

    @Test
    fun overTheWireAServerThatAnsweredTlsIsNeverAskedOverPlainHttp() = runBlocking {
        tls().use { server ->
            server.routes.remove("GET /health")
            val app = AppModel(store, "Pixel 9")
            val error = runCatching { app.check("127.0.0.1:${server.port}") }.exceptionOrNull()
            assertEquals(Kind.NotRabbitEars, (error as? AppError.NoServer)?.kind)
        }
    }
}
