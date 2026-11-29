package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.kit.ClientErrors.Outcome
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClientErrorsTest {
    private val server = FakeServer()
    private val file = File(Files.createTempDirectory("client-errors").toFile(), "queue.json")
    private val scope = CoroutineScope(Job())
    private var clock = 1_764_340_000_000L
    private var signedIn = true

    private fun errors(file: File = this.file) =
        ClientErrors(file, "1.0.42", "Android 16", { signedIn }, scope) { clock }

    private val errors = errors()

    @After
    fun reset() {
        ClientErrors.shared = null
        scope.cancel()
    }

    private fun bodies() =
        server.called("POST /client-errors").map {
            kotlinx.serialization.json.Json.parseToJsonElement(it.body).jsonObject
        }

    private fun JsonObject.entries() = getValue("entries").jsonArray.map { it.jsonObject }

    private fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.content

    @Test
    fun aKnownErrorIsSentAsTheServerSpecifiesTheBatch() = runBlocking {
        errors.report("details", "The title has no file.", "getItem answered 409")
        server.on("POST /client-errors", 204)
        errors.flush(server.api())
        val body = bodies().single()
        assertEquals("1.0.42", body.text("appVersion"))
        assertEquals("Android 16", body.text("osVersion"))
        val entry = body.entries().single()
        assertEquals(setOf("id", "at", "message", "context", "detail"), entry.keys)
        assertEquals("details", entry.text("context"))
        assertEquals("The title has no file.", entry.text("message"))
        assertEquals("getItem answered 409", entry.text("detail"))
        assertEquals("2025-11-28T14:26:40Z", entry.text("at"))
        assertEquals("Bearer tok", server.calls.single().auth)
        assertTrue("sent entries leave the queue", errors.entries.isEmpty())
    }

    @Test
    fun idsAreUuidV7OfTheirMoment() {
        val ids = List(50) { ClientErrors.uuid7(clock) }
        assertEquals(50, ids.toSet().size)
        for (id in ids) {
            val uuid = UUID.fromString(id)
            assertEquals(7, uuid.version())
            assertEquals(2, uuid.variant())
            assertEquals(clock, uuid.mostSignificantBits ushr 16)
            assertEquals(id, id.lowercase())
        }
    }

    @Test
    fun anErrorKeepsItsIdWhenSentAgain() = runBlocking {
        errors.report("home", "Something broke")
        server.on("POST /client-errors", 503)
        errors.flush(server.api())
        clock += 60_000
        server.on("POST /client-errors", 204)
        errors.flush(server.api())
        val (first, again) = bodies().map { it.entries().single().text("id") }
        assertEquals(first, again)
    }

    @Test
    fun theSameContextAndMessageIsTakenOncePerLaunch() {
        errors.report("home", "Something broke", "one")
        errors.report("home", "Something broke", "two")
        errors.report("details", "Something broke")
        errors.report("home", "Something else broke")
        assertEquals(3, errors.entries.size)
        assertEquals("one", errors.entries.first().detail)
        val relaunched = errors()
        relaunched.report("home", "Something broke")
        assertEquals(4, relaunched.entries.size)
    }

    @Test
    fun takesAtMostFiftyAnHourAcrossLaunches() {
        repeat(40) { errors.report("home", "error $it") }
        val relaunched = errors()
        repeat(40) { relaunched.report("home", "later $it") }
        assertEquals(ClientErrors.PER_HOUR, relaunched.entries.size)
        clock += 60 * 60 * 1000
        relaunched.report("home", "an hour on")
        assertEquals(ClientErrors.PER_HOUR + 1, relaunched.entries.size)
    }

    @Test
    fun theQueueDropsItsOldestPastItsBound() {
        repeat(3) { hour ->
            repeat(ClientErrors.PER_HOUR) { errors.report("home", "error $hour.$it") }
            clock += 60 * 60 * 1000
        }
        assertEquals(ClientErrors.KEPT, errors.entries.size)
        assertEquals("error 1.0", errors.entries.first().message)
        assertEquals("error 2.49", errors.entries.last().message)
    }

    @Test
    fun aBatchCarriesAtMostTwentyFiveAndTheRestFollow() = runBlocking {
        repeat(30) { errors.report("home", "error $it") }
        server.on("POST /client-errors", 204)
        errors.flush(server.api())
        assertEquals(listOf(25, 5), bodies().map { it.entries().size })
        assertEquals("error 0", bodies().first().entries().first().text("message"))
        assertTrue(errors.entries.isEmpty())
    }

    @Test
    fun boundsCountCodePoints() {
        val face = "😀"
        errors.report(face.repeat(101), face.repeat(1001), face.repeat(4001))
        val entry = errors.entries.single()
        assertEquals(100, entry.context.codePointCount(0, entry.context.length))
        assertEquals(1000, entry.message.codePointCount(0, entry.message.length))
        assertEquals(4000, entry.detail!!.codePointCount(0, entry.detail!!.length))
        assertEquals(face.repeat(1000), entry.message)
        assertEquals("ab", ClientErrors.bounded("ab", 2))
        assertEquals("a", ClientErrors.bounded("a$face", 1))
    }

    @Test
    fun anEmptyMessageOrContextStillMeetsTheMinimum() {
        errors.report("", "", "")
        val entry = errors.entries.single()
        assertTrue(entry.message.isNotEmpty())
        assertTrue(entry.context.isNotEmpty())
        assertNull(entry.detail)
    }

    @Test
    fun theScrubberTakesCredentialsOutOfUrls() {
        assertEquals(
            "GET https://media.example.com/api/v2/items failed",
            ClientErrors.scrub(
                "GET https://ada:secret@media.example.com/api/v2/items?token=abc&x=1#top failed",
            ),
        )
        assertEquals(
            "at http://192.168.1.4:8477/health.",
            ClientErrors.scrub("at http://192.168.1.4:8477/health?k=v."),
        )
    }

    @Test
    fun theScrubberDropsTokensAndEmailAddresses() {
        val token = "Zq3kP9xW2mN7vB4cR8tY1uI6oL5aS0dF2gH4jK7lQ9e"
        assertEquals(
            "Authorization: Bearer [redacted]",
            ClientErrors.scrub("Authorization: Bearer $token"),
        )
        assertEquals("token [redacted] refused", ClientErrors.scrub("token $token refused"))
        assertEquals(
            "/api/v2/streams/[redacted]/index",
            ClientErrors.scrub("/api/v2/streams/0123456789abcdef0123456789abcdef/index"),
        )
        assertEquals(
            "no account for [email] here",
            ClientErrors.scrub("no account for ada.l+tv@example.co.uk here"),
        )
        val id = "0195f2a4-7b1c-7d2e-8f3a-123456789abc"
        val trace =
            "at enterprises.legitimate.rabbitears.api.apis.PlaylistsApi.listPlaylistEntriesWithHttpInfo"
        assertEquals("item $id; $trace", ClientErrors.scrub("item $id; $trace"))
    }

    @Test
    fun whatIsQueuedIsScrubbed() {
        errors.report("home", "sent to a@b.example", "Bearer abc.def")
        assertEquals("sent to [email]", errors.entries.single().message)
        assertEquals("Bearer [redacted]", errors.entries.single().detail)
    }

    @Test
    fun anAnswerKeepsDropsOrDelaysTheBatch() {
        assertEquals(Outcome.Sent, ClientErrors.outcome(204))
        assertEquals(Outcome.Dropped, ClientErrors.outcome(400))
        assertEquals(Outcome.Dropped, ClientErrors.outcome(413))
        assertEquals(Outcome.Delayed, ClientErrors.outcome(429))
        assertEquals(Outcome.Kept, ClientErrors.outcome(500))
        assertEquals(Outcome.Kept, ClientErrors.outcome(503))
        assertEquals(Outcome.Kept, ClientErrors.outcome(null))
    }

    @Test
    fun aRefusedBatchIsDropped() = runBlocking {
        for (status in listOf(400, 413)) {
            errors.report("home", "error $status")
            server.on("POST /client-errors", status, """{"code":"bad_request","message":"x"}""")
            errors.flush(server.api())
            assertTrue("$status", errors.entries.isEmpty())
        }
    }

    @Test
    fun aServerErrorOrNoNetworkKeepsTheBatch() = runBlocking {
        errors.report("home", "Something broke")
        server.on("POST /client-errors", 502)
        errors.flush(server.api())
        assertEquals(1, errors.entries.size)
        server.respond = { throw IOException("no route") }
        errors.flush(server.api())
        assertEquals(1, errors.entries.size)
    }

    @Test
    fun tooManyRequestsWaitsForRetryAfter() = runBlocking {
        errors.report("home", "Something broke")
        server.error("POST /client-errors", 429, "too_many_requests")
        val retrying =
            server.http
                .newBuilder()
                .apply {
                    interceptors().add(0) {
                        it.proceed(it.request()).newBuilder().header("Retry-After", "120").build()
                    }
                }
                .build()
        errors.flush(Api(ServerEndpoint("http://media.example.com:8477"), "tok", retrying))
        assertEquals(1, errors.entries.size)
        assertFalse(errors.due)
        clock += 119_000
        assertFalse(errors.due)
        clock += 2_000
        assertTrue(errors.due)
    }

    @Test
    fun theQueueOutlastsALaunch() {
        errors.report("home", "Something broke", "trace")
        val reopened = errors()
        assertEquals(errors.entries, reopened.entries)
        assertEquals("trace", reopened.entries.single().detail)
    }

    @Test
    fun nothingIsTakenBeforeSignIn() {
        signedIn = false
        errors.report("home", "Something broke")
        assertTrue(errors.entries.isEmpty())
        signedIn = true
        errors.report("home", "Something broke")
        assertEquals(1, errors.entries.size)
    }

    @Test
    fun signingOutClearsTheQueue() = runBlocking {
        ClientErrors.shared = errors
        val store = MemoryCredentialStore()
        val app = AppModel(store, "Pixel 9", server.http)
        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":${Json.me()}}""")
        server.on("POST /me/lock", 204)
        app.signIn("192.168.1.20", "a@example.com", "pw")
        errors.report("home", "Something broke")
        server.on("POST /auth/sign-out", 204)
        app.signOut()
        assertTrue(errors.entries.isEmpty())
        assertTrue(errors().entries.isEmpty())
    }

    @Test
    fun anUncaughtExceptionIsQueuedThenHandedOn() {
        val original = Thread.getDefaultUncaughtExceptionHandler()
        var queuedFirst: Boolean? = null
        Thread.setDefaultUncaughtExceptionHandler { _, _ ->
            queuedFirst = errors().entries.isNotEmpty()
        }
        try {
            errors.install()
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(
                Thread.currentThread(),
                IllegalStateException("boom"),
            )
            assertEquals(true, queuedFirst)
            val entry = errors.entries.single()
            assertEquals("uncaught", entry.context)
            assertEquals("IllegalStateException: boom", entry.message)
            assertTrue(entry.detail!!.contains("ClientErrorsTest"))
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original)
        }
    }

    @Test
    fun aResponseTheAppCannotDecodeIsReportedWithItsOperation() = runBlocking {
        ClientErrors.shared = errors
        server.on("GET /me", body = """{"account":{}}""")
        runCatching { server.api().call { auth.getMe() } }
        val entry = errors.entries.single()
        assertEquals("getMe", entry.context)
        assertTrue(entry.message, entry.message.startsWith("MissingFieldException: "))
        val again = runCatching { server.api().call { auth.getMe() } }.exceptionOrNull()!!
        assertEquals("Something went wrong.", AppError.from(again).message)
        assertEquals("shown as well, it is still taken once", 1, errors.entries.size)
    }

    @Test
    fun noSignInFailureIsReported() = runBlocking {
        ClientErrors.shared = errors
        server.on("GET /me", body = """{"account":{}}""")
        runCatching { server.api(token = null).call { auth.getMe() } }
        assertTrue(errors.entries.isEmpty())
    }

    @Test
    fun anUnexpectedRefusalShownToThePersonIsReported() = runBlocking {
        ClientErrors.shared = errors
        server.error("GET /items/9", 404, "not_found", "the item does not exist")
        val error = runCatching { server.api().call { items.getItem("9") } }.exceptionOrNull()!!
        assertTrue("an anticipated refusal is not reported", errors.entries.isEmpty())
        assertEquals("the item does not exist", AppError.from(error).message)
        val entry = errors.entries.single()
        assertEquals("getItem", entry.context)
        assertEquals("404 not_found: the item does not exist", entry.message)
    }

    @Test
    fun anInternalErrorShownAsSomethingWentWrongIsReported() {
        ClientErrors.shared = errors
        assertEquals(
            "Something went wrong.",
            AppError.from(IllegalStateException("no row")).message,
        )
        val entry = errors.entries.single()
        assertEquals("ClientErrorsTest", entry.context)
        assertEquals("IllegalStateException: no row", entry.message)
    }

    @Test
    fun expectedFailuresAreNotReported() = runBlocking {
        ClientErrors.shared = errors
        val api = server.api()
        suspend fun shown(route: String, status: Int, body: String) {
            server.on(route, status, body)
            AppError.from(runCatching { api.call { auth.getMe() } }.exceptionOrNull()!!)
        }
        shown("GET /me", 401, """{"code":"unauthorized","message":"x"}""")
        shown("GET /me", 403, """{"code":"device_locked","message":"x"}""")
        shown("GET /me", 403, """{"code":"pin_required","message":"x"}""")
        shown("GET /me", 429, """{"code":"too_many_requests","message":"x"}""")
        shown(
            "GET /me",
            400,
            """{"code":"bad_request","message":"x","fields":[{"field":"name","message":"y"}]}""",
        )
        shown("GET /me", 500, """{"code":"internal","message":"x"}""")
        shown("GET /me", 503, "")
        server.respond = { throw IOException("timeout") }
        AppError.from(runCatching { api.call { auth.getMe() } }.exceptionOrNull()!!)
        AppError.from(kotlinx.coroutines.CancellationException("left"))
        AppError.from(AppError.WrongPin)
        assertTrue(errors.entries.map { it.message }.toString(), errors.entries.isEmpty())
    }

    @Test
    fun sendingFollowsASuccessWithoutDelayingIt() = runBlocking {
        ClientErrors.shared = errors
        errors.report("home", "Something broke")
        val held = CountDownLatch(1)
        val sent = CountDownLatch(1)
        server.before = { if (it == "POST /client-errors") held.await(5, TimeUnit.SECONDS) }
        server.respond = {
            if (it.url.encodedPath.endsWith("client-errors")) (204 to "").also { sent.countDown() }
            else null
        }
        server.on("GET /me", body = Json.me())
        server.api().call { auth.getMe() }
        assertEquals("the call returned with the batch still held", 1, held.count)
        held.countDown()
        assertTrue(sent.await(5, TimeUnit.SECONDS))
        assertTrue(server.called("POST /client-errors").isNotEmpty())
    }

    @Test
    fun aDownloadThatWillNotPlayIsReported() = runBlocking {
        ClientErrors.shared = errors
        val output = PlayerModelTest.Output()
        val facts = DeviceFacts(emptyList(), null, emptyList(), PathFacts())
        val copy = LocalCopy(File(file.parentFile, "movie.mkv"), emptyList(), 60_000, null)
        val model =
            PlayerModel(
                server.api(),
                "1",
                "1",
                output,
                PlayerModelTest.Capabilities(facts),
                scope,
                local = copy,
                preferLocal = true,
            )
        model.start(0)
        model.playerFailed("ERROR_CODE_DECODING_FAILED: Decoder init failed")
        val entry = errors.entries.single()
        assertEquals("playback.local", entry.context)
        assertEquals("ERROR_CODE_DECODING_FAILED: Decoder init failed", entry.message)
        assertTrue(server.called("POST /client-errors").isEmpty())
    }
}
