package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.SyncRanges
import java.io.File
import java.nio.file.Files
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json as Parser
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TroubleshootingTest {
    private val sizes = Sizes(library = 12_000_000, artwork = 3_400_000, downloads = 5_600_000_000)

    @Test
    fun theConfirmationsNameWhatEachRemovalTakes() {
        assertEquals("Clear cached data?", Clearing.Cache.title("phone"))
        assertEquals("Clear all local data?", Clearing.All.title("phone"))
        assertEquals("Reset this tablet?", Clearing.Reset.title("tablet"))
        assertEquals(
            "This removes the library and artwork kept on this phone and loads them again from " +
                "your server, which can take a few minutes. You stay signed in, and your " +
                "downloads and preferences stay.",
            Clearing.Cache.body("phone", unsent = 0),
        )
        assertEquals(
            "This also removes every download on this phone. You stay signed in, and your " +
                "preferences stay.",
            Clearing.All.body("phone", unsent = 0),
        )
        assertEquals(
            "This removes everything Rabbit Ears keeps on this tablet, downloads and " +
                "preferences included, and signs out.",
            Clearing.Reset.body("tablet", unsent = 0),
        )
        assertEquals(listOf("Clear", "Clear all", "Reset"), Clearing.entries.map { it.button })
    }

    @Test
    fun unsentChangesAreNamedWithTheirCount() {
        assertTrue(
            Clearing.Cache.body("phone", 3)
                .endsWith("\n\n3 changes made here haven't reached your server and will be lost."),
        )
        assertTrue(
            Clearing.Reset.body("phone", 1)
                .endsWith("\n\n1 change made here hasn't reached your server and will be lost."),
        )
    }

    @Test
    fun eachRowSaysWhatItWouldRemove() {
        assertEquals(
            "Library 12.0 MB · Artwork 3.4 MB",
            Clearing.Cache.detail(sizes, "phone", offline = false),
        )
        assertEquals(
            "Library 12.0 MB · Artwork 3.4 MB · Downloads 5.6 GB",
            Clearing.All.detail(sizes, "phone", offline = false),
        )
        assertEquals(
            "Library 12.0 MB · Artwork 3.4 MB · Downloads 5.6 GB · Preferences",
            Clearing.Reset.detail(sizes, "phone", offline = false),
        )
    }

    @Test
    fun onlyAResetIsCalledOut() {
        assertEquals(
            listOf(null, null, "Nuke everything; the factory reset button."),
            Clearing.entries.map { it.callout },
        )
    }

    @Test
    fun onlyAResetWorksOffline() {
        assertEquals(
            listOf(true, true, false),
            Clearing.entries.map { it.needsServer },
        )
        assertEquals(
            "Needs a connection to your server",
            Clearing.Cache.detail(sizes, "phone", offline = true),
        )
        assertEquals(
            "Needs a connection to your server",
            Clearing.All.detail(sizes, "phone", offline = true),
        )
        assertEquals(
            "Library 12.0 MB · Artwork 3.4 MB · Downloads 5.6 GB · Preferences",
            Clearing.Reset.detail(sizes, "phone", offline = true),
        )
    }

    @Test
    fun syncStateIsOneOfFour() {
        assertEquals("Synced", Troubleshooting.syncState(false, false, false))
        assertEquals("Syncing", Troubleshooting.syncState(false, false, true))
        assertEquals("Offline", Troubleshooting.syncState(true, false, true))
        assertEquals("Needs update", Troubleshooting.syncState(true, true, true))
    }

    private fun facts(
        ranges: SyncRanges? = null,
        schema: Long? = 1,
        serverVersion: String? = "0.48.1",
        atHome: Boolean? = true,
    ) =
        TroubleshootingFacts(
            appVersion = "1.2.40",
            build = 40,
            serverName = "Den",
            serverUrl = "https://192.168.1.20",
            serverVersion = serverVersion,
            apiVersion = "0.48.0",
            replicaSchema = schema,
            replicaVersion = 77,
            replicaBytes = 12_000_000,
            ranges = ranges,
            syncState = "Synced",
            lastSync = "Dec 12, 2026 10:42 AM",
            deviceName = "Pixel 9",
            deviceId = "dev-1",
            household = "The Averys",
            profile = "Avery",
            unsent = 2,
            downloads = 3,
            downloadBytes = 5_600_000_000,
            artworkBytes = 3_400_000,
            freeBytes = 40_000_000_000,
            atHome = atHome,
            connection = "Wi-Fi",
        )

    private fun Troubleshooting.Row.line() = "$label: $value"

    @Test
    fun theRowsReadWhatTheDeviceHolds() {
        val rows =
            Troubleshooting.rows(facts(SyncRanges("0.40.0", "0.49.0", 1, 2))).map { it.line() }
        assertTrue(rows.toString(), "App version: 1.2.40 (build 40)" in rows)
        assertTrue("Server: Den" in rows)
        assertTrue("Server version: 0.48.1" in rows)
        assertTrue("API version built for: 0.48.0" in rows)
        assertTrue("Sync schema: replica 1, server 1–2" in rows)
        assertTrue("Server API range: 0.40.0–0.49.0" in rows)
        assertTrue("Last sync: Dec 12, 2026 10:42 AM" in rows)
        assertTrue("Replica: version 77, 12.0 MB" in rows)
        assertTrue("Household: The Averys" in rows)
        assertTrue("Profile: Avery" in rows)
        assertTrue("Unsent changes: 2" in rows)
        assertTrue("Downloads: 3 · 5.6 GB" in rows)
        assertTrue("Network: Home network (Wi-Fi)" in rows)
    }

    @Test
    fun whatTheDeviceHasNotHeardIsLeftOut() {
        val rows =
            Troubleshooting.rows(facts(schema = null, serverVersion = null, atHome = null)).map {
                it.line()
            }
        assertTrue("Sync schema: replica none" in rows)
        assertTrue(rows.none { it.startsWith("Server version") || it.startsWith("Server API") })
        assertTrue(rows.none { it.startsWith("Network") })
    }

    @Test
    fun noOneButTheHouseholdAndProfileIsNamed() {
        val rows = Troubleshooting.rows(facts()).map { it.line() }
        assertEquals(
            listOf("Household: The Averys", "Profile: Avery"),
            rows.filter { it.startsWith("Household") || it.startsWith("Profile") },
        )
    }

    @Test
    fun theTextListsTheRowsThenTheCapabilitiesThenTheErrorsNewestFirst() {
        val error = { message: String ->
            enterprises.legitimate.rabbitears.api.models.ClientError(
                OffsetDateTime.of(2026, 12, 12, 10, 0, 0, 0, ZoneOffset.UTC),
                message,
                "details",
            )
        }
        val text =
            Troubleshooting.text(
                listOf(Troubleshooting.Row("A", "1"), Troubleshooting.Row("B", "2")),
                listOf(error("first"), error("second")),
                """{"decoder":{}}""",
            )
        assertEquals(
            """
            A: 1
            B: 2

            Capabilities:
            {"decoder":{}}

            Recent errors:
            2026-12-12T10:00Z details: second
            2026-12-12T10:00Z details: first
            """
                .trimIndent(),
            text,
        )
        assertEquals(
            "A: 1\n\nRecent errors: none",
            Troubleshooting.text(listOf(Troubleshooting.Row("A", "1")), emptyList()),
        )
    }

    private val directory = Files.createTempDirectory("troubleshooting").toFile()
    private val scope = CoroutineScope(Job())
    private val server = FakeServer()

    @After
    fun tearDown() {
        scope.cancel()
        directory.deleteRecursively()
    }

    @Test
    fun theReportCarriesTheTroubleshootingContextAndMessageAndCutsTheDetail() = runBlocking {
        val errors =
            ClientErrors(File(directory, "e.json"), "1.2.40", "Android 16", { true }, scope)
        server.on("POST /client-errors", 204)
        val page = "x".repeat(5000)
        errors.sendReport(server.api(), page)
        val body =
            Parser.parseToJsonElement(server.called("POST /client-errors").single().body).jsonObject
        assertEquals("1.2.40", body.getValue("appVersion").jsonPrimitive.content)
        val entry = body.getValue("entries").jsonArray.single().jsonObject
        assertEquals("troubleshooting", entry.getValue("context").jsonPrimitive.content)
        assertEquals("Troubleshooting details", entry.getValue("message").jsonPrimitive.content)
        assertEquals(4000, entry.getValue("detail").jsonPrimitive.content.length)
        assertEquals("troubleshooting", entry.getValue("level").jsonPrimitive.content)
        assertTrue("the report is not queued as an error", errors.entries.isEmpty())
        assertTrue("nor listed among the errors reported", errors.recent.isEmpty())
    }

    @Test
    fun aRefusedReportThrowsTheServersAnswer() = runBlocking {
        val errors =
            ClientErrors(File(directory, "e.json"), "1.2.40", "Android 16", { true }, scope)
        server.error("POST /client-errors", 429, "too_many_requests", "Too many reports.")
        val thrown = runCatching { errors.sendReport(server.api(), "page") }.exceptionOrNull()
        assertEquals(429, ApiError.from(thrown!!)?.status)
    }

    @Test
    fun theRecentErrorsAreTheLastTenTakenAndGoWithTheSignIn() {
        var clock = 1_764_340_000_000L
        val errors =
            ClientErrors(File(directory, "e.json"), "1.2.40", "Android 16", { true }, scope) {
                clock++
            }
        (1..12).forEach { errors.report("ctx", "error $it") }
        assertEquals((3..12).map { "error $it" }, errors.recent.map { it.message })
        errors.clear()
        assertTrue(errors.recent.isEmpty())
        assertNull(errors.entries.firstOrNull())
    }
}
