package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.kit.AppModel.Phase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The TV's side of a link: a code, a QR, a poll every 5 seconds until an adult answers. */
class DeviceLinkModelTest {
    private val server = FakeServer()
    private val store = MemoryCredentialStore()
    private val app = AppModel(store, "Living Room TV", server.http)

    private fun created(id: String = "L1", code: String = "7KQ4-MNP2") =
        """{"id":"$id","code":"$code","link":"/link?code=$code","expiresAt":"2026-12-03T10:10:00Z",""" +
            """"pollToken":"tok-1_x"}"""

    private fun poll(status: String, signIn: String? = null) =
        """{"status":"$status","expiresAt":"2026-12-03T10:10:00Z"""" +
            (signIn?.let { ""","signIn":$it""" } ?: "") +
            "}"

    private val signIn =
        """{"token":"t1","me":${Json.me()},"households":[{"id":"1","name":"A"},{"id":"2","name":"B"}]}"""

    /** Each tick lets one 5 second wait end. */
    private class Clock {
        val ticks = Channel<Unit>(Channel.UNLIMITED)
        val waits = mutableListOf<Long>()

        suspend fun sleep(ms: Long) {
            waits += ms
            ticks.receive()
        }

        fun tick() {
            ticks.trySend(Unit)
        }
    }

    private suspend fun until(what: String, done: () -> Boolean) =
        withTimeout(5_000) { while (!done()) delay(5) }

    private fun model(scope: CoroutineScope, clock: Clock) =
        DeviceLinkModel(app, "192.168.1.20", scope, clock::sleep)

    private fun pending(link: DeviceLinkModel) =
        (link.state as? DeviceLinkModel.State.Pending)?.offer

    @Test
    fun asksForACodeAsThisDeviceAndOffersItsQr() = runBlocking {
        server.on("POST /device-links", 201, created())
        val clock = Clock()
        val link = model(this, clock)
        link.start()
        until("pending") { pending(link) != null }
        val offer = pending(link)!!
        assertEquals("7KQ4-MNP2", offer.link.code)
        assertEquals(
            "https://192.168.1.20/api/v2/device-links/L1/qr?token=tok-1_x",
            offer.qrUrl,
        )
        val body = server.called("POST /device-links").single().body
        assertTrue(body, body.contains(""""platform":"android""""))
        assertTrue(body, body.contains(""""deviceName":"Living Room TV""""))
        assertNull(
            "a code request carries no token",
            server.called("POST /device-links").single().auth,
        )
        link.cancel()
    }

    @Test
    fun pollsEveryFiveSecondsUntilApprovedThenSignsInWithoutAskingWhichHousehold() = runBlocking {
        server.on("POST /device-links", 201, created())
        server.on("GET /device-links/L1", body = poll("pending"))
        val clock = Clock()
        val link = model(this, clock)
        link.start()
        until("pending") { pending(link) != null }
        assertTrue(server.called("GET /device-links/L1").isEmpty())
        clock.tick()
        until("first poll") { server.called("GET /device-links/L1").size == 1 }
        assertEquals("token=tok-1_x", server.called("GET /device-links/L1").single().query)
        assertEquals(Phase.Starting, app.phase)

        server.on("GET /device-links/L1", body = poll("approved", signIn))
        clock.tick()
        until("signed in") { app.phase == Phase.ChoosingProfile }
        assertEquals("t1", store.token)
        assertTrue(app.households.isEmpty())
        assertEquals(listOf(5_000L, 5_000L), clock.waits)
        // The loop ended: another tick polls nothing.
        clock.tick()
        delay(50)
        assertEquals(2, server.called("GET /device-links/L1").size)
    }

    @Test
    fun deniedStopsPolling() = runBlocking {
        server.on("POST /device-links", 201, created())
        server.on("GET /device-links/L1", body = poll("denied"))
        val clock = Clock()
        val link = model(this, clock)
        link.start()
        until("pending") { pending(link) != null }
        clock.tick()
        until("denied") { link.state == DeviceLinkModel.State.Denied }
        clock.tick()
        delay(50)
        assertEquals(1, server.called("GET /device-links/L1").size)
        assertEquals(Phase.Starting, app.phase)
    }

    @Test
    fun aPollThe404sIsExpired() = runBlocking {
        server.on("POST /device-links", 201, created())
        server.error("GET /device-links/L1", 404, "not_found")
        val clock = Clock()
        val link = model(this, clock)
        link.start()
        until("pending") { pending(link) != null }
        clock.tick()
        until("expired") { link.state == DeviceLinkModel.State.Expired }
    }

    @Test
    fun aServerErrorWhilePollingKeepsWaiting() = runBlocking {
        server.on("POST /device-links", 201, created())
        server.on("GET /device-links/L1", 503, "")
        val clock = Clock()
        val link = model(this, clock)
        link.start()
        until("pending") { pending(link) != null }
        clock.tick()
        until("first poll") { server.called("GET /device-links/L1").size == 1 }
        assertTrue(pending(link) != null)
        server.on("GET /device-links/L1", body = poll("denied"))
        clock.tick()
        until("denied") { link.state == DeviceLinkModel.State.Denied }
    }

    @Test
    fun anUnreachableServerWhilePollingKeepsWaiting() = runBlocking {
        server.on("POST /device-links", 201, created())
        val clock = Clock()
        val link = model(this, clock)
        link.start()
        until("pending") { pending(link) != null }
        server.respond = { throw java.net.ConnectException("refused") }
        clock.tick()
        until("first poll") { server.called("GET /device-links/L1").size == 1 }
        server.respond = { null }
        server.on("GET /device-links/L1", body = poll("denied"))
        clock.tick()
        until("denied") { link.state == DeviceLinkModel.State.Denied }
    }

    @Test
    fun anApprovalTheDeviceCannotKeepIsFailedWithThatErrorAndStopsPolling() = runBlocking {
        val forgetful =
            object : CredentialStore by MemoryCredentialStore() {
                override var token: String?
                    get() = null
                    set(_) {}
            }
        val app = AppModel(forgetful, "Living Room TV", server.http)
        server.on("POST /device-links", 201, created())
        server.on("GET /device-links/L1", body = poll("approved", signIn))
        server.on("POST /auth/sign-out", 204)
        val clock = Clock()
        val link = DeviceLinkModel(app, "192.168.1.20", this, clock::sleep)
        link.start()
        until("pending") { pending(link) != null }
        clock.tick()
        until("failed") { link.state is DeviceLinkModel.State.Failed }
        assertEquals(
            AppError.TokenNotKept.message,
            (link.state as DeviceLinkModel.State.Failed).message,
        )
        clock.tick()
        delay(50)
        assertEquals(1, server.called("GET /device-links/L1").size)
    }

    @Test
    fun anApprovalWhoseSignInNamesAnotherKeyIsFailedWithThatErrorAndStopsPolling() = runBlocking {
        val other = TlsServer.FIXTURE_PINS.getValue("rsa2048")
        val me =
            Json.me().dropLast(1) +
                ""","serverKey":{"serverId":"${PinnedTrustTest.SERVER_ID}","spkiSha256":"$other","certificate":"PEM"}}"""
        TlsServer("p384").use { tls ->
            tls.routes["GET /health"] = 200 to PinnedTrustTest.HEALTH
            tls.routes["POST /device-links"] = 201 to created()
            tls.routes["GET /device-links/L1"] =
                200 to poll("approved", """{"token":"t1","me":$me}""")
            val clock = Clock()
            val link =
                DeviceLinkModel(AppModel(store, "TV"), "127.0.0.1:${tls.port}", this, clock::sleep)
            link.start()
            until("pending") { pending(link) != null }
            clock.tick()
            until("failed") { link.state is DeviceLinkModel.State.Failed }
            assertEquals(
                AppError.KeyMismatch.message,
                (link.state as DeviceLinkModel.State.Failed).message,
            )
            assertNull(store.token)
            clock.tick()
            delay(50)
            assertEquals(1, tls.seen.count { it.startsWith("GET /device-links/L1") })
        }
    }

    @Test
    fun cancelStopsPolling() = runBlocking {
        server.on("POST /device-links", 201, created())
        server.on("GET /device-links/L1", body = poll("pending"))
        val clock = Clock()
        val link = model(this, clock)
        link.start()
        until("pending") { pending(link) != null }
        link.cancel()
        clock.tick()
        delay(50)
        assertTrue(server.called("GET /device-links/L1").isEmpty())
    }

    @Test
    fun aNewCodeReplacesTheOldAndOnlyItIsPolled() = runBlocking {
        server.on("POST /device-links", 201, created("L1", "AAAA-AAAA"))
        server.on("GET /device-links/L1", body = poll("pending"))
        server.on("GET /device-links/L2", body = poll("pending"))
        val clock = Clock()
        val link = model(this, clock)
        link.start()
        until("first") { pending(link)?.link?.id == "L1" }
        server.on("POST /device-links", 201, created("L2", "BBBB-BBBB"))
        link.newCode()
        until("second") { pending(link)?.link?.id == "L2" }
        clock.tick()
        until("polled") { server.called("GET /device-links/L2").isNotEmpty() }
        assertTrue(server.called("GET /device-links/L1").isEmpty())
        assertEquals("BBBB-BBBB", pending(link)!!.link.code)
        link.cancel()
    }

    @Test
    fun tooManyPendingCodesIsFailedWithAMessage() = runBlocking {
        server.on(
            "POST /device-links",
            429,
            """{"code":"too_many_requests","message":"Too many."}""",
        )
        val link = model(this, Clock())
        link.start()
        until("failed") { link.state is DeviceLinkModel.State.Failed }
        assertEquals(
            "Too many attempts. Try again in 1 minute.",
            (link.state as DeviceLinkModel.State.Failed).message,
        )
    }

    @Test
    fun rememberProfileIsOffByDefaultOnlyWhenTheAppSaysSo() = runBlocking {
        suspend fun signedInMemory(
            remembering: Boolean?,
            store: MemoryCredentialStore,
        ): ProfileMemory {
            val server = FakeServer()
            server.on("POST /auth/sign-in", 201, """{"token":"t1","me":${Json.me()}}""")
            val app =
                if (remembering == null) AppModel(store, "TV", server.http)
                else AppModel(store, "TV", server.http, rememberProfileByDefault = remembering)
            app.signIn("192.168.1.20", "a@example.com", "pw")
            return app.profileMemory
        }
        assertEquals(ProfileMemory(true, true), signedInMemory(null, MemoryCredentialStore()))
        assertEquals(ProfileMemory(false, false), signedInMemory(false, MemoryCredentialStore()))
        val chosen = MemoryCredentialStore()
        chosen.setProfileMemory("https://192.168.1.20/1", ProfileMemory(true, false))
        assertEquals(ProfileMemory(true, false), signedInMemory(false, chosen))
    }
}
