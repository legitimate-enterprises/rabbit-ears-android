package enterprises.legitimate.rabbitears.kit

import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FoundServersTest {
    private val server = FakeServer()
    private val home = FoundServer("Home Media", ServerEndpoint.of("192.168.1.20", 8477))
    private val orphan = FoundServer("Home Media (2)", ServerEndpoint.of("192.168.1.20", 50123))
    private val health =
        """{"status":"ok","version":"1.0.0","setupRequired":false,"passwordReset":false}"""

    /**
     * What stands at each endpoint: an answer, or the failure reaching it is. Nothing elsewhere.
     */
    private fun stands(vararg at: Pair<FoundServer, Any>) {
        server.respond = { request ->
            val there =
                at.toMap().entries.firstOrNull { it.key.endpoint.serves(request.url.toString()) }
            when (val answer = there?.value) {
                null -> throw ConnectException("Connection refused")
                is IOException -> throw answer
                is Pair<*, *> -> answer.first as Int to answer.second as String
                else -> 200 to answer as String
            }
        }
    }

    @Test
    fun aServerThatAnswersItsHealthIsListed() = runBlocking {
        stands(home to health)
        val servers = FoundServers(this, server.http)
        servers.found(home).join()
        assertEquals(listOf(home), servers.listed)
        assertEquals(listOf("GET /health"), server.calls.map { it.route })
    }

    @Test
    fun anAdvertisementWhoseEndpointIsRefusedOrSilentIsNotListed() = runBlocking {
        val silent = FoundServer("Attic", ServerEndpoint.of("192.168.1.30", 8477))
        stands(home to health, silent to SocketTimeoutException("timeout"))
        val servers = FoundServers(this, server.http)
        servers.found(orphan).join()
        servers.found(silent).join()
        assertTrue(servers.listed.isEmpty())
        servers.found(home).join()
        assertEquals(listOf(home), servers.listed)
    }

    @Test
    fun somethingElseAnsweringIsNotListed() = runBlocking {
        val router = FoundServer("Router", ServerEndpoint.of("192.168.1.1", 80))
        val nas = FoundServer("NAS", ServerEndpoint.of("192.168.1.2", 8477))
        val partial = FoundServer("Partial", ServerEndpoint.of("192.168.1.3", 8477))
        stands(
            router to "<html>Router</html>",
            nas to (404 to "Not Found"),
            partial to """{"status":"ok"}""",
        )
        val servers = FoundServers(this, server.http)
        listOf(router, nas, partial).map { servers.found(it) }.forEach { it.join() }
        assertTrue(servers.listed.toString(), servers.listed.isEmpty())
    }

    @Test
    fun aLostServiceTakesItsOwnChipAwayAndOneFoundAgainIsAskedAgain() = runBlocking {
        val upstairs = FoundServer("Upstairs", ServerEndpoint.of("192.168.1.21", 8477))
        stands(home to health, upstairs to health)
        val servers = FoundServers(this, server.http)
        servers.found(home).join()
        servers.found(upstairs).join()
        servers.lost("Home Media")
        assertEquals(listOf(upstairs), servers.listed)

        stands(upstairs to health)
        servers.found(home).join()
        assertEquals(listOf(upstairs), servers.listed)
        assertEquals(3, server.called("GET /health").size)

        stands(home to health, upstairs to health)
        servers.lost("Home Media")
        servers.found(home).join()
        assertEquals(listOf(upstairs, home), servers.listed)
    }

    @Test
    fun aServiceLostWhileItsProbeRunsIsNeverListed() = runBlocking {
        stands(home to health)
        val servers = FoundServers(this, server.http)
        val probe = servers.found(home)
        servers.lost("Home Media")
        probe.join()
        assertTrue(servers.listed.isEmpty())
    }

    @Test
    fun oneEndpointShowsOnceAndStaysWhileAnyServiceAtItRemains() = runBlocking {
        val again = FoundServer("Home Media (old)", home.endpoint)
        stands(home to health)
        val servers = FoundServers(this, server.http)
        servers.found(home).join()
        servers.found(again).join()
        servers.found(home).join()
        assertEquals(listOf(home), servers.listed)
        servers.lost("Home Media")
        assertEquals(listOf(again), servers.listed)
    }

    @Test
    fun aProbeSendsNoCredentialAndLeavesTheSignInAsItWas() = runBlocking {
        val store = MemoryCredentialStore()
        store.server = "https://media.example.com"
        store.token = "t1"
        val app = AppModel(store, "Pixel 9", server.http)
        stands(home to health)
        FoundServers(this, server.http).found(home).join()

        assertTrue(server.calls.all { it.route == "GET /health" && it.auth == null })
        assertEquals("https://media.example.com", store.server)
        assertEquals("t1", store.token)
        assertNull(store.serverName)
        assertFalse(store.plainHttp(home.endpoint.base))
        assertEquals("Rabbit Ears", app.placeName("192.168.1.20"))
        // The check the person's tap starts still asks the server itself.
        server.calls.clear()
        assertFalse(app.check("192.168.1.20").allowed)
        assertEquals(3, server.called("GET /health").size)
    }

    @Test
    fun overTheWireASilentAddressHoldsUpNoOtherAndIsGivenUpOnSoon() = runBlocking {
        val live =
            HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/") {
                    val body = health.toByteArray()
                    it.responseHeaders.add("Content-Type", "application/json")
                    it.sendResponseHeaders(200, body.size.toLong())
                    it.responseBody.write(body)
                    it.close()
                }
                start()
            }
        // Connections queue in its backlog and are never answered.
        val silent = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val refused = ServerSocket(0).use { it.localPort }
        try {
            val servers = FoundServers(this)
            val started = System.currentTimeMillis()
            val waiting =
                servers.found(
                    FoundServer("Silent", ServerEndpoint.of("127.0.0.1", silent.localPort)),
                )
            servers.found(FoundServer("Gone", ServerEndpoint.of("127.0.0.1", refused))).join()
            val answering = FoundServer("Live", ServerEndpoint.of("127.0.0.1", live.address.port))
            servers.found(answering).join()
            assertTrue(waiting.isActive)
            assertEquals(listOf(answering), servers.listed)
            waiting.join()
            assertEquals(listOf(answering), servers.listed)
            val took = System.currentTimeMillis() - started
            assertTrue("$took ms", took < FoundServers.PROBE_MS + 2_000)
        } finally {
            live.stop(0)
            silent.close()
        }
    }
}
