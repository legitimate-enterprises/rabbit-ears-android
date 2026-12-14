package enterprises.legitimate.rabbitears.kit

import com.sun.net.httpserver.HttpServer
import enterprises.legitimate.rabbitears.api.models.ItemKind
import java.net.InetSocketAddress
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiTest {
    @Test
    fun readsAnAddressStoredOrGivenByAServer() {
        assertEquals(
            "http://media.example.com:9000",
            ServerEndpoint.parse(" HTTP://Media.Example.com:9000 ")?.base,
        )
        assertEquals(
            "https://media.example.com",
            ServerEndpoint.parse("https://media.example.com/join/AB")?.base,
        )
        assertEquals(
            "http://192.168.1.4:8477",
            ServerEndpoint.parse("http://192.168.1.4:8477")?.base,
        )
        assertNull(ServerEndpoint.parse(""))
        assertNull(ServerEndpoint.parse("media.example.com"))
        assertNull(ServerEndpoint.parse("ftp://media.example.com"))
        assertNull(ServerEndpoint.parse("https://media example.com"))
    }

    @Test
    fun knowsAddressesOnlyALocalNetworkReaches() {
        for (local in
            listOf(
                "192.168.1.4",
                "10.0.0.2",
                "172.20.1.1",
                "nas.local",
                "localhost",
                "[fd00::1]",
            )) assertTrue(local, ServerAddress.parse(local)!!.https.isLocalNetwork)
        for (away in
            listOf(
                "media.example.com",
                "172.40.1.1",
                "8.8.8.8",
                "10.0.0.1.example.com",
            )) assertFalse(
            away,
            ServerAddress.parse(away)!!.https.isLocalNetwork,
        )
    }

    @Test
    fun sendsTheDeviceTokenAndDecodesTheAnswer() {
        val server = FakeServer()
        server.on("GET /items", body = Json.page(Json.item("7", "movie", "Flow", runtime = 85)))
        val page = server.api("secret").items.listItems(kind = ItemKind.movie)
        assertEquals("Flow", page.items.single().metadata?.title)
        assertEquals(ItemKind.movie, page.items.single().kind)
        assertEquals("Bearer secret", server.calls.single().auth)
        assertTrue(server.calls.single().query!!.contains("kind=movie"))
    }

    @Test
    fun turnsErrorAnswersIntoApiErrors() {
        val server = FakeServer()
        server.error("GET /me", 401, "unauthorized", "Sign in again.")
        val error = ApiError.from(runCatching { server.api().auth.getMe() }.exceptionOrNull()!!)
        assertEquals(401, error?.status)
        assertEquals("unauthorized", error?.code)
        assertEquals("Sign in again.", error?.message)

        server.on("GET /items", 500, "oops")
        val broken =
            ApiError.from(runCatching { server.api().items.listItems() }.exceptionOrNull()!!)
        assertEquals(500, broken?.status)
        assertEquals("internal", broken?.code)
    }

    @Test
    fun namesTheModelWithItsMakerOnce() {
        assertEquals("Google Pixel 9", Api.deviceModel("Google", "Pixel 9"))
        assertEquals("samsung SM-S918B", Api.deviceModel("samsung", "SM-S918B"))
        assertEquals("OnePlus 12", Api.deviceModel("OnePlus", "OnePlus 12"))
        assertEquals("Motorola edge 50", Api.deviceModel("motorola", "Motorola edge 50"))
    }

    @Test
    fun everyRequestNamesTheAppVersionAndTheDeviceModel() {
        Api.clientHeaders = Api.identity("1.0.42", "Google Pixel 9")
        try {
            val server = FakeServer(Api.shared)
            server.on("GET /items", body = Json.page())
            server.on("GET /artwork/abc.jpg", body = "")
            server.api("secret").items.listItems()
            server.api(null).system.getHealth()
            server.api("secret").bytes("/api/v2/artwork/abc.jpg")
            assertEquals(3, server.calls.size)
            for (call in server.calls) {
                assertEquals(call.route, "1.0.42", call.headers["X-Client-Version"])
                assertEquals(call.route, "Google Pixel 9", call.headers["X-Device-Model"])
            }
        } finally {
            Api.clientHeaders = emptyMap()
        }
    }

    @Test
    fun theTokenGoesOnlyToTheSignedInServersOwnOrigin() {
        val api = Api(ServerEndpoint("https://media.example.com"), "secret")
        val bearer = mapOf("Authorization" to "Bearer secret")
        assertEquals(bearer, api.authorization("https://media.example.com/api/v2/artwork/a.jpg"))
        assertEquals(bearer, api.authorization("HTTPS://Media.Example.com:443/a.jpg"))
        for (other in
            listOf(
                "https://attacker.example/x",
                "http://media.example.com/a.jpg",
                "https://media.example.com:8443/a.jpg",
                "https://media.example.com.attacker.example/a.jpg",
                "file:///data/a.jpg",
                "not a url",
            )) assertEquals(other, emptyMap<String, String>(), api.authorization(other))
        val local = Api(ServerEndpoint("http://192.168.1.4:8477"), "secret")
        assertEquals(bearer, local.authorization("http://192.168.1.4:8477/a.jpg"))
        assertEquals(emptyMap<String, String>(), local.authorization("http://192.168.1.4/a.jpg"))
        assertEquals(
            emptyMap<String, String>(),
            Api(ServerEndpoint("https://media.example.com"), null)
                .authorization("https://media.example.com/a.jpg"),
        )
    }

    /** The Authorization header [api]'s own client sends to [url], read at the wire's last hop. */
    private fun bearerSentTo(api: Api, url: String): String? {
        var sent: String? = null
        api.http
            .newBuilder()
            .addInterceptor { chain ->
                sent = chain.request().header("Authorization")
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(204)
                    .message("")
                    .body(ByteArray(0).toResponseBody())
                    .build()
            }
            .build()
            .newCall(Request.Builder().url(url).build())
            .execute()
            .close()
        return sent
    }

    @Test
    fun theClientSendsTheTokenOnlyToTheServersOwnOrigin() {
        val api = Api(ServerEndpoint("https://media.example.com"), "secret")
        assertEquals("Bearer secret", bearerSentTo(api, "https://media.example.com/api/v2/a.jpg"))
        assertEquals("Bearer secret", bearerSentTo(api, "HTTPS://Media.Example.com:443/a.jpg"))
        for (other in
            listOf(
                "https://gravatar.com/avatar/0bc83cb571cd1c50ba6f3e8a78ef1346?d=404",
                "https://image.tmdb.org/t/p/w500/poster.jpg",
                "http://media.example.com/a.jpg",
                "https://media.example.com:8443/a.jpg",
                "https://media.example.com.attacker.example/a.jpg",
            )) assertNull(other, bearerSentTo(api, other))
        val local = Api(ServerEndpoint("http://192.168.1.4:8477"), "secret")
        assertEquals("Bearer secret", bearerSentTo(local, "http://192.168.1.4:8477/a.jpg"))
        assertNull(bearerSentTo(local, "http://192.168.1.4/a.jpg"))
        val signedOut = Api(ServerEndpoint("https://media.example.com"), null)
        assertNull(bearerSentTo(signedOut, "https://media.example.com/a.jpg"))
    }

    /** OkHttp drops Authorization when following a redirect to another origin; pinned here. */
    @Test
    fun aRedirectFromTheServerToAnotherHostCarriesNoToken() {
        val elsewhere = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var seen: String? = "unset"
        elsewhere.createContext("/x") { exchange ->
            seen = exchange.requestHeaders.getFirst("Authorization")
            exchange.sendResponseHeaders(204, -1)
            exchange.close()
        }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var own: String? = null
        server.createContext("/a") { exchange ->
            own = exchange.requestHeaders.getFirst("Authorization")
            exchange.responseHeaders.add(
                "Location",
                "http://127.0.0.1:${elsewhere.address.port}/x",
            )
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        elsewhere.start()
        server.start()
        try {
            val api = Api(ServerEndpoint("http://127.0.0.1:${server.address.port}"), "secret")
            api.http
                .newCall(
                    Request.Builder().url("http://127.0.0.1:${server.address.port}/a").build(),
                )
                .execute()
                .close()
            assertEquals("Bearer secret", own)
            assertNull(seen)
        } finally {
            server.stop(0)
            elsewhere.stop(0)
        }
    }
}
