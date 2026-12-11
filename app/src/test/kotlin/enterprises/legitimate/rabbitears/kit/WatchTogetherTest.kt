package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.apis.TogetherApi.ScopeLeaveWatchTogether
import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.ThroughputTelemetry
import enterprises.legitimate.rabbitears.api.models.WatchTogether
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchTogetherTest {
    class Output : VideoOutput {
        val seeks = mutableListOf<Long>()
        override var positionMs = 0L
        override var isPaused = true
        override var isBuffering = false
        override var onFailure: ((String) -> Unit)? = null
        override var onStall: (() -> Unit)? = null

        override fun load(url: String, startMs: Long, hls: Boolean, bufferGoalMs: Long) = Unit

        override fun play() {
            isPaused = false
        }

        override fun pause() {
            isPaused = true
        }

        override fun stop() = Unit

        override fun seek(ms: Long) {
            seeks += ms
            positionMs = ms
        }

        val scheduled = mutableListOf<Triple<Boolean, Long, Long>>()

        override fun schedule(playing: Boolean, positionMs: Long, afterMs: Long) {
            scheduled += Triple(playing, positionMs, afterMs)
        }

        override fun telemetry() = ThroughputTelemetry(0, 0, 0)
    }

    private val server = FakeServer()
    private var clock = 1_000_000L
    // Profile 2 is Mary, on this device; Helga (1) opened it.
    private val model = WatchTogetherModel(server.api(), "2", "101") { clock }

    private val helga = member("1", "Helga")
    private val jason = member("3", "Jason")
    private val mary = member("2", "Mary", here = true)

    private fun together(
        vararg members: String = arrayOf(helga),
        status: String = if (members.size > 1) "joined" else "waiting",
        started: Boolean = true,
        playing: Boolean = false,
        position: Long = 0,
        version: Int = 1,
        pausedBy: Long? = null,
        effectiveAt: Long = 1_000_000,
        serverTime: Long = 1_000_000,
        endedBy: String? = null,
    ) =
        """{"id":"5","itemId":"101","kind":"movie","title":"Dune","status":"$status",""" +
            """"started":$started,"members":[${members.joinToString(",")}],""" +
            """"joinBy":"${Json.T}","joinMsLeft":0,"playing":$playing,"positionMs":$position,""" +
            """"version":$version,"serverTime":"${Json.T}","openedAt":"${Json.T}",""" +
            """"serverTimeMs":$serverTime,"effectiveAtMs":$effectiveAt,"effectivePositionMs":$position""" +
            (pausedBy?.let { ""","pausedById":"$it","pausedByName":"Helga"""" } ?: "") +
            (endedBy?.let { ""","endedById":"$it","endedByName":"Helga"""" } ?: "") +
            "}"

    @Test
    fun someoneElsesOpenOneOffersJoinWithNoCountdown() = runBlocking {
        server.on("GET /watch-together", body = Json.page(together(helga, jason, started = false)))
        model.refresh()
        assertNull(model.current)
        assertEquals("Join Helga", model.joinLabel)
        assertTrue(server.calls.single().query!!.contains("itemId=101"))
    }

    @Test
    fun joiningALobbyWaitsAndPlayingOpensThePlayerOnce() = runBlocking {
        server.on("GET /watch-together", body = Json.page(together(started = false)))
        model.refresh()
        server.on("POST /watch-together/5/join", body = together(helga, mary, started = false))
        val starts = mutableListOf<Long>()
        model.onStart = { starts += it }
        model.join()
        assertTrue(model.inSync)
        assertTrue(model.lobby)
        assertNull(model.joinLabel)
        assertTrue(starts.isEmpty())
        server.on(
            "GET /watch-together/5",
            body = together(helga, mary, playing = true, position = 30_000, version = 2),
        )
        model.poll()
        model.poll()
        assertFalse(model.lobby)
        assertEquals(listOf(30_000L), starts)
    }

    @Test
    fun openingMakesALobbyOfOneThatItsOpenerMayPlayAndLeave() = runBlocking {
        server.on("POST /watch-together", 201, together(mary, started = false))
        model.open()
        assertEquals("Watch Together · 1 here", model.lobbyHeading)
        assertEquals(listOf("You"), model.chips)
        assertEquals("Watch Together", model.syncLabel)
        assertFalse(model.asksOnLeave)
        server.on("PUT /watch-together/5/state", body = together(mary, playing = true, version = 2))
        model.play()
        assertTrue(server.called("PUT /watch-together/5/state").single().body.contains("true"))
        server.on("DELETE /watch-together/5", 204)
        var ended = false
        model.onEnded = { ended = true }
        model.leave(ScopeLeaveWatchTogether.self)
        assertNull(model.current)
        assertEquals("scope=self", server.called("DELETE /watch-together/5").single().query)
        assertFalse("leaving is this device's own doing", ended)
    }

    @Test
    fun theLobbyNamesEveryMemberEarliestFirstAndThisDeviceAsYou() = runBlocking {
        server.on(
            "GET /watch-together",
            body = Json.page(together(helga, jason, mary, started = false)),
        )
        model.refresh()
        assertEquals("Watch Together · 3 here", model.lobbyHeading)
        assertEquals(listOf("Helga", "Jason", "You"), model.chips)
    }

    @Test
    fun theSyncChipAndTheLeavingSheetNameTheOthers() = runBlocking {
        val wren = member("4", "Wren")
        val maryElsewhere = member("2", "Mary", device = "Living Room")
        val cases =
            listOf(
                listOf(helga, mary) to "Helga",
                listOf(helga, jason, mary) to "Helga and Jason",
                listOf(helga, jason, wren, mary) to "Helga, Jason and Wren",
                listOf(maryElsewhere, mary) to "Living Room",
            )
        cases.forEachIndexed { i, (members, names) ->
            server.on(
                "GET /watch-together/5",
                body = together(*members.toTypedArray(), version = 10 + i),
            )
            if (i == 0) {
                server.on("POST /watch-together", 201, together(mary))
                model.open()
            }
            model.poll()
            assertEquals("In sync with $names", model.syncLabel)
            assertTrue(model.asksOnLeave)
        }
        assertEquals("Living Room is still watching Dune.", model.leavingBody)
        server.on("GET /watch-together/5", body = together(helga, jason, mary, version = 20))
        model.poll()
        assertEquals("Helga and Jason are still watching Dune.", model.leavingBody)
    }

    @Test
    fun aMemberLeavingIsToldAndTheRestGoOn() = runBlocking {
        val left = mutableListOf<String>()
        model.onLeft = { left += it }
        server.on(
            "GET /watch-together",
            body = Json.page(together(helga, jason, mary, playing = true)),
        )
        model.refresh()
        server.on(
            "GET /watch-together/5",
            body = together(helga, mary, playing = true, version = 2),
        )
        model.poll()
        assertEquals(listOf("Jason left"), left)
        assertTrue(model.inSync)
    }

    @Test
    fun anEndThisDeviceDidNotCauseClosesSayingWhoEndedIt() = runBlocking {
        val ends = mutableListOf<String?>()
        model.onEnded = { ends += it }
        suspend fun joined() {
            server.on("GET /watch-together", body = Json.page(together(helga, mary)))
            model.refresh()
        }
        joined()
        server.on(
            "GET /watch-together/5",
            body = together(helga, mary, status = "ended", version = 2, endedBy = "1"),
        )
        model.poll()
        assertNull(model.current)
        joined()
        server.on(
            "GET /watch-together/5",
            body = together(helga, mary, status = "ended", version = 2, endedBy = "2"),
        )
        model.poll()
        joined()
        server.error("GET /watch-together/5", 404, "not_found")
        model.poll()
        assertEquals(listOf("Helga ended Watch Together", null, null), ends)
    }

    @Test
    fun endingForAllAsksTheServerToEndIt() = runBlocking {
        server.on("GET /watch-together", body = Json.page(together(helga, mary)))
        model.refresh()
        server.on("DELETE /watch-together/5", 204)
        model.leave(ScopeLeaveWatchTogether.everyone)
        assertNull(model.current)
        assertEquals("scope=everyone", server.called("DELETE /watch-together/5").single().query)
    }

    @Test
    fun anAnswerThatNoLongerHasThisDeviceLeavesIt() = runBlocking {
        server.on("GET /watch-together", body = Json.page(together(helga, mary)))
        model.refresh()
        server.on("GET /watch-together/5", body = together(helga, jason, version = 2))
        model.poll()
        assertNull(model.current)
    }

    @Test
    fun theAttachedPlayerFollowsPlayingAndSeeksOnlyPastHalfASecond() = runBlocking {
        server.on(
            "GET /watch-together",
            body = Json.page(together(helga, mary, playing = true, position = 60_000)),
        )
        model.refresh()
        val output = Output().apply { positionMs = 59_700 }
        model.attach(output)
        assertFalse(output.isPaused)
        assertTrue(output.seeks.isEmpty())
        server.on(
            "GET /watch-together/5",
            body = together(helga, mary, position = 90_000, version = 3, pausedBy = 1),
        )
        model.poll()
        assertTrue(output.isPaused)
        assertEquals(listOf(90_000L), output.seeks)
        assertEquals("Helga paused", model.pausedNotice)
    }

    @Test
    fun aTranscodeToleratesThreeSecondsOfDriftAndADirectPlayHalfASecond() = runBlocking {
        server.on(
            "GET /watch-together",
            body = Json.page(together(helga, mary, playing = true, position = 60_000)),
        )
        model.refresh()
        val transcode = Output().apply { positionMs = 58_000 }
        model.attach(transcode) { true }
        assertTrue(transcode.seeks.isEmpty())
        transcode.positionMs = 64_000
        model.attach(transcode) { true }
        assertEquals(listOf(60_000L), transcode.seeks)
        val direct = Output().apply { positionMs = 59_000 }
        model.attach(direct) { false }
        assertEquals(listOf(60_000L), direct.seeks)
    }

    @Test
    fun aLobbyLeavesThePlayerAlone() = runBlocking {
        server.on("POST /watch-together", 201, together(mary, started = false))
        model.open()
        val output =
            Output().apply {
                isPaused = false
                positionMs = 61_000
            }
        model.attach(output)
        assertFalse(output.isPaused)
        assertTrue(output.seeks.isEmpty())
    }

    @Test
    fun aBufferingPlayerIsLeftToCatchUp() = runBlocking {
        server.on(
            "GET /watch-together",
            body = Json.page(together(helga, mary, playing = true, position = 60_000)),
        )
        model.refresh()
        val output = Output().apply { isBuffering = true }
        model.attach(output)
        server.on(
            "GET /watch-together/5",
            body = together(helga, mary, playing = true, position = 63_000, version = 2),
        )
        model.poll()
        assertTrue(output.seeks.isEmpty())
        output.isBuffering = false
        model.poll()
        assertEquals(listOf(63_000L), output.seeks)
    }

    @Test
    fun anOlderAnswerIsDroppedAndPlaySendsThePosition() = runBlocking {
        server.on(
            "GET /watch-together",
            body = Json.page(together(helga, mary, position = 11_000, version = 4)),
        )
        model.refresh()
        val output = Output().apply { positionMs = 11_200 }
        model.attach(output)
        server.on(
            "PUT /watch-together/5/state",
            body = together(helga, mary, playing = true, position = 11_200, version = 5),
        )
        model.play()
        assertTrue(server.called("PUT /watch-together/5/state").single().body.contains("11200"))
        assertFalse(output.isPaused)
        server.on("GET /watch-together/5", body = together(helga, mary, version = 3))
        model.poll()
        assertTrue(model.current!!.playing)
    }

    private suspend fun joined(): Output {
        server.on("GET /watch-together", body = Json.page(together(helga, mary, version = 2)))
        model.refresh()
        return Output().also(model::attach)
    }

    @Test
    fun aChangeAheadIsScheduledOnThePlayerForItsInstant() = runBlocking {
        val output = joined()
        server.on(
            "GET /watch-together/5",
            body =
                together(
                    helga,
                    mary,
                    playing = true,
                    position = 30_000,
                    version = 3,
                    effectiveAt = 1_001_500,
                ),
        )
        model.poll()
        assertTrue(output.isPaused)
        assertEquals(listOf(Triple(true, 30_000L, 1_500L)), output.scheduled)
        assertEquals(30_000L, model.sharedPositionMs())
    }

    @Test
    fun theClockComesFromAQuickPollAndAHeldPollWaitsForTheNextVersion() = runBlocking {
        joined()
        server.on(
            "GET /watch-together/5",
            body = together(helga, mary, version = 2, serverTime = 1_060_000),
        )
        model.poll()
        assertEquals(60_000L, model.offsetMs)
        model.poll(held = true)
        assertEquals(
            listOf(null, "after=2&rttMs=0"),
            server.called("GET /watch-together/5").map { it.query },
        )
    }

    @Test
    fun theLatestQuickRoundTripIsReportedOnHeldPollsAndActions() = runBlocking {
        joined()
        val state = together(helga, mary, version = 2)
        server.on("GET /watch-together/5", body = state)
        server.on("PUT /watch-together/5/state", body = state)
        model.play()
        model.poll(held = true)
        model.poll()
        model.poll(held = true)
        model.play()
        assertEquals(
            listOf(null, "rttMs=0"),
            server.called("PUT /watch-together/5/state").map { it.query },
        )
        assertEquals(
            listOf("after=2&rttMs=0", "rttMs=0", "after=2&rttMs=0"),
            server.called("GET /watch-together/5").map { it.query },
        )
    }

    @Test
    fun aHoldThatRanOutIsAskedAgainAtOnce() = runBlocking {
        var ticks = 0L
        val ticking =
            WatchTogetherModel(server.api(), "2", "101") {
                ticks += 30_000
                1_000_000 + ticks
            }
        server.on("POST /watch-together", status = 201, body = together(mary))
        server.on("GET /watch-together/5", body = together(helga, mary, version = 2))
        ticking.open()
        withTimeoutOrNull(400) { ticking.run() }
        val held =
            server.called("GET /watch-together/5").count { it.query?.contains("after=") == true }
        assertTrue("an unchanged answer that took 30 s waits for nothing: $held", held > 2)
    }

    @Test
    fun aPauseStopsThisPlayerAtOnceAndIsSentWithItsPosition() = runBlocking {
        val output =
            joined().apply {
                isPaused = false
                positionMs = 8_000
            }
        server.on(
            "PUT /watch-together/5/state",
            body = together(helga, mary, position = 8_000, version = 3, effectiveAt = 1_001_000),
        )
        model.pause()
        assertTrue(output.isPaused)
        assertTrue(server.called("PUT /watch-together/5/state").single().body.contains("8000"))
        assertEquals(listOf(Triple(false, 8_000L, 1_000L)), output.scheduled)
    }

    private val invites = WatchTogetherInvites(server.api())

    private fun open(id: String, vararg members: String, title: String = "Dune") =
        together(*members).replace(""""id":"5"""", """"id":"$id"""").replace("Dune", title)

    @Test
    fun theBannerShowsTheNewestThisDeviceIsNotInUntilDismissed() = runBlocking {
        server.on(
            "GET /watch-together",
            body =
                Json.page(
                    open("7", helga, mary, title = "Arrival"),
                    open("6", jason, title = "Heat"),
                    open("5", helga),
                ),
        )
        invites.refresh()
        assertNull(server.calls.single().query?.takeIf { it.contains("itemId") })
        assertEquals("6", invites.banner?.id)
        assertEquals("Jason started a Watch Together for Heat.", invites.text(invites.banner!!))
        invites.dismiss("6")
        assertEquals("5", invites.banner?.id)
        invites.dismiss("5")
        assertNull(invites.banner)
        invites.refresh()
        assertNull("a dismissal holds across refreshes", invites.banner)
    }

    @Test
    fun theBannerNamesWhoJoinedAfterTheOpener() {
        val wren = member("4", "Wren")
        val sven = member("5", "Sven")
        fun text(vararg members: String) =
            invites.text(
                Serializer.kotlinxSerializationJson.decodeFromString(
                    WatchTogether.serializer(),
                    open("5", *members),
                ),
            )
        assertEquals("Helga started a Watch Together for Dune.", text(helga))
        assertEquals("Helga started a Watch Together for Dune. Jason joined.", text(helga, jason))
        assertEquals(
            "Helga started a Watch Together for Dune. Jason and Wren joined.",
            text(helga, jason, wren),
        )
        assertEquals(
            "Helga started a Watch Together for Dune. Jason, Wren and Sven joined.",
            text(helga, jason, wren, sven),
        )
    }

    @Test
    fun joiningFromTheBannerJoinsAndHidesIt() = runBlocking {
        server.on("GET /watch-together", body = Json.page(open("5", helga)))
        invites.refresh()
        val banner = invites.banner!!
        server.on("POST /watch-together/5/join", body = together(helga, mary))
        server.on("GET /watch-together", body = Json.page(open("5", helga, mary)))
        assertNull(invites.join(banner))
        assertEquals(1, server.called("POST /watch-together/5/join").size)
        assertNull(invites.banner)
    }

    @Test
    fun aRefusedJoinSaysWhy() = runBlocking {
        server.on("GET /watch-together", body = Json.page(open("5", helga)))
        invites.refresh()
        server.error("POST /watch-together/5/join", 409, "conflict", "It has ended.")
        assertEquals("It has ended.", invites.join(invites.banner!!))
    }

    companion object {
        fun member(id: String, name: String, here: Boolean = false, device: String = "Apple TV") =
            """{"accountId":"$id","name":"$name","role":"guest","deviceName":"$device",""" +
                """"platform":"tvos","present":true,"joinedAt":"${Json.T}","thisDevice":$here}"""
    }
}
