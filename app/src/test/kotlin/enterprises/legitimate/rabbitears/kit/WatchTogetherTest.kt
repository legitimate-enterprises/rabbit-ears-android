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
        hold: String? = null,
    ) =
        """{"id":"5","itemId":"101","kind":"movie","title":"Dune","status":"$status",""" +
            """"started":$started,"members":[${members.joinToString(",")}],""" +
            """"joinBy":"${Json.T}","joinMsLeft":0,"playing":$playing,"positionMs":$position,""" +
            """"version":$version,"serverTime":"${Json.T}","openedAt":"${Json.T}",""" +
            """"serverTimeMs":$serverTime,"effectiveAtMs":$effectiveAt,"effectivePositionMs":$position""" +
            (pausedBy?.let { ""","pausedById":"$it","pausedByName":"Helga"""" } ?: "") +
            (endedBy?.let { ""","endedById":"$it","endedByName":"Helga"""" } ?: "") +
            (hold?.let { ""","hold":$it""" } ?: "") +
            "}"

    private fun hold(vararg devices: String, id: String = "h1", position: Long = 30_000) =
        """{"id":"$id","positionMs":$position,"devices":[${devices.joinToString(",")}]}"""

    private fun row(
        account: String,
        name: String,
        status: String,
        here: Boolean = false,
        device: String? = null,
    ) =
        """{"accountId":"$account","name":"$name","status":"$status","thisDevice":$here""" +
            (device?.let { ""","deviceName":"$it"""" } ?: "") +
            "}"

    private val sent = { path: String -> server.called("PUT /watch-together/5/$path") }

    private fun reports() = sent("readiness").map { it.body }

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
    fun movingOffTheTitleLeavesButMovingBetweenItsScreensDoesNot() = runBlocking {
        server.on("GET /watch-together", body = Json.page(together(helga, mary, playing = true)))
        server.on("DELETE /watch-together/5", 204)
        model.refresh()
        model.shown(true)
        // Details to the player and back: each screen shows the title in turn.
        model.shown(true)
        assertTrue(server.called("DELETE /watch-together/5").isEmpty())
        assertTrue(model.inSync)
        model.shown(false)
        assertNull(model.current)
        assertEquals("scope=self", server.called("DELETE /watch-together/5").single().query)
    }

    @Test
    fun aScreenThatNeverShowedTheTitleLeavesNothing() = runBlocking {
        server.on("GET /watch-together", body = Json.page(together(helga, mary)))
        model.refresh()
        model.shown(false)
        assertTrue(model.inSync)
        assertTrue(server.called("DELETE /watch-together/5").isEmpty())
    }

    @Test
    fun movingOffWhileInNoneAsksNothing() = runBlocking {
        model.shown(true)
        model.shown(false)
        assertTrue(server.calls.isEmpty())
    }

    @Test
    fun closingAsksWhileOthersAreInAndKeepingWatchingStays() = runBlocking {
        server.on("GET /watch-together", body = Json.page(together(helga, mary)))
        model.refresh()
        assertFalse(model.close())
        assertTrue(model.asking)
        model.keepWatching()
        assertFalse(model.asking)
        assertTrue(model.inSync)
        assertTrue(server.called("DELETE /watch-together/5").isEmpty())
    }

    @Test
    fun confirmingTheLeaveLeavesAndClearsTheQuestion() = runBlocking {
        server.on("GET /watch-together", body = Json.page(together(helga, mary)))
        server.on("DELETE /watch-together/5", 204)
        model.refresh()
        model.close()
        model.leave(ScopeLeaveWatchTogether.self)
        assertFalse(model.asking)
        assertNull(model.current)
    }

    @Test
    fun closingAloneLeavesAtOnce() = runBlocking {
        server.on("GET /watch-together", body = Json.page(together(mary)))
        model.refresh()
        assertTrue(model.close())
        assertFalse(model.asking)
    }

    @Test
    fun rejoiningAfterLeavingCatchesUpToTheSharedPosition() = runBlocking {
        server.on(
            "GET /watch-together",
            body = Json.page(together(helga, mary, playing = true, position = 60_000)),
        )
        server.on("DELETE /watch-together/5", 204)
        model.refresh()
        model.leave(ScopeLeaveWatchTogether.self)
        clock += 20_000
        val starts = mutableListOf<Long>()
        model.onStart = { starts += it }
        server.on(
            "POST /watch-together/5/join",
            body =
                together(helga, mary, playing = true, position = 60_000, effectiveAt = 1_000_000),
        )
        server.on(
            "GET /watch-together",
            body = Json.page(open("5", helga)),
        )
        model.refresh()
        model.join()
        assertEquals(listOf(80_000L), starts)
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
            listOf("waits=true", "afterVersion=2&rttMs=0&waits=true"),
            server.called("GET /watch-together/5").map { it.query },
        )
    }

    @Test
    fun thePollCarriesOnlyTheNamesOfTheSpecItWasBuiltAgainst() = runBlocking {
        joined()
        server.on("GET /watch-together/5", body = together(helga, mary, version = 2))
        model.poll()
        model.poll(held = true)
        val keys =
            server.called("GET /watch-together/5").map {
                it.query!!.split("&").map { pair -> pair.substringBefore("=") }
            }
        assertEquals(
            "getWatchTogether sends afterVersion, never after beside it",
            listOf(listOf("waits"), listOf("afterVersion", "rttMs", "waits")),
            keys,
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
            listOf("waits=true", "rttMs=0&waits=true"),
            server.called("PUT /watch-together/5/state").map { it.query },
        )
        assertEquals(
            listOf(
                "afterVersion=2&rttMs=0&waits=true",
                "rttMs=0&waits=true",
                "afterVersion=2&rttMs=0&waits=true",
            ),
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
            server.called("GET /watch-together/5").count {
                it.query?.contains("afterVersion=") == true
            }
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

    private fun lobbyWithAHold(position: Long = 30_000, vararg devices: String) =
        together(
            helga,
            mary,
            started = false,
            position = position,
            version = 2,
            hold =
                hold(
                    *devices.ifEmpty {
                        arrayOf(
                            row("1", "Helga", "ready"),
                            row("2", "Mary", "opening", here = true),
                        )
                    },
                    position = position,
                ),
        )

    @Test
    fun aJoinAsksToBeWaitedFor() = runBlocking {
        server.on("GET /watch-together", body = Json.page(open("5", helga)))
        model.refresh()
        server.on("POST /watch-together/5/join", body = together(helga, mary))
        model.join()
        assertEquals("waits=true", server.called("POST /watch-together/5/join").single().query)
        server.on("GET /watch-together", body = Json.page(open("5", helga)))
        val banner = WatchTogetherInvites(server.api()).also { it.refresh() }
        banner.join(banner.banner!!)
        assertEquals("waits=true", server.called("POST /watch-together/5/join").last().query)
    }

    @Test
    fun aHoldOpensThePlayerOnceAtItsPositionEvenFromTheLobby() = runBlocking {
        server.on("GET /watch-together", body = Json.page(together(helga, mary, started = false)))
        model.refresh()
        val starts = mutableListOf<Long>()
        model.onStart = { starts += it }
        server.on("GET /watch-together/5", body = lobbyWithAHold())
        model.poll()
        model.poll()
        assertEquals(listOf(30_000L), starts)
        assertFalse("a hold from the lobby is not the lobby", model.lobby)
    }

    @Test
    fun theAttachedPlayerPausesAndHoldsTheExactFrameEvenOnATranscode() = runBlocking {
        server.on(
            "GET /watch-together",
            body = Json.page(together(helga, mary, playing = true, position = 60_000)),
        )
        model.refresh()
        server.on("PUT /watch-together/5/readiness", body = lobbyWithAHold(90_000))
        val output =
            Output().apply {
                positionMs = 60_000
                isPaused = false
            }
        model.attach(output) { true }
        server.on("GET /watch-together/5", body = lobbyWithAHold(90_000))
        model.poll()
        assertTrue(output.isPaused)
        assertEquals(listOf(90_000L), output.seeks)
        output.positionMs = 90_030
        model.tick()
        assertEquals("within a frame stays", listOf(90_000L), output.seeks)
        output.positionMs = 90_100
        model.tick()
        assertEquals(listOf(90_000L, 90_000L), output.seeks)
    }

    @Test
    fun aPlayerBufferingOnTheWrongPositionIsSoughtOncePerHoldNotWhileItLoads() = runBlocking {
        server.on("GET /watch-together", body = Json.page(together(helga, mary)))
        model.refresh()
        server.on("PUT /watch-together/5/readiness", body = lobbyWithAHold(90_000))
        val output = Output().apply { isBuffering = true }
        model.attach(output)
        server.on("GET /watch-together/5", body = lobbyWithAHold(90_000))
        model.poll()
        assertEquals(listOf(90_000L), output.seeks)
        output.positionMs = 1_000
        model.tick()
        assertEquals("still loading: not asked again", listOf(90_000L), output.seeks)
    }

    @Test
    fun readinessIsReportedOnFirstSightAndOnEveryChange() = runBlocking {
        server.on("GET /watch-together", body = Json.page(lobbyWithAHold()))
        model.refresh()
        server.on("PUT /watch-together/5/readiness", body = lobbyWithAHold())
        model.tick()
        model.tick()
        model.opened()
        model.tick()
        val output = Output().apply { isBuffering = true }
        model.attach(output)
        model.tick()
        output.isBuffering = false
        model.tick()
        model.tick()
        server.on(
            "GET /watch-together/5",
            body =
                lobbyWithAHold(70_000, row("2", "Mary", "ready", here = true)).replace("h1", "h2"),
        )
        model.poll()
        model.tick()
        assertEquals(
            listOf("opening", "starting", "buffering", "ready").map {
                """{"holdId":"h1","status":"$it"}"""
            } + """{"holdId":"h2","status":"ready"}""",
            reports(),
        )
    }

    @Test
    fun noHoldNoReport() = runBlocking {
        server.on("GET /watch-together", body = Json.page(together(helga, mary)))
        model.refresh()
        model.tick()
        assertTrue(reports().isEmpty())
    }

    @Test
    fun theOverlayShowsOnlyAfterASecondAndVanishesAtOnceOnACancel() = runBlocking {
        server.on("GET /watch-together", body = Json.page(together(helga, mary)))
        model.refresh()
        server.on("PUT /watch-together/5/readiness", body = lobbyWithAHold())
        server.on("GET /watch-together/5", body = lobbyWithAHold())
        model.poll()
        model.tick()
        clock += 1_000
        model.tick()
        assertFalse(model.waiting)
        clock += 1
        model.tick()
        assertTrue(model.waiting)
        server.on(
            "GET /watch-together/5",
            body = together(helga, mary, version = 3, position = 30_000),
        )
        model.poll()
        assertFalse(model.waiting)
    }

    @Test
    fun theOverlayNamesTheProfileAndDeviceAndDimsWhatIsNotResponding() = runBlocking {
        server.on("GET /watch-together", body = Json.page(together(helga, mary)))
        model.refresh()
        server.on(
            "GET /watch-together/5",
            body =
                lobbyWithAHold(
                    30_000,
                    row("1", "Helga", "ready"),
                    row("2", "Mary", "opening", here = true, device = "Pixel"),
                    row("2", "Mary", "starting", device = "iPad"),
                    row("3", "Jason", "buffering"),
                    row("4", "Wren", "not_responding"),
                ),
        )
        model.poll()
        assertEquals(
            listOf(
                HoldRow("Helga", "(ready)", HoldMark.Ready, false),
                HoldRow("Mary · Pixel", "(opening the player)", HoldMark.Ring, false),
                HoldRow("Mary · iPad", "(starting the stream)", HoldMark.Spinner, false),
                HoldRow("Jason", "(buffering)", HoldMark.Spinner, false),
                HoldRow("Wren", "(not responding)", HoldMark.Ring, true),
            ),
            model.holdRows,
        )
    }

    @Test
    fun aHoldStatusThisBuildLacksKeepsWaitingAndIsNotMarkedNotResponding() = runBlocking {
        server.on("GET /watch-together", body = Json.page(together(helga, mary)))
        model.refresh()
        server.on(
            "GET /watch-together/5",
            body = lobbyWithAHold(30_000, row("3", "Jason", "hologram")),
        )
        model.poll()
        assertEquals(
            listOf(HoldRow("Jason", "(waiting)", HoldMark.Spinner, false)),
            model.holdRows,
        )
    }

    @Test
    fun everyoneReadyTicksTheRowsForHalfASecondThenClearsAndAQuickHoldNeverShows() = runBlocking {
        server.on("GET /watch-together", body = Json.page(together(helga, mary)))
        model.refresh()
        server.on("PUT /watch-together/5/readiness", body = lobbyWithAHold())
        server.on("GET /watch-together/5", body = lobbyWithAHold())
        model.poll()
        server.on(
            "GET /watch-together/5",
            body = together(helga, mary, playing = true, position = 30_000, version = 3),
        )
        model.poll()
        model.tick()
        assertFalse("under a second: never shown", model.waiting)
        server.on(
            "GET /watch-together/5",
            body =
                lobbyWithAHold(40_000)
                    .replace("h1", "h2")
                    .replace(""""version":2""", """"version":4"""),
        )
        model.poll()
        clock += 1_500
        model.tick()
        assertTrue(model.waiting)
        server.on(
            "GET /watch-together/5",
            body = together(helga, mary, playing = true, position = 40_000, version = 5),
        )
        model.poll()
        assertTrue(model.waiting)
        assertTrue(model.holdRows.all { it.mark == HoldMark.Ready && it.details == "(ready)" })
        clock += 499
        model.tick()
        assertTrue(model.waiting)
        clock += 1
        model.tick()
        assertFalse(model.waiting)
    }

    @Test
    fun pausingDuringAHoldCancelsItAndASeekSendsAPlay() = runBlocking {
        server.on("GET /watch-together", body = Json.page(together(helga, mary)))
        model.refresh()
        val output = Output().apply { positionMs = 30_000 }
        model.attach(output)
        server.on("GET /watch-together/5", body = lobbyWithAHold())
        model.poll()
        server.on("PUT /watch-together/5/state", body = lobbyWithAHold())
        model.pause()
        model.seek(40_000)
        val bodies = sent("state").map { it.body }
        assertTrue(bodies[0].contains(""""playing":false"""))
        assertTrue(bodies[1].contains(""""playing":true"""))
        assertTrue(bodies[1].contains("40000"))
    }

    @Test
    fun aCorrectingJumpIsReportedWithItsDriftAndHoldingAPositionIsNot() = runBlocking {
        val jumps = mutableListOf<Pair<Long, Long>>()
        model.onJump = { to, drift -> jumps += to to drift }
        server.on(
            "GET /watch-together",
            body = Json.page(together(helga, mary, playing = true, position = 60_000)),
        )
        model.refresh()
        model.attach(Output().apply { positionMs = 64_000 }) { false }
        model.attach(Output().apply { positionMs = 59_000 }) { false }
        assertEquals(listOf(60_000L to 4_000L, 60_000L to -1_000L), jumps)
        server.on("PUT /watch-together/5/readiness", body = lobbyWithAHold(90_000))
        server.on("GET /watch-together/5", body = lobbyWithAHold(90_000))
        model.poll()
        assertEquals(2, jumps.size)
    }

    private val invites = WatchTogetherInvites(server.api())

    private fun open(id: String, vararg members: String, title: String = "Dune") =
        together(*members).replace(""""id":"5"""", """"id":"$id"""").replace("Dune", title)

    /** [json] as opened by profile [by], or by none the active profile sees when null. */
    private fun opened(json: String, by: String?) =
        by?.let { json.dropLast(1) + ""","createdBy":"$it"}""" } ?: json

    @Test
    fun theBannerShowsTheNewestThisDeviceIsNotInUntilDismissed() = runBlocking {
        server.on(
            "GET /watch-together",
            body =
                Json.page(
                    open("7", helga, mary, title = "Arrival"),
                    opened(open("6", jason, title = "Heat"), "3"),
                    open("5", helga),
                ),
        )
        invites.refresh()
        assertNull(server.calls.single().query?.takeIf { it.contains("itemId") })
        assertEquals("6", invites.banner?.id)
        assertEquals("Jason is in a Watch Together for Heat.", invites.text(invites.banner!!))
        invites.dismiss("6")
        assertEquals("5", invites.banner?.id)
        invites.dismiss("5")
        assertNull(invites.banner)
        invites.refresh()
        assertNull("a dismissal holds across refreshes", invites.banner)
    }

    @Test
    fun theBannerNamesEachPersonInItOnce() {
        val wren = member("4", "Wren")
        val helgaElsewhere = member("1", "Helga", device = "Living Room")
        val otherHelga = member("6", "Helga")
        fun text(vararg members: String) =
            invites.text(
                Serializer.kotlinxSerializationJson.decodeFromString(
                    WatchTogether.serializer(),
                    opened(open("5", *members), "1"),
                ),
            )
        assertEquals("Helga is in a Watch Together for Dune.", text(helga))
        assertEquals("Helga is in a Watch Together for Dune.", text(helga, helgaElsewhere))
        assertEquals("Jason is in a Watch Together for Dune.", text(jason))
        assertEquals(
            "Jason, Helga and Wren are in a Watch Together for Dune.",
            text(jason, helga, wren, helgaElsewhere),
        )
        assertEquals(
            "Helga and Helga are in a Watch Together for Dune.",
            text(helga, otherHelga),
        )
    }

    @Test
    fun theBannerDrawsEachPersonInItOnce() {
        val helgaElsewhere = member("1", "Helga", device = "Living Room")
        val banner =
            Serializer.kotlinxSerializationJson.decodeFromString(
                WatchTogether.serializer(),
                opened(open("5", helga, jason, helgaElsewhere), "1"),
            )
        assertEquals(listOf("Helga", "Jason"), invites.people(banner).map { it.name })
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
