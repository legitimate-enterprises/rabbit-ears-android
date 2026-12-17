package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.ThroughputTelemetry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerModelTest {
    class Output : VideoOutput {
        val loads = mutableListOf<Triple<String, Long, Boolean>>()
        var stopped = false
        override var positionMs = 0L
        override var isPaused = true
        override var isBuffering = false
        override var hasStarted = true
        var sample =
            ThroughputTelemetry(5_000_000, 12_000, 1, rungHeight = 720, rungBitrate = 4_000_000)
        override var onFailure: ((String) -> Unit)? = null
        override var onStall: (() -> Unit)? = null
        override var onAudioLanguage: ((String?) -> Unit)? = null

        val goals = mutableListOf<Long>()
        val preferred = mutableListOf<String?>()

        override fun preferAudio(language: String?) {
            preferred += language
        }

        override fun load(url: String, startMs: Long, hls: Boolean, bufferGoalMs: Long) {
            loads += Triple(url, startMs, hls)
            goals += bufferGoalMs
        }

        override fun play() {
            isPaused = false
        }

        override fun pause() {
            isPaused = true
        }

        override fun stop() {
            stopped = true
        }

        override fun seek(ms: Long) = Unit

        override fun schedule(playing: Boolean, positionMs: Long, afterMs: Long) = Unit

        override fun telemetry() = sample
    }

    class Capabilities(var facts: DeviceFacts) : CapabilitySource {
        override fun facts() = facts

        override val changes = emptyFlow<CapabilityGroup>()
    }

    private val server = FakeServer()
    private val output = Output()
    private val facts =
        DeviceFacts(
            listOf(CodecFacts("video/avc", true, listOf(8 to 0x8000), 1920, 1080, 60.0)),
            ScreenFacts(2400, 1080, 120.0),
            emptyList(),
            PathFacts(),
        )
    private val capabilities = Capabilities(facts)
    private val scope = CoroutineScope(Job())
    private val model = PlayerModel(server.api(), "1", "101", output, capabilities, scope)

    @After fun cancel() = scope.cancel()

    private fun stream(
        session: Long = 7,
        verdict: String = "direct_play",
        kind: String = "file",
        position: Long = 0,
        file: Long = 1,
        away: Boolean = false,
        auto: Boolean = false,
        rungs: String = RUNGS,
        sidecars: String = "[]",
        previews: String? = null,
    ) =
        """{"sessionId":$session,"entry":{"position":0,"verdict":"$verdict","videoAction":"copy",""" +
            """"audioAction":"copy","subtitleAction":"none","bad":false},"streamUrl":"/api/v2/streams/k$session/index",""" +
            """"mediaFileId":$file,"streamKind":"$kind","positionMs":$position,"negotiated":{"verdict":"$verdict","width":3840,""" +
            """"height":2160,"bitrate":38000000,"hdrFormat":"hdr10"},"rungs":$rungs,"sidecars":$sidecars,""" +
            """"away":$away,"auto":$auto""" +
            (previews?.let { ""","previews":$it""" } ?: "") +
            "}"

    private fun update(action: String, stream: String) = """{"action":"$action","stream":$stream}"""

    private suspend fun started(stream: String = stream()) {
        server.on("POST /playback/sessions", 201, stream)
        model.start(startMs = 60_000, audioTrackId = "3")
    }

    @Test
    fun startsWithTheWholeSnapshotAndPlaysTheStream() = runBlocking {
        started()
        val body = server.called("POST /playback/sessions").single().body
        assertTrue(body.contains(""""itemId":"101""""))
        assertTrue(body.contains(""""positionMs":60000"""))
        assertTrue(body.contains(""""audioTrackId":"3""""))
        assertTrue(body.contains(""""codec":"h264""""))
        assertTrue(body.contains(""""width":2400"""))
        assertTrue(body.contains(""""auto":true"""))
        assertEquals(
            Triple("http://media.example.com:8477/api/v2/streams/k7/index", 0L, false),
            output.loads.single(),
        )
        assertEquals(PillText(listOf("4K", "HDR"), "Direct play", "38 Mb/s"), model.pill)
    }

    private fun withLanguages(audio: String?, subtitle: String? = null) =
        PlayerModel(
            server.api(),
            "1",
            "101",
            output,
            capabilities,
            scope,
            audioLanguage = audio,
            subtitleLanguage = subtitle,
        )

    @Test
    fun aFilePlayedWholePlaysTheTrackInTheProfilesAudioLanguageAndAStreamTheServerMadeDoesNot() =
        runBlocking {
            server.on("POST /playback/sessions", 201, stream())
            withLanguages("fra").start(0)
            assertEquals(listOf<String?>("fra"), output.preferred)

            server.on("POST /playback/sessions", 201, stream(kind = "hls", verdict = "remux"))
            withLanguages("fra").start(0)
            assertEquals("the server picked its audio", listOf<String?>("fra"), output.preferred)

            server.on("POST /playback/sessions", 201, stream())
            withLanguages(null).start(0)
            withLanguages("").start(0)
            assertEquals("blank is the file's default", listOf<String?>("fra"), output.preferred)
        }

    @Test
    fun aCopyOnTheDeviceShowsTheTrackTheProfilesSubtitleLanguageAsksForBySoundInPlay() =
        runBlocking {
            val dir = java.nio.file.Files.createTempDirectory("subs").toFile()
            fun track(id: String, language: String, forced: Boolean, text: String) =
                StoredSubtitle(id, language, null, forced, "$id.vtt") to
                    java.io.File(dir, "$id.vtt").apply {
                        writeText("WEBVTT\n\n00:00:00.000 --> 00:00:09.000\n$text\n")
                    }
            val copy =
                LocalCopy(
                    java.io.File(dir, "m.mp4").apply { writeText("media") },
                    listOf(
                        track("1", "eng", true, "forced english"),
                        track("2", "eng", false, "full english"),
                        track("3", "fra", false, "full french"),
                    ),
                    null,
                    null,
                )
            // The audio language lands after the load, and the subtitles are read again on the
            // model's scope.
            suspend fun shows(expected: String?, subtitle: String?, audio: String?) {
                output.onAudioLanguage = null
                val model =
                    PlayerModel(
                        server.api(),
                        "1",
                        "101",
                        output,
                        capabilities,
                        scope,
                        local = copy,
                        preferLocal = true,
                        subtitleLanguage = subtitle,
                    )
                model.start(0)
                output.onAudioLanguage?.invoke(audio)
                if (expected == null) kotlinx.coroutines.delay(200)
                else
                    kotlinx.coroutines.withTimeout(5_000) {
                        while (model.cue(1_000) != expected) kotlinx.coroutines.delay(10)
                    }
                assertEquals("$subtitle under $audio", expected, model.cue(1_000))
            }
            shows("full english", "eng", "fra")
            shows("forced english", "eng", "eng")
            shows("forced english", "eng", null)
            shows("forced english", "eng", "und")
            shows("full french", "fra", "eng")
            shows(null, "fra", "fra")
            shows(null, "deu", "eng")
            shows("forced english", null, "fra")
        }

    @Test
    fun theStreamIsLoadedToHoldTheForwardBufferItNames() = runBlocking {
        started(stream().dropLast(1) + ""","bufferGoalSeconds":120}""")
        started()
        assertEquals(listOf(120_000L, 0L), output.goals)
    }

    @Test
    fun aPlaylistStartSendsItsId() = runBlocking {
        val inList =
            PlayerModel(server.api(), "1", "101", output, capabilities, scope, playlistId = "5")
        server.on("POST /playback/sessions", 201, stream())
        inList.start(startMs = 0)
        assertTrue(
            server.called("POST /playback/sessions").single().body.contains(""""playlistId":"5""""),
        )
    }

    @Test
    fun aPlaylistRowStartSendsItsIndexAndACollectionStartItsCollection() = runBlocking {
        val inList =
            PlayerModel(
                server.api(),
                "1",
                "101",
                output,
                capabilities,
                scope,
                playlistId = "5",
                index = 3,
            )
        server.on("POST /playback/sessions", 201, stream())
        inList.start(startMs = 0)
        val inCollection =
            PlayerModel(
                server.api(),
                "1",
                "101",
                output,
                capabilities,
                scope,
                collectionId = "9",
            )
        inCollection.start(startMs = 0)
        val (list, collection) = server.called("POST /playback/sessions").map { it.body }
        assertTrue(list.contains(""""playlistId":"5"""") && list.contains(""""index":3"""))
        assertTrue(collection.contains(""""collectionId":"9""""))
        assertTrue(collection.contains(""""playlistId":null"""))
        assertTrue(collection.contains(""""index":null"""))
    }

    @Test
    fun everyShuffledRowAsksForTheBeginningWithNoPlaylist() = runBlocking {
        val run =
            PlaylistRun.shuffled(listOf("101", "102").map(::episode), kotlin.random.Random(3))!!
        for (row in listOf(run, run.next()!!)) {
            val player =
                PlayerModel(
                    server.api(),
                    "1",
                    row.itemId,
                    output,
                    capabilities,
                    scope,
                    row.playlistId,
                    row.editionId,
                )
            server.on("POST /playback/sessions", 201, stream())
            player.start(startMs = 0)
        }
        val bodies = server.called("POST /playback/sessions").map { it.body }
        assertEquals(2, bodies.size)
        assertTrue(bodies.all { it.contains(""""positionMs":0""") })
        assertTrue(bodies.none { it.contains(""""playlistId":"""") })
        assertTrue(
            bodies.all {
                it.contains(""""index":null""") && it.contains(""""collectionId":null""")
            },
        )
    }

    private fun episode(id: String) =
        Serializer.kotlinxSerializationJson.decodeFromString(
            Item.serializer(),
            Json.item(id, "episode", parent = 11, season = 1, episode = 1),
        )

    @Test
    fun aChosenEditionIsSentAndNoneLeavesItToTheServer() = runBlocking {
        val cut =
            PlayerModel(server.api(), "1", "101", output, capabilities, scope, editionId = "32")
        server.on("POST /playback/sessions", 201, stream())
        cut.start(startMs = 0)
        model.start(startMs = 0)
        val (named, plain) = server.called("POST /playback/sessions").map { it.body }
        assertTrue(named.contains(""""editionId":"32""""))
        // The generated client writes an unset optional as null, which the server reads as absent.
        assertTrue(plain.contains(""""editionId":null"""))
    }

    @Test
    fun aConflictSaysTheTitleCannotPlayHere() = runBlocking {
        server.error("POST /playback/sessions", 409, "conflict")
        model.start(0)
        assertEquals("This title can’t play on this device.", model.error)
        assertTrue(output.loads.isEmpty())
    }

    @Test
    fun aClientFailureMovesToTheNextEntryAtThePosition() = runBlocking {
        started()
        output.positionMs = 90_000
        server.on("PUT /playback/sessions/7/position", 204)
        server.on(
            "POST /playback/sessions/7/events",
            body = update("restart", stream(verdict = "remux", kind = "hls", position = 90_000)),
        )
        model.playerFailed("decoder init failed")
        val event = server.called("POST /playback/sessions/7/events").single().body
        assertTrue(event.contains(""""kind":"client_failure""""))
        assertTrue(event.contains(""""positionMs":90000"""))
        assertTrue(server.called("PUT /playback/sessions/7/position").isNotEmpty())
        assertEquals(
            Triple("http://media.example.com:8477/api/v2/streams/k7/index", 90_000L, true),
            output.loads.last(),
        )
        assertFalse(model.adjusting)
    }

    private fun events() = server.called("POST /playback/sessions/7/events").map { it.body }

    private suspend fun untilEvents(count: Int) =
        withTimeout(5_000) { while (events().size < count) delay(10) }

    @Test
    fun aLoadThatNeverStartsIsAFailureAtTheNextEntry() = runBlocking {
        output.hasStarted = false
        val cut =
            PlayerModel(server.api(), "1", "101", output, capabilities, scope, startWindowMs = 50)
        server.on("POST /playback/sessions", 201, stream())
        server.on("PUT /playback/sessions/7/position", 204)
        server.on(
            "POST /playback/sessions/7/events",
            body = update("restart", stream(verdict = "remux", kind = "hls")),
        )
        cut.start(startMs = 0)
        untilEvents(1)
        assertTrue(events().single().contains(""""kind":"client_failure""""))
        assertEquals(2, output.loads.size)
    }

    @Test
    fun aLoadThatNeverStartsAndHasNoEntryLeftSaysSo() = runBlocking {
        output.hasStarted = false
        val cut =
            PlayerModel(server.api(), "1", "101", output, capabilities, scope, startWindowMs = 50)
        server.on("POST /playback/sessions", 201, stream())
        server.on("PUT /playback/sessions/7/position", 204)
        server.error("POST /playback/sessions/7/events", 409, "conflict")
        cut.start(startMs = 0)
        untilEvents(1)
        withTimeout(5_000) { while (cut.error == null) delay(10) }
        assertEquals("This title can’t play on this device.", cut.error)
    }

    @Test
    fun aCopyOnTheDeviceThatNeverStartsSaysItCannotPlay() = runBlocking {
        output.hasStarted = false
        val copy = LocalCopy(java.io.File("movie.mkv"), emptyList(), 60_000, null)
        val cut =
            PlayerModel(
                server.api(),
                "1",
                "101",
                output,
                capabilities,
                scope,
                local = copy,
                preferLocal = true,
                startWindowMs = 50,
            )
        cut.start(startMs = 0)
        withTimeout(5_000) { while (cut.error == null) delay(10) }
        assertEquals("This download can’t be played.", cut.error)
    }

    @Test
    fun aLoadThatStartsInTheWindowReportsNothing() = runBlocking {
        val cut =
            PlayerModel(server.api(), "1", "101", output, capabilities, scope, startWindowMs = 50)
        server.on("POST /playback/sessions", 201, stream())
        cut.start(startMs = 0)
        delay(300)
        assertTrue(events().isEmpty())
        assertNull(cut.error)
    }

    @Test
    fun aClosedPlayerReportsNoStartFailure() = runBlocking {
        output.hasStarted = false
        val cut =
            PlayerModel(server.api(), "1", "101", output, capabilities, scope, startWindowMs = 200)
        server.on("POST /playback/sessions", 201, stream())
        server.on("PUT /playback/sessions/7/position", 204)
        server.on("DELETE /playback/sessions/7", 204)
        cut.start(startMs = 0)
        cut.stop()
        delay(500)
        assertTrue(events().isEmpty())
    }

    @Test
    fun aRestartLeavesAPausedPlayerPaused() = runBlocking {
        started()
        assertFalse(output.isPaused)
        output.pause()
        server.on("PUT /playback/sessions/7/position", 204)
        server.on(
            "PUT /playback/sessions/7/network",
            body = update("restart", stream(verdict = "remux", kind = "hls", position = 90_000)),
        )
        model.capabilitiesChanged(CapabilityGroup.Network)
        assertEquals(2, output.loads.size)
        assertTrue(output.isPaused)
    }

    @Test
    fun aRouteChangeSendsOnlyThatGroup() = runBlocking {
        started()
        server.on("PUT /playback/sessions/7/position", 204)
        server.on("PUT /playback/sessions/7/audio-route", body = update("continue", stream()))
        capabilities.facts = facts.copy(outputs = listOf(OutputDevice(9, listOf(2, 6))))
        model.capabilitiesChanged(CapabilityGroup.AudioRoute)
        val body = server.called("PUT /playback/sessions/7/audio-route").single().body
        assertTrue(body.contains(""""channels":6"""))
        assertEquals(1, output.loads.size)
    }

    @Test
    fun aFailureOfASessionBeingReplacedShowsNothing() = runBlocking {
        started()
        server.on("PUT /playback/sessions/7/position", 204)
        server.error("PUT /playback/sessions/7/audio-route", 404, "not_found")
        server.on("POST /playback/sessions", 201, stream(session = 8))
        val starting = CountDownLatch(1)
        val held = CountDownLatch(1)
        server.before = { route ->
            when (route) {
                "PUT /playback/sessions/7/audio-route" -> {
                    scope.launch { model.start(startMs = 0) }
                    starting.await(5, TimeUnit.SECONDS)
                }
                "POST /playback/sessions" -> {
                    starting.countDown()
                    held.await(5, TimeUnit.SECONDS)
                }
            }
        }
        model.capabilitiesChanged(CapabilityGroup.AudioRoute)
        assertNull(model.error)
        held.countDown()
        withTimeout(5_000) { while (model.stream?.sessionId != "8") delay(5) }
        assertNull(model.error)
    }

    @Test
    fun awayFromHomeAutoComesFirstAndCappedRowsAreBlocked() = runBlocking {
        val rungs =
            """[{"width":3840,"height":2160,"bitrate":38000000,"verdict":"direct_play","blocked":true},""" +
                """{"width":1920,"height":1080,"bitrate":8000000,"verdict":"video_transcode","blocked":true},""" +
                """{"width":1280,"height":720,"bitrate":4000000,"verdict":"video_transcode"}]"""
        started(stream(verdict = "video_transcode", away = true, auto = true, rungs = rungs))
        val options = model.qualityOptions
        assertEquals(listOf("Auto", "Original", "1080p", "720p"), options.map { it.name })
        assertTrue(options[0].selected)
        assertEquals("Now 4K · adjusts to your connection", options[0].detail)
        assertEquals("Wi-Fi only", options[1].trailing)
        assertEquals("H.264 · 4 Mb/s", options[3].detail)
        assertEquals("Transcode", options[3].trailing)

        // A blocked row does nothing.
        model.selectQuality(options[1])
        assertTrue(server.called("PUT /playback/sessions/7/network").isEmpty())

        server.on(
            "PUT /playback/sessions/7/throughput",
            body = update("continue", stream(away = true, auto = true, rungs = rungs)),
        )
        output.positionMs = 30_000
        model.tick()
        assertEquals(PillText(listOf("720p"), "Auto", "4 Mb/s"), model.pill)
        val telemetry = server.called("PUT /playback/sessions/7/throughput").single().body
        assertTrue(telemetry.contains(""""positionMs":30000"""))
        assertTrue(telemetry.contains(""""rungHeight":720"""))

        server.on("PUT /playback/sessions/7/position", 204)
        server.on(
            "PUT /playback/sessions/7/network",
            body = update("restart", stream(session = 7, away = true, rungs = rungs)),
        )
        model.selectQuality(options[3])
        val network = server.called("PUT /playback/sessions/7/network").single().body
        assertTrue(network.contains(""""auto":false"""))
        assertTrue(network.contains(""""maxBitrate":4000000"""))
        assertTrue(model.qualityOptions.single { it.name == "720p" }.selected)
    }

    @Test
    fun atHomeThereIsNoAutoAndOriginalIsChosen() = runBlocking {
        started()
        val options = model.qualityOptions
        assertEquals(listOf("Original", "1080p"), options.map { it.name })
        assertTrue(options[0].selected)
        assertEquals("Direct play", options[0].trailing)
    }

    /** As the server answers: only the track drawn now is a sidecar. */
    private fun sidecar(id: String, forced: Boolean = false) =
        """[{"trackId":$id,"format":"webvtt","forced":$forced,""" +
            """"url":"/api/v2/streams/k7/subtitles/$id.vtt","language":"en"}]"""

    private fun subtitle(id: String, language: String, forced: Boolean = false, more: String = "") =
        """{"id":$id,"streamIndex":$id,"kind":"subtitle","codec":"subrip","isDefault":false,""" +
            """"forced":$forced,"isForced":$forced,"language":"$language"$more}"""

    @Test
    fun theSubtitleMenuListsTheTracksOfTheFileInPlay() = runBlocking {
        server.on(
            "GET /media-files/2",
            body =
                """{"id":"2","itemId":"101","path":"/media/Extended.mkv","sizeBytes":1000,""" +
                    """"fileModifiedAt":"${Json.T}","createdAt":"${Json.T}","modifiedAt":"${Json.T}","chapters":[],"tracks":[""" +
                    subtitle("4", "en", forced = true) +
                    "," +
                    subtitle("5", "en", more = ""","title":"SDH"""") +
                    "," +
                    subtitle("6", "es", more = ""","subtitleIsText":false""") +
                    "]}",
        )
        server.on(
            "GET /streams/k7/subtitles/4.vtt",
            body = "WEBVTT\n\n00:01.000 --> 00:02.500\n<i>Hola</i>\n",
        )
        started(stream(file = 2, sidecars = sidecar("4", forced = true)))
        assertEquals("Hola", model.cue(1_500))
        assertNull(model.cue(3_000))
        assertEquals(
            listOf("Off", "Only for non-English", "English (forced)", "English SDH", "Spanish"),
            model.subtitleOptions.map { it.name },
        )
        assertEquals("Includes sound cues", model.subtitleOptions[3].detail)

        server.on("PUT /playback/sessions/7/position", 204)
        server.on(
            "PUT /playback/sessions/7/tracks",
            body = update("continue", stream(file = 2, sidecars = sidecar("5"))),
        )
        server.on(
            "GET /streams/k7/subtitles/5.vtt",
            body = "WEBVTT\n\n00:05.000 --> 00:06.000\n[door creaks]\n",
        )
        model.selectSubtitles(model.subtitleOptions[3].choice)
        val tracks = server.called("PUT /playback/sessions/7/tracks").single().body
        assertTrue(tracks.contains(""""audioTrackId":"3""""))
        assertTrue(tracks.contains(""""subtitleTrackId":"5""""))
        assertEquals("[door creaks]", model.cue(5_500))

        // A bitmap track is burned in, so the answer carries no sidecar.
        server.on(
            "PUT /playback/sessions/7/tracks",
            body = update("restart", stream(file = 2, verdict = "video_transcode", kind = "hls")),
        )
        model.selectSubtitles(model.subtitleOptions[4].choice)
        val burned = server.called("PUT /playback/sessions/7/tracks").last().body
        assertTrue(burned.contains(""""audioTrackId":"3""""))
        assertTrue(burned.contains(""""subtitleTrackId":"6""""))
        assertNull(model.cue(5_500))
        assertEquals(1, server.called("GET /media-files/2").size)

        model.selectSubtitles(SubtitleChoice.Off)
        assertNull(model.cue(5_500))
    }

    @Test
    fun aCancelledPickIsNoFailure() = runBlocking {
        started()
        launch {
            coroutineContext.cancel()
            model.selectSubtitles(SubtitleChoice.Off)
        }
            .join()
        assertNull(model.error)
        assertFalse(model.adjusting)
    }

    @Test
    fun previewsAreTheNearestFrame() = runBlocking {
        started(
            stream(
                previews =
                    """{"intervalMs":10000,"count":3,"width":320,"height":180,""" +
                        """"frameUrl":"/api/v2/streams/k7/previews/{n}.jpg","bifUrl":"/b"}""",
            ),
        )
        assertEquals("/api/v2/streams/k7/previews/1.jpg", model.previewPath(14_000))
        assertEquals("/api/v2/streams/k7/previews/2.jpg", model.previewPath(99_000))
        assertEquals("/api/v2/streams/k7/previews/0.jpg", model.previewPath(0))
    }

    @Test
    fun aChaptersPictureIsTheFirstFrameAfterItsStartAtTheServersInterval() = runBlocking {
        started(
            stream(
                previews =
                    """{"intervalMs":20000,"count":5,"width":320,"height":180,""" +
                        """"frameUrl":"/api/v2/streams/k7/previews/{n}.jpg","bifUrl":"/b"}""",
            ),
        )
        assertEquals("/api/v2/streams/k7/previews/1.jpg", model.previewAfter(0))
        assertEquals("/api/v2/streams/k7/previews/2.jpg", model.previewAfter(20_000))
        assertEquals("/api/v2/streams/k7/previews/2.jpg", model.previewAfter(39_000))
    }

    @Test
    fun theChaptersAreTheFileInPlays() = runBlocking {
        val chapter = { id: Int, start: Long, end: Long, title: String ->
            """{"id":"$id","position":$id,"startMs":$start,"endMs":$end$title}"""
        }
        server.on(
            "GET /media-files/2",
            body =
                """{"id":"2","itemId":"101","path":"/media/Film.mkv","sizeBytes":1000,""" +
                    """"fileModifiedAt":"${Json.T}","createdAt":"${Json.T}","modifiedAt":"${Json.T}","tracks":[],""" +
                    """"chapters":[${chapter(0, 0, 100_000, ""","title":"Low Tide"""")},""" +
                    """${chapter(1, 120_000, 200_000, "")}]}""",
        )
        assertNull(model.chapter(0))
        started(stream(file = 2))
        assertEquals("Low Tide", model.chapter(110_000))
        assertEquals("Chapter 2", model.chapter(500_000))
        assertEquals(120_000L, model.chapters.next(0))
    }

    @Test
    fun stopEndsTheSessionWithThePosition() = runBlocking {
        started()
        output.positionMs = 1_234_000
        server.on("DELETE /playback/sessions/7", 204)
        model.stop()
        assertTrue(output.stopped)
        assertEquals(
            "positionMs=1234000",
            server.called("DELETE /playback/sessions/7").single().query,
        )
        assertNull(model.stream)
        model.stop()
        assertEquals(1, server.called("DELETE /playback/sessions/7").size)
    }

    @Test
    fun aSyncJumpIsReportedWithItsDrift() = runBlocking {
        started()
        server.on("POST /playback/sessions/7/events", body = update("continue", stream()))
        model.syncJumped(61_000, -1_500)
        val body = server.called("POST /playback/sessions/7/events").single().body
        assertTrue(body.contains(""""kind":"sync_jump""""))
        assertTrue(body.contains(""""positionMs":61000"""))
        assertTrue(body.contains(""""driftMs":-1500"""))
    }

    private fun positions() =
        server.called("PUT /playback/sessions/7/position").map { it.body.contains("true") }

    @Test
    fun pausedTheTenSecondReportSendsNothingAfterTheOnePauseReport() = runBlocking {
        started()
        server.on("PUT /playback/sessions/7/position", 204)
        server.on("PUT /playback/sessions/7/throughput", body = update("continue", stream()))
        output.pause()
        model.reportPosition()
        repeat(3) { model.tick() }
        assertEquals(listOf(true), positions())
        assertTrue(server.called("PUT /playback/sessions/7/throughput").isEmpty())

        // Resumed, the report goes on as it did.
        output.play()
        model.resume()
        model.tick()
        assertEquals(listOf(true, false), positions())
        assertEquals(1, server.called("PUT /playback/sessions/7/throughput").size)
    }

    @Test
    fun aPauseNobodyReportedIsReportedOnceAtTheNextTick() = runBlocking {
        started()
        server.on("PUT /playback/sessions/7/position", 204)
        server.on("PUT /playback/sessions/7/throughput", body = update("continue", stream()))
        output.positionMs = 9_000
        output.pause()
        repeat(3) { model.tick() }
        assertEquals(listOf(true), positions())
        assertTrue(
            server.called("PUT /playback/sessions/7/position").single().body.contains("9000"),
        )
        assertTrue(server.called("PUT /playback/sessions/7/throughput").isEmpty())

        // Played on without a resume, the next tick reports it and the one after is the usual.
        output.play()
        model.tick()
        model.tick()
        assertEquals(listOf(true, false), positions())
        assertEquals(1, server.called("PUT /playback/sessions/7/throughput").size)
        output.pause()
        model.tick()
        assertEquals(listOf(true, false, true), positions())
    }

    @Test
    fun playFindingItsSessionGoneStartsTheSessionAgainWhereItStopped() = runBlocking {
        started()
        server.on("PUT /playback/sessions/7/position", 204)
        output.positionMs = 42_000
        output.pause()
        model.reportPosition()
        // The server ends a session that reports nothing for 30 minutes.
        server.error("PUT /playback/sessions/7/position", 404, "not_found")
        server.on("POST /playback/sessions", 201, stream(session = 8))
        output.play()
        model.resume()
        val body = server.called("POST /playback/sessions").last().body
        assertTrue(body.contains(""""positionMs":42000"""))
        assertEquals("8", model.stream?.sessionId)
        assertFalse(output.isPaused)
        assertNull(model.error)
    }

    @Test
    fun playOnALiveSessionStartsNothingAgain() = runBlocking {
        started()
        server.on("PUT /playback/sessions/7/position", 204)
        output.pause()
        model.reportPosition()
        output.play()
        model.resume()
        assertEquals(1, server.called("POST /playback/sessions").size)
        assertEquals("7", model.stream?.sessionId)
    }

    @Test
    fun aStartAskedNotToPlayLoadsPaused() = runBlocking {
        server.on("POST /playback/sessions", 201, stream())
        model.start(startMs = 30_000, play = false)
        assertEquals(1, output.loads.size)
        assertTrue(output.isPaused)
    }

    @Test
    fun telemetryNamesARungOnlyWhenBothAreKnown() {
        val plain = Telemetry.sample(-1, 2_000, 0, 1080, -1)
        assertNull(plain.rungHeight)
        assertNull(plain.rungBitrate)
        assertEquals(0L, plain.measuredBitrate)
        val variant = Telemetry.sample(6_000_000, 8_000, 2, 720, 4_000_000)
        assertEquals(720, variant.rungHeight)
        assertEquals(4_000_000L, variant.rungBitrate)
        assertEquals(2, variant.stallCount)
    }

    @Test
    fun parsesSidecars() {
        assertEquals(3_723_500L, SubtitleCue.millis("01:02:03.500"))
        assertEquals(65_250L, SubtitleCue.millis("01:05,250"))
        assertNull(SubtitleCue.millis("nope"))
        val cues =
            SubtitleCue.parse(
                "WEBVTT\r\n\r\nNOTE x\r\n\r\n00:00.000 --> 00:01.000 align:start\r\nOne\r\ntwo\r\n",
            )
        assertEquals(listOf(SubtitleCue(0, 1_000, "One\ntwo")), cues)
    }

    @Test
    fun nextEpisodeCrossesSeasons() {
        val items =
            listOf(
                    Json.item("1", "movie"),
                    Json.item("10", "show"),
                    Json.item("11", "season", parent = 10, season = 1),
                    Json.item("12", "season", parent = 10, season = 2),
                    Json.item("101", "episode", parent = 11, season = 1, episode = 1),
                    Json.item("102", "episode", parent = 11, season = 1, episode = 2),
                    Json.item("201", "episode", parent = 12, season = 2, episode = 1),
                )
                .map { Serializer.kotlinxSerializationJson.decodeFromString(Item.serializer(), it) }
        val catalog = Catalog(items)
        assertEquals("102", catalog.nextEpisode("101")?.id)
        assertEquals("201", catalog.nextEpisode("102")?.id)
        assertNull(catalog.nextEpisode("201"))
        assertNull(catalog.nextEpisode("1"))
    }

    @Test
    fun headingNamesWhatCapsTheStream() {
        assertEquals("On your home network", Format.qualityHeading(false, PathFacts()))
        assertEquals("Away from home", Format.qualityHeading(true, PathFacts()))
        assertEquals(
            "On cellular, up to 4 Mb/s",
            Format.qualityHeading(true, PathFacts(metered = true, cellular = true)),
        )
        assertEquals(
            "Data Saver, up to 1.5 Mb/s",
            Format.qualityHeading(true, PathFacts(lowData = true)),
        )
    }

    private companion object {
        const val RUNGS =
            """[{"width":3840,"height":2160,"bitrate":38000000,"verdict":"direct_play"},""" +
                """{"width":1920,"height":1080,"bitrate":8000000,"verdict":"video_transcode"}]"""
    }
}
