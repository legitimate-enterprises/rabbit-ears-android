package enterprises.legitimate.rabbitears.kit

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerRouteTest {
    private val server = FakeServer()
    private val asked = mutableListOf<String>()
    private val id = PinnedTrustTest.SERVER_ID
    private val pin = TlsServer.FIXTURE_PINS.getValue("p384")
    private val old = ServerEndpoint("http://192.168.1.20:8477")
    private val new = ServerEndpoint("http://192.168.1.31:8477")

    /** Health at each origin answers with that server id; any other origin refuses. */
    private fun answering(vararg at: Pair<String, String>) {
        server.respond = { request ->
            val origin = request.url.toString().substringBefore("/api/")
            synchronized(asked) { asked += "${request.method} ${request.url}" }
            val serverId = at.toMap()[origin] ?: throw ConnectException("Connection refused")
            if (request.url.encodedPath.endsWith("/health"))
                200 to
                    """{"status":"ok","version":"0.40.0","setupRequired":false,""" +
                        """"passwordReset":false,"serverId":"$serverId"}"""
            else null
        }
    }

    private val browses = AtomicInteger()
    private var found = listOf<FoundServer>()
    private val browser = Browser { _, report ->
        browses.incrementAndGet()
        found.forEach(report)
        val stop: () -> Unit = {}
        stop
    }
    private var now = 0L
    private var kept: ServerEndpoint? = null

    private fun route(key: ServerEndpoint = old) =
        ServerRoute(
                key,
                serverId = id,
                pin = pin,
                rediscovery = Rediscovery(browser, server.http, windowMs = 1_000),
                moved = { kept = it },
                clock = { now },
            )
            .also { ServerRoute.current = it }

    @After
    fun tearDown() {
        ServerRoute.current = null
    }

    private fun me(key: ServerEndpoint = old) = Api(key, "t1", server.http)

    @Test
    fun aPinnedLanSessionSendsItsTokenOverTlsAtItsAddress() = runBlocking {
        route()
        answering("https://192.168.1.20:8477" to id)
        me().call { system.getHealth() }
        assertEquals(listOf("GET https://192.168.1.20:8477/api/v2/health"), asked)
        assertEquals("http://192.168.1.20:8477/s/1", old.resolveStream("/s/1"))
    }

    @Test
    fun anUnreachableLanServerIsFoundByIdAndItsNewAddressKept() = runBlocking {
        route()
        found =
            listOf(
                FoundServer("Other", ServerEndpoint("http://192.168.1.40:8477"), "someone-else"),
                FoundServer("Den", new, id),
            )
        answering("https://192.168.1.31:8477" to id, "https://192.168.1.40:8477" to id)
        val health = me().call { system.getHealth() }
        assertEquals(id, health.serverId)
        assertEquals(new, kept)
        assertEquals(new, ServerRoute.current?.at)
        assertFalse(
            "a candidate advertising another id is never asked",
            asked.any { "192.168.1.40" in it },
        )
        assertEquals("GET https://192.168.1.31:8477/api/v2/health", asked.last())
        assertEquals("http://192.168.1.31:8477/s/1", old.resolveStream("/s/1"))
    }

    @Test
    fun aCandidateWithoutAnIdMustAnswerHealthAsTheServer() = runBlocking {
        route()
        val broadcast = FoundServer.fromReply("RABBIT-EARS SERVER 1 8477 Den", "192.168.1.31")!!
        assertNull(broadcast.id)
        found = listOf(broadcast)
        answering("https://192.168.1.31:8477" to "another-server")
        assertTrue(runCatching { me().call { system.getHealth() } }.isFailure)
        assertNull(kept)
        assertEquals(old, ServerRoute.current?.at)

        now += ServerRoute.RETRY_MS
        answering("https://192.168.1.31:8477" to id)
        me().call { system.getHealth() }
        assertEquals(new, kept)
    }

    @Test
    fun aTimedOutRequestIsSentAgainOnlyWhenItIsSafeToRepeat() = runBlocking {
        found = listOf(FoundServer("Den", new, id))
        answering("https://192.168.1.31:8477" to id)
        val elsewhere = server.respond
        server.respond = { request ->
            if (request.url.host != "192.168.1.20") elsewhere(request)
            else {
                synchronized(asked) { asked += "${request.method} ${request.url}" }
                throw SocketTimeoutException("timeout")
            }
        }
        server.on("POST /me/lock", 204)

        route()
        assertTrue(runCatching { me().call { profiles.lockDevice() } }.isFailure)
        assertEquals("rediscovered all the same", new, ServerRoute.current?.at)
        assertEquals(1, asked.count { it.startsWith("POST") })

        route()
        me().call { system.getHealth() }
        assertEquals("GET https://192.168.1.31:8477/api/v2/health", asked.last())
    }

    @Test
    fun anAnswerOfAnyStatusIsNoTrigger() = runBlocking {
        route()
        found = listOf(FoundServer("Den", new, id))
        answering("https://192.168.1.20:8477" to id, "https://192.168.1.31:8477" to id)
        server.error("GET /me", 500, "internal")
        assertTrue(runCatching { me().call { auth.getMe() } }.isFailure)
        assertEquals(0, browses.get())
    }

    @Test
    fun whatTriggersRediscovery() {
        assertTrue(ServerRoute.triggers(ConnectException("refused")))
        assertTrue(ServerRoute.triggers(SocketTimeoutException("connect timed out")))
        assertTrue(ServerRoute.triggers(UnknownHostException("nas.local")))
        assertTrue(
            ServerRoute.triggers(
                SSLHandshakeException("x").apply { initCause(PinMismatch("h", 1)) },
            ),
        )
        assertFalse(ServerRoute.triggers(SSLHandshakeException("protocol")))
        assertFalse(ServerRoute.triggers(ApiError(500, "internal", "no")))
    }

    @Test
    fun aPublicServerUsesItsLanAddressForNowAndGoesBackOnceThePublicOneAnswers() = runBlocking {
        val public = ServerEndpoint("https://media.example.com")
        route(public)
        found = listOf(FoundServer("Den", new, id))
        answering("https://192.168.1.31:8477" to id)
        me(public).call { system.getHealth() }
        assertNull("the public address stays stored", kept)
        assertEquals(new, ServerRoute.current?.at)
        assertEquals("GET https://192.168.1.31:8477/api/v2/health", asked.last())

        assertFalse(ServerRoute.current!!.returnToStored(server.http))
        answering(
            "https://media.example.com" to "another-server",
            "https://192.168.1.31:8477" to id,
        )
        assertFalse(ServerRoute.current!!.returnToStored(server.http))
        answering("https://media.example.com" to id)
        assertTrue(ServerRoute.current!!.returnToStored(server.http))
        assertEquals(public, ServerRoute.current?.at)
    }

    @Test
    fun rediscoveryNeverRunsBesideItselfNorLoops() {
        route()
        answering()
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        found = emptyList()
        val held = Browser { _, _ ->
            browses.incrementAndGet()
            inside.countDown()
            release.await()
            val stop: () -> Unit = {}
            stop
        }
        ServerRoute.current =
            ServerRoute(
                old,
                serverId = id,
                pin = pin,
                rediscovery = Rediscovery(held, server.http, 200),
                clock = { now },
            )
        val failures = AtomicInteger()
        val requests =
            List(5) {
                thread {
                    runBlocking {
                        if (runCatching { me().call { system.getHealth() } }.isFailure)
                            failures.incrementAndGet()
                    }
                }
            }
        inside.await()
        Thread.sleep(200)
        release.countDown()
        requests.forEach { it.join() }
        assertEquals(5, failures.get())
        assertEquals(1, browses.get())

        // Straight after one that found nothing, the next trigger fails at once.
        assertTrue(runBlocking { runCatching { me().call { system.getHealth() } } }.isFailure)
        assertEquals(1, browses.get())
        now += ServerRoute.RETRY_MS
        assertTrue(runBlocking { runCatching { me().call { system.getHealth() } } }.isFailure)
        assertEquals(2, browses.get())
    }

    @Test
    fun aBroadcastReplyIsReadAsTheServerFormatsIt() {
        assertEquals(
            FoundServer("Den TV", ServerEndpoint("http://192.168.1.31:9000")),
            FoundServer.fromReply("RABBIT-EARS SERVER 1 9000 Den TV", "192.168.1.31"),
        )
        assertEquals("", FoundServer.fromReply("RABBIT-EARS SERVER 1 8477", "10.0.0.2")?.name)
        assertNull(FoundServer.fromReply("RABBIT-EARS DISCOVER 1", "10.0.0.2"))
        assertNull(FoundServer.fromReply("RABBIT-EARS SERVER 1 99999", "10.0.0.2"))
    }
}
