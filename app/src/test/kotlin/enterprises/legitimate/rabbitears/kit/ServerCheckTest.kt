package enterprises.legitimate.rabbitears.kit

import com.sun.net.httpserver.HttpServer
import enterprises.legitimate.rabbitears.kit.AppError.NoServer.Kind
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.UnknownHostException
import java.util.Collections
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerCheckTest {
    private val server = FakeServer()
    private val store = MemoryCredentialStore()
    private val app = AppModel(store, "Pixel 9", server.http)
    private val asked = mutableListOf<String>()

    private fun health(name: String? = "Home Media", public: String? = null) =
        """{"status":"ok","version":"1.0.0","setupRequired":false,"passwordReset":false""" +
            (name?.let { ""","serverName":"$it"""" } ?: "") +
            (public?.let { ""","publicUrl":"$it"""" } ?: "") +
            "}"

    /**
     * What stands at each origin: a health answer, or the failure reaching it is. Nothing listens
     * at an origin not named.
     */
    private fun stands(vararg at: Pair<String, Any>) {
        server.respond = { request ->
            asked += "${request.method} ${request.url}"
            when (val there = at.toMap()[request.url.toString().substringBefore("/api/")]) {
                null -> throw ConnectException("Connection refused")
                is IOException -> throw there
                is Pair<*, *> -> there.first as Int to there.second as String
                else ->
                    (200 to there as String).takeIf { request.url.encodedPath.endsWith("/health") }
            }
        }
    }

    private fun kind(typed: String): Kind? = runBlocking {
        (runCatching { app.check(typed) }.exceptionOrNull() as? AppError.NoServer)?.kind
    }

    private fun get(base: String) = "GET $base/api/v2/health"

    @Test
    fun aHostIsAskedOverTlsAtTheSecurePortAndUsedWhenItAnswers() = runBlocking {
        stands("https://media.example.com" to health(), "http://media.example.com:8477" to health())
        val found = app.check("media.example.com")
        assertEquals(ServerEndpoint("https://media.example.com"), found.endpoint)
        assertEquals("Home Media", found.name)
        assertTrue(found.allowed)
        assertEquals(listOf(get("https://media.example.com")), asked)
    }

    @Test
    fun eachWayAPublicHostFailsHasItsOwnWords() {
        stands("https://medja.example.com" to UnknownHostException("medja.example.com"))
        assertEquals(Kind.NotFound, kind("medja.example.com"))
        assertEquals(listOf(get("https://medja.example.com")), asked)

        stands()
        assertEquals(Kind.NotAnswering, kind("media.example.com"))
        stands("https://media.example.com" to SSLHandshakeException("Chain validation failed"))
        assertEquals(Kind.Certificate, kind("media.example.com"))
        stands("https://media.example.com" to (200 to "<html>Welcome</html>"))
        assertEquals(Kind.NotRabbitEars, kind("media.example.com"))
        stands("https://media.example.com" to (404 to "Not Found"))
        assertEquals(Kind.NotRabbitEars, kind("media.example.com"))
        stands("https://media.example.com" to (200 to """{"status":"ok"}"""))
        assertEquals(Kind.NotRabbitEars, kind("media.example.com"))
    }

    @Test
    fun aPublicHostAnsweringOnlyOverPlainHttpIsFoundAndWaitsForTheOptIn() = runBlocking {
        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":${Json.me()}}""")
        server.on("POST /me/lock", 204)
        stands("http://media.example.com:8477" to health())
        val found = app.check("media.example.com")
        assertEquals(ServerEndpoint("http://media.example.com:8477"), found.endpoint)
        assertEquals("Home Media", found.name)
        assertFalse(found.allowed)
        assertEquals(
            listOf(get("https://media.example.com"), get("http://media.example.com:8477")),
            asked,
        )
        val refused = runCatching { app.signIn("media.example.com", "a@example.com", "pw") }
        assertEquals(AppError.NotEncrypted, refused.exceptionOrNull())
        assertTrue(asked.toString(), asked.all { it.startsWith("GET ") && it.endsWith("/health") })

        app.connectUnencrypted(app.check("media.example.com"))
        app.signIn("media.example.com", "a@example.com", "pw")
        assertEquals("http://media.example.com:8477", store.server)
    }

    @Test
    fun aDeviceSignedInOverPlainHttpToAPublicHostResumesThere() = runBlocking {
        store.server = "http://media.example.com:8477"
        store.token = "t1"
        stands("http://media.example.com:8477" to health())
        server.on("GET /me", body = Json.me())
        app.restore()
        assertTrue(app.phase != AppModel.Phase.SignedOut)
    }

    @Test
    fun aLocalHostWithoutTlsIsFoundOverPlainHttpAndWaitsForTheOptIn() = runBlocking {
        stands("http://192.168.1.20:8477" to health())
        val found = app.check("192.168.1.20")
        assertEquals(ServerEndpoint("http://192.168.1.20:8477"), found.endpoint)
        assertEquals("Home Media", found.name)
        assertFalse(found.allowed)
        assertEquals(
            listOf(
                get("https://192.168.1.20"),
                get("https://192.168.1.20:8477"),
                get("http://192.168.1.20:8477"),
            ),
            asked,
        )
        assertEquals("Rabbit Ears", app.placeName("192.168.1.20"))
        app.connectUnencrypted(found)
        assertEquals("Home Media", app.placeName("192.168.1.20"))
    }

    @Test
    fun aLocalHostsCertificateErrorOrStrangerOnTlsStillLeadsToPlainHttp() = runBlocking {
        stands(
            "https://nas.local" to SSLHandshakeException("Trust anchor not found"),
            "http://nas.local:8477" to health(),
        )
        assertFalse(app.check("nas.local").allowed)
        stands(
            "https://10.0.0.2" to (200 to "<html>NAS</html>"),
            "http://10.0.0.2:8477" to health(),
        )
        assertEquals(ServerEndpoint("http://10.0.0.2:8477"), app.check("10.0.0.2").endpoint)
    }

    @Test
    fun aLocalNameNotFoundIsNeverAskedOverPlainHttp() {
        stands(
            "https://nas.local" to UnknownHostException("nas.local"),
            "http://nas.local:8477" to health(),
        )
        assertEquals(Kind.NotFound, kind("nas.local"))
        assertEquals(listOf(get("https://nas.local")), asked)
    }

    @Test
    fun aLocalHostThatFailsBothWaysSaysWhyTlsFailed() {
        stands("https://nas.local" to SSLHandshakeException("expired"))
        assertEquals(Kind.Certificate, kind("nas.local"))
        stands("http://192.168.1.20:8477" to (200 to "<html>Router</html>"))
        assertEquals(Kind.NotAnswering, kind("192.168.1.20"))
    }

    @Test
    fun aTypedPortIsAskedOverTlsFirstThenOverPlainHttpAndNoOtherPortIs() = runBlocking {
        stands("https://media.example.com:8443" to health())
        assertEquals(
            ServerEndpoint("https://media.example.com:8443"),
            app.check("media.example.com:8443").endpoint,
        )

        asked.clear()
        stands("http://192.168.1.20:9000" to health(), "http://192.168.1.20:8477" to health())
        assertEquals(
            ServerEndpoint("http://192.168.1.20:9000"),
            app.check("192.168.1.20:9000").endpoint,
        )
        assertEquals(
            listOf(
                get("https://192.168.1.20:9000"),
                get("https://192.168.1.20:9000"),
                get("http://192.168.1.20:9000"),
            ),
            asked,
        )

        stands("http://192.168.1.30" to health())
        assertEquals(Kind.NotAnswering, kind("192.168.1.30"))
        assertEquals(ServerEndpoint("http://192.168.1.30"), app.check("192.168.1.30:80").endpoint)

        stands("http://media.example.com:9000" to health())
        assertEquals(
            ServerEndpoint("http://media.example.com:9000"),
            app.check("media.example.com:9000").endpoint,
        )
    }

    @Test
    fun aTypedSchemeOrPathChangesNothingAsked() = runBlocking {
        stands("https://media.example.com" to health(), "http://192.168.1.20:8477" to health())
        assertEquals(
            ServerEndpoint("https://media.example.com"),
            app.check("http://media.example.com/join/7KQ4-MNP2").endpoint,
        )
        assertFalse(app.check("http://192.168.1.20/some/page?x=1").allowed)
        assertEquals(
            listOf(
                get("https://media.example.com"),
                get("https://192.168.1.20"),
                get("https://192.168.1.20:8477"),
                get("http://192.168.1.20:8477"),
            ),
            asked,
        )
    }

    @Test
    fun whatIsNotAnAddressIsNeverAsked() {
        stands()
        val error = runBlocking { runCatching { app.check("my server") }.exceptionOrNull() }
        assertEquals(AppError.BadServer, error)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun noCredentialLeavesBeforeTheOptInAndTheOptInIsAskedOncePerServer() = runBlocking {
        stands("http://192.168.1.20:8477" to health())
        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":${Json.me()}}""")
        server.on("POST /me/lock", 204)
        server.on("GET /join/7KQ4-MNP2", body = "{}")
        server.on("POST /join/7KQ4-MNP2", 201, "{}")

        val refused = runCatching { app.signIn("192.168.1.20", "a@example.com", "pw") }
        assertEquals(AppError.NotEncrypted, refused.exceptionOrNull())
        val preview = runCatching { app.joinPreview("192.168.1.20", "7KQ4-MNP2") }
        assertEquals(AppError.NotEncrypted, preview.exceptionOrNull())
        val joined = runCatching { app.acceptJoin("192.168.1.20", "7KQ4-MNP2", "Bea", "pw") }
        assertEquals(AppError.NotEncrypted, joined.exceptionOrNull())
        assertTrue(asked.toString(), asked.all { it.startsWith("GET ") && it.endsWith("/health") })
        assertNull(store.server)

        assertTrue(app.connectUnencrypted(app.check("192.168.1.20")).allowed)
        app.signIn("192.168.1.20", "a@example.com", "pw")
        assertEquals("http://192.168.1.20:8477", store.server)
        assertTrue(asked.contains("POST http://192.168.1.20:8477/api/v2/auth/sign-in"))

        store.server = "https://media.example.com"
        val later = AppModel(store, "Pixel 9", server.http)
        assertTrue(later.check("192.168.1.20").allowed)
    }

    @Test
    fun anOptInForOneServerIsNoneForAnother() = runBlocking {
        stands("http://192.168.1.20:8477" to health(), "http://192.168.1.30:8477" to health())
        app.connectUnencrypted(app.check("192.168.1.20"))
        assertFalse(app.check("192.168.1.30").allowed)
        val stale = ServerCheck(ServerEndpoint("http://192.168.1.20:8477"), "Home Media", false)
        assertFalse(app.connectUnencrypted(stale).allowed)
    }

    @Test
    fun aDeviceAlreadySignedInOverPlainHttpAtHomeIsNotAskedAgain() = runBlocking {
        store.server = "http://192.168.1.20:8477"
        stands("http://192.168.1.20:8477" to health())
        assertTrue(app.check("192.168.1.20").allowed)
    }

    @Test
    fun aServerOnceReachedSecurelyIsNeverAskedOverPlainHttp() {
        store.server = "https://nas.local"
        stands("http://nas.local:8477" to health())
        assertEquals(Kind.NotAnswering, kind("nas.local"))
        assertEquals(listOf(get("https://nas.local")), asked)
    }

    @Test
    fun aCheckThatPassedIsNotMadeAgainForTheSignInThatFollows() = runBlocking {
        stands("http://192.168.1.20:8477" to health())
        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":${Json.me()}}""")
        server.on("POST /me/lock", 204)
        val found = app.connectUnencrypted(app.check("192.168.1.20:8477"))
        assertEquals("192.168.1.20", found.endpoint.typed)
        asked.clear()
        app.signIn(found.endpoint.typed, "a@example.com", "pw")
        assertEquals("POST http://192.168.1.20:8477/api/v2/auth/sign-in", asked.first())
    }

    @Test
    fun aLocalServerWithAPublicHttpsAddressIsReachedThereOnceThatAnswersItself() = runBlocking {
        stands(
            "http://192.168.1.20:8477" to health(public = "https://media.example.com"),
            "https://media.example.com" to health("Media"),
        )
        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":${Json.me()}}""")
        server.on("POST /me/lock", 204)
        val found = app.check("192.168.1.20")
        assertEquals(ServerEndpoint("https://media.example.com"), found.endpoint)
        assertEquals("media.example.com", found.endpoint.typed)
        assertEquals("Media", found.name)
        assertTrue(found.allowed)
        assertEquals(
            listOf(
                get("https://192.168.1.20"),
                get("https://192.168.1.20:8477"),
                get("http://192.168.1.20:8477"),
                get("https://media.example.com"),
            ),
            asked,
        )
        assertEquals("Media", app.placeName(found.endpoint.typed))
        app.signIn(found.endpoint.typed, "a@example.com", "pw")
        assertEquals("POST https://media.example.com/api/v2/auth/sign-in", asked[4])
        assertEquals("https://media.example.com", store.server)
    }

    @Test
    fun aPublicAddressThatFailsItsOwnCheckLeavesTheFoundOneAndItsOptIn() = runBlocking {
        stands("http://192.168.1.20:8477" to health(public = "https://media.example.com"))
        val found = app.check("192.168.1.20")
        assertEquals(ServerEndpoint("http://192.168.1.20:8477"), found.endpoint)
        assertFalse(found.allowed)
        val refused = runCatching { app.signIn("192.168.1.20", "a@example.com", "pw") }
        assertEquals(AppError.NotEncrypted, refused.exceptionOrNull())
        assertTrue(asked.toString(), asked.all { it.startsWith("GET ") && it.endsWith("/health") })

        asked.clear()
        stands(
            "http://192.168.1.20:8477" to health(public = "https://media.example.com"),
            "https://media.example.com" to (200 to "<html>Router</html>"),
        )
        val fresh = AppModel(store, "Pixel 9", server.http).check("192.168.1.20")
        assertEquals(ServerEndpoint("http://192.168.1.20:8477"), fresh.endpoint)
        assertEquals(get("https://media.example.com"), asked.last())
    }

    @Test
    fun onlyAnHttpsPublicAddressOfALocalServerIsMovedTo() = runBlocking {
        stands(
            "http://192.168.1.20:8477" to health(public = "http://media.example.com"),
            "http://media.example.com" to health(),
            "https://nas.local" to health(public = "https://media.example.com:8443"),
            "https://media.example.com:8443" to health(),
            "https://media.example.com" to health(public = "https://other.example.com"),
            "https://other.example.com" to health(),
        )
        assertEquals(ServerEndpoint("http://192.168.1.20:8477"), app.check("192.168.1.20").endpoint)
        assertEquals("media.example.com:8443", app.check("nas.local").endpoint.typed)
        assertEquals(
            ServerEndpoint("https://media.example.com"),
            app.check("media.example.com").endpoint,
        )
        assertFalse(asked.toString(), asked.any { "//media.example.com/" in it && "http:" in it })
        assertFalse(asked.toString(), asked.any { "other.example.com" in it })
    }

    @Test
    fun aDeviceSignedInOverPlainHttpAtHomeStaysThereWhenTheServerGainsAPublicAddress() =
        runBlocking {
            store.server = "http://192.168.1.20:8477"
            store.token = "t1"
            stands(
                "http://192.168.1.20:8477" to health(public = "https://media.example.com"),
                "https://media.example.com" to health(),
            )
            server.on("GET /me", body = Json.me())
            app.restore()
            assertEquals("http://192.168.1.20:8477", store.server)
            assertFalse(asked.toString(), asked.any { "media.example.com" in it })
        }

    @Test
    fun overTheWireALocalPlainHttpServerIsFoundAndARedirectIsNotFollowed() = runBlocking {
        val app = AppModel(store, "Pixel 9")
        val seen = Collections.synchronizedList(mutableListOf<String>())
        fun serving(answer: (com.sun.net.httpserver.HttpExchange) -> Unit) =
            HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/") {
                    seen += "${it.requestMethod} ${it.localAddress.port}${it.requestURI}"
                    answer(it)
                    it.close()
                }
                start()
            }
        val real = serving {
            val body = health().toByteArray()
            it.responseHeaders.add("Content-Type", "application/json")
            it.sendResponseHeaders(200, body.size.toLong())
            it.responseBody.write(body)
        }
        val port = real.address.port
        val redirecting = serving {
            it.responseHeaders.add("Location", "http://127.0.0.1:$port/api/v2/health")
            it.sendResponseHeaders(302, -1)
        }
        val closed = ServerSocket(0).use { it.localPort }
        try {
            val found = app.check("127.0.0.1:$port")
            assertEquals(ServerEndpoint("http://127.0.0.1:$port"), found.endpoint)
            assertFalse(found.allowed)
            assertEquals(listOf("GET $port/api/v2/health"), seen.toList())

            val away = runCatching { app.check("127.0.0.1:${redirecting.address.port}") }
            assertTrue("${away.exceptionOrNull()}", away.exceptionOrNull() is AppError.NoServer)
            assertEquals(1, seen.count { it.startsWith("GET $port") })

            val nothing = runCatching { app.check("127.0.0.1:$closed") }.exceptionOrNull()
            assertEquals(Kind.NotAnswering, (nothing as? AppError.NoServer)?.kind)
        } finally {
            real.stop(0)
            redirecting.stop(0)
        }
    }
}
