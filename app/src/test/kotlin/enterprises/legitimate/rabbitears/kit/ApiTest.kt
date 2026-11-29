package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.ItemKind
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
}
