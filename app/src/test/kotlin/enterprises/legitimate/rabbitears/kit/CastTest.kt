package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.CapabilitySnapshot
import enterprises.legitimate.rabbitears.api.models.PlaybackStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastTest {
    private val json = Serializer.kotlinxSerializationJson
    private val receiverFacts =
        DeviceFacts(
            listOf(CodecFacts("video/hevc", true, listOf(10 to 0x8000), 3840, 2160, 60.0)),
            ScreenFacts(3840, 2160, 60.0),
            emptyList(),
            PathFacts(),
        )
    private val receiverSnapshot =
        Snapshot.snapshot(
            receiverFacts,
            ServerEndpoint("http://media.example.com:8477"),
            QualityChoice.Auto,
        )

    private fun stream(kind: String = "file", live: Boolean? = null, audio: String? = null) =
        json.decodeFromString(
            PlaybackStream.serializer(),
            """{"sessionId":"s7","entry":{"position":0,"verdict":"direct_play","videoAction":"copy",""" +
                """"audioAction":"copy","subtitleAction":"none","bad":false},""" +
                """"streamUrl":"/api/v2/streams/k7/index","streamKey":"k7","mediaFileId":"f1",""" +
                """"streamKind":"$kind","positionMs":61500,"negotiated":{"verdict":"direct_play",""" +
                """"width":1920,"height":1080,"bitrate":8000000},"rungs":[],"sidecars":[]""" +
                (live?.let { ""","live":$it""" } ?: "") +
                (audio?.let { ""","audio":$it""" } ?: "") +
                "}",
        )

    @Test
    fun aCapabilitiesMessageCarriesTheReceiversSnapshot() {
        val text =
            """{"type":"capabilities","snapshot":""" +
                json.encodeToString(CapabilitySnapshot.serializer(), receiverSnapshot) +
                "}"
        assertEquals(ReceiverMessage.Capabilities(receiverSnapshot), Cast.parse(text))
    }

    @Test
    fun aCapabilitiesMessageHoldingAValueThisBuildLacksIsUnreadForItWouldBeSentBack() {
        val snapshot =
            json
                .parseToJsonElement(
                    json.encodeToString(CapabilitySnapshot.serializer(), receiverSnapshot),
                )
                .jsonObject
        val display = snapshot.getValue("display").jsonObject
        val newer =
            JsonObject(
                snapshot +
                    ("display" to JsonObject(display + ("target" to JsonPrimitive("hologram")))),
            )
        assertNull(Cast.parse("""{"type":"capabilities","snapshot":$newer}"""))
    }

    @Test
    fun aStreamMessageOfAKindThisBuildLacksIsStillRead() {
        val text =
            """{"type":"stream","stream":""" +
                json.encodeToString(PlaybackStream.serializer(), stream("hologram")) +
                "}"
        val message = Cast.parse(text) as ReceiverMessage.Stream
        assertEquals(PlaybackStream.StreamKind.unknown_default_open_api, message.stream.streamKind)
    }

    @Test
    fun streamAndEndedMessagesAreReadAndAnythingElseIsNot() {
        val stream = stream()
        val streamText =
            """{"type":"stream","stream":""" +
                json.encodeToString(PlaybackStream.serializer(), stream) +
                "}"
        assertEquals(ReceiverMessage.Stream(stream), Cast.parse(streamText))
        assertEquals(
            ReceiverMessage.Ended("finished", 5_400_000),
            Cast.parse("""{"type":"ended","reason":"finished","positionMs":5400000}"""),
        )
        assertEquals(
            "a missing position is the start",
            ReceiverMessage.Ended("error", 0),
            Cast.parse("""{"type":"ended","reason":"error"}"""),
        )
        assertNull(Cast.parse("""{"type":"hello"}"""))
        assertNull(Cast.parse("""{"type":"capabilities"}"""))
        assertNull(Cast.parse("not json"))
    }

    @Test
    fun theReceiverIsGivenThePublicAddressOnlyWhenItIsHttps() {
        val own = "http://192.168.1.20:8477"
        assertEquals(
            "https://media.example.com",
            Cast.base("https://media.example.com/", own),
        )
        assertEquals(own, Cast.base("http://media.example.com", own))
        assertEquals(own, Cast.base(null, own))
    }

    @Test
    fun aLoadPointsAtTheStreamOnTheBaseAndCarriesTheSession() {
        val load = Cast.load("https://media.example.com", stream(kind = "hls"), null, "Heat", null)
        assertEquals("https://media.example.com/api/v2/streams/k7/index", load.contentId)
        assertEquals("application/x-mpegurl", load.contentType)
        assertEquals(false, load.live)
        assertEquals(61_500L, load.positionMs)
        assertEquals("Heat", load.title)
        val custom = json.parseToJsonElement(load.customData).jsonObject
        assertEquals("https://media.example.com", custom["server"]?.jsonPrimitive?.content)
        assertEquals("s7", custom["sessionId"]?.jsonPrimitive?.content)
        assertEquals(
            stream(kind = "hls"),
            json.decodeFromJsonElement(PlaybackStream.serializer(), custom["stream"]!!),
        )
    }

    @Test
    fun aFileIsLoadedAsItsContainersTypeAndAStationAsLive() {
        val base = "http://h:1"
        assertEquals("video/x-matroska", Cast.load(base, stream(), "mkv", "", null).contentType)
        assertEquals("video/mp4", Cast.load(base, stream(), "mp4", "", null).contentType)
        val song =
            """{"source":{"codec":"aac","container":"mp4","lossless":false},"delivered":{"verdict":"direct_play","codec":"aac","lossless":false}}"""
        assertEquals(
            "a song's mp4 is audio",
            "audio/mp4",
            Cast.load(base, stream(audio = song), "mp4", "", null).contentType,
        )
        assertEquals("audio/flac", Cast.load(base, stream(), "flac", "", null).contentType)
        assertEquals(
            "an unknown container is left to the receiver to sniff",
            "video/mp4",
            Cast.load(base, stream(), null, "", null).contentType,
        )
        val station =
            Cast.load(base, stream(kind = "hls", live = true), null, "", null, live = true)
        assertTrue(station.live)
        assertNull("a live stream joins at its live edge", station.positionMs)
        val program = Cast.load(base, stream(), "mp4", "", null, live = true)
        assertTrue(program.live)
        assertEquals(61_500L, program.positionMs)
    }
}

/** A receiver that records what it is sent. */
class FakeReceiver(override val snapshot: CapabilitySnapshot) : Receiver {
    val loads = mutableListOf<Pair<CastLoad, Boolean>>()
    val texts = mutableListOf<Int?>()

    override fun load(request: CastLoad, play: Boolean) {
        loads += request to play
    }

    override fun showText(index: Int?) {
        texts += index
    }
}

/** The video recorder, on a receiver when [cast] is set. */
class CastOutput(val inner: PlayerModelTest.Output = PlayerModelTest.Output()) :
    VideoOutput by inner {
    var cast: FakeReceiver? = null
    override val receiver: Receiver?
        get() = cast

    override var onStream: ((PlaybackStream) -> Unit)? = null
}

class CastPlayerModelTest {
    private val server = FakeServer()
    private val output = CastOutput()
    private val facts =
        DeviceFacts(
            listOf(CodecFacts("video/avc", true, listOf(8 to 0x8000), 1920, 1080, 60.0)),
            ScreenFacts(2400, 1080, 120.0),
            emptyList(),
            PathFacts(metered = true),
        )
    private val receiver =
        FakeReceiver(
            Snapshot.snapshot(
                facts.copy(screen = ScreenFacts(1280, 720, 50.0), path = PathFacts()),
                ServerEndpoint("http://media.example.com:8477"),
                QualityChoice.Auto,
            ),
        )
    private val scope = CoroutineScope(Job())

    @After fun cancel() = scope.cancel()

    private fun model(local: LocalCopy? = null) =
        PlayerModel(
            server.api(),
            "1",
            "101",
            output,
            PlayerModelTest.Capabilities(facts),
            scope,
            local = local,
            preferLocal = local != null,
        )

    private fun stream(session: Long, sidecars: String = "[]") =
        """{"sessionId":"$session","entry":{"position":0,"verdict":"direct_play","videoAction":"copy",""" +
            """"audioAction":"copy","subtitleAction":"none","bad":false},""" +
            """"streamUrl":"/api/v2/streams/k$session/index","streamKey":"k$session","mediaFileId":"1",""" +
            """"streamKind":"hls","positionMs":30000,"negotiated":{"verdict":"direct_play","width":1280,""" +
            """"height":720,"bitrate":4000000},"rungs":[],"sidecars":$sidecars}"""

    @Test
    fun onAReceiverTheSessionStartsForChromecastWithItsSnapshotAndLoadsThere() = runBlocking {
        output.cast = receiver
        server.on("POST /playback/sessions", 201, stream(7))
        val model = model()
        model.title = "Heat"
        model.start(30_000)
        val body = server.called("POST /playback/sessions").single().body
        assertTrue(body.contains(""""platform":"chromecast""""))
        assertTrue("the receiver's screen", body.contains(""""width":1280"""))
        assertTrue("this device's network", body.contains(""""metered":true"""))
        assertTrue(output.inner.loads.isEmpty())
        val (load, play) = receiver.loads.single()
        assertTrue(play)
        assertEquals("http://media.example.com:8477/api/v2/streams/k7/index", load.contentId)
        assertEquals("Heat", load.title)
        assertTrue(load.customData.contains(""""sessionId":"7""""))
    }

    @Test
    fun aStreamOfAKindThisBuildLacksIsEndedAndLoadedNowhere() = runBlocking {
        for (cast in listOf<FakeReceiver?>(receiver, null)) {
            output.cast = cast
            server.on(
                "POST /playback/sessions",
                201,
                stream(7).replace(""""hls"""", """"hologram""""),
            )
            server.on("DELETE /playback/sessions/7", 204)
            val model = model()
            model.start(0)
            assertTrue(receiver.loads.isEmpty())
            assertTrue(output.inner.loads.isEmpty())
            assertEquals("This title can’t play on this device.", model.error)
        }
        assertEquals(2, server.called("DELETE /playback/sessions/7").size)
    }

    @Test
    fun onAReceiverTheDeviceSendsNoReportsOfItsOwn() = runBlocking {
        output.cast = receiver
        server.on("POST /playback/sessions", 201, stream(7))
        val model = model()
        model.start(0)
        model.tick()
        assertTrue(server.called("PUT /playback/sessions/7/throughput").isEmpty())
    }

    @Test
    fun aDownloadedTitleStartsASessionOnTheServerForAReceiver() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("cast").toFile()
        val copy =
            LocalCopy(
                java.io.File(dir, "m.mp4").apply { writeText("media") },
                emptyList(),
                null,
                null,
            )
        output.cast = receiver
        server.on("POST /playback/sessions", 201, stream(7))
        model(copy).start(0)
        assertEquals(1, server.called("POST /playback/sessions").size)
        assertEquals(1, receiver.loads.size)
    }

    @Test
    fun movingToAReceiverEndsTheSessionWhereItStoodAndStartsOneThere() = runBlocking {
        server.on("POST /playback/sessions", 201, stream(7))
        server.on("DELETE /playback/sessions/7", 204)
        val model = model()
        model.start(0)
        output.inner.play()
        output.inner.positionMs = 1_234_000
        server.on("POST /playback/sessions", 201, stream(8))
        model.moved { output.cast = receiver }
        assertEquals(
            "1234000",
            server.called("DELETE /playback/sessions/7").single().query?.substringAfter("="),
        )
        val second = server.called("POST /playback/sessions").last().body
        assertTrue(second.contains(""""platform":"chromecast""""))
        assertTrue(second.contains(""""positionMs":1234000"""))
        assertEquals("8", model.stream?.sessionId)
        assertTrue(receiver.loads.single().second)
    }

    @Test
    fun aStreamTheReceiverMovedToIsTheOneInPlay() = runBlocking {
        output.cast = receiver
        server.on("POST /playback/sessions", 201, stream(7))
        val model = model()
        model.start(0)
        val moved =
            Serializer.kotlinxSerializationJson.decodeFromString(
                PlaybackStream.serializer(),
                stream(9),
            )
        output.onStream?.invoke(moved)
        eventually { model.stream?.sessionId == "9" }
    }

    @Test
    fun subtitlesOnAReceiverAreItsTextTracks() = runBlocking {
        val sidecars =
            """[{"trackId":"20","format":"webvtt","forced":false,"url":"/s/20.vtt","language":"eng"},""" +
                """{"trackId":"21","format":"webvtt","forced":true,"url":"/s/21.vtt","language":"eng"}]"""
        output.cast = receiver
        server.on("POST /playback/sessions", 201, stream(7, sidecars))
        server.on(
            "PUT /playback/sessions/7/tracks",
            200,
            """{"action":"continue","stream":${stream(7, sidecars)}}""",
        )
        server.on("PUT /playback/sessions/7/position", 204)
        val model = model()
        model.start(0)
        assertEquals("the forced track by default", listOf<Int?>(1), receiver.texts)
        model.selectSubtitles(SubtitleChoice.Track("20"))
        model.selectSubtitles(SubtitleChoice.Off)
        assertEquals(listOf(1, 0, null), receiver.texts)
        assertTrue("no cues are read", server.calls.none { it.route.endsWith(".vtt") })
    }
}

/** The music recorder, on a receiver when [cast] is set. */
class CastAudio(val inner: MusicPlayerTest.Output = MusicPlayerTest.Output()) :
    AudioOutput by inner {
    var cast: FakeReceiver? = null
    override val receiver: Receiver?
        get() = cast

    override var onStream: ((PlaybackStream) -> Unit)? = null
}

class CastMusicTest {
    private val server = FakeServer()
    private val output = CastAudio()
    private val scope = CoroutineScope(Job())
    private val facts =
        DeviceFacts(emptyList(), ScreenFacts(2400, 1080, 60.0), emptyList(), PathFacts(true))
    private val receiver =
        FakeReceiver(
            Snapshot.snapshot(
                facts.copy(screen = ScreenFacts(1280, 720, 50.0), path = PathFacts()),
                ServerEndpoint("http://media.example.com:8477"),
                QualityChoice.Auto,
            ),
        )
    private val dir = java.nio.file.Files.createTempDirectory("cast").toFile()
    private val player =
        MusicPlayer(
            server.api(),
            "1",
            output,
            PlayerModelTest.Capabilities(facts),
            scope,
            local = {
                LocalCopy(
                    java.io.File(dir, "$it.flac").apply { writeText("x") },
                    emptyList(),
                    null,
                    null,
                )
            },
            preferLocal = { true },
            retryMs = 0,
        )
    private val songs = (1..2).map { song("$it") }

    @After fun cancel() = scope.cancel()

    private fun answers(session: Long) {
        server.on("POST /playback/sessions", 201, MusicJson.stream(session))
        server.on("DELETE /playback/sessions/$session", 204)
    }

    @Test
    fun aSongOnAReceiverStartsASessionForItEvenWithACopyHereAndLoadsThere() = runBlocking {
        output.cast = receiver
        answers(7)
        player.play(songs, source = "In Rainbows")
        val body = server.called("POST /playback/sessions").single().body
        assertTrue(body.contains(""""platform":"chromecast""""))
        assertTrue(body.contains(""""width":1280"""))
        assertTrue(body.contains(""""metered":true"""))
        assertTrue(output.inner.loads.isEmpty())
        val (load, play) = receiver.loads.single()
        assertTrue(play)
        assertEquals("Song 1", load.title)
        assertEquals("Radiohead", load.subtitle)
    }

    @Test
    fun movingToAReceiverStartsTheSongThereWhereItStood() = runBlocking {
        answers(7)
        player.play(songs, source = "In Rainbows", playlistId = null)
        // Played from the device's copy, which a receiver cannot read.
        assertTrue(server.called("POST /playback/sessions").isEmpty())
        output.inner.positionMs = 42_000
        answers(8)
        player.moved { output.cast = receiver }
        val body = server.called("POST /playback/sessions").single().body
        assertTrue(body.contains(""""positionMs":42000"""))
        assertTrue(body.contains(""""platform":"chromecast""""))
        assertEquals(1, receiver.loads.size)
        assertEquals("8", player.stream?.sessionId)
    }

    @Test
    fun aPausedSongMovesWithoutPlaying() = runBlocking {
        output.cast = receiver
        answers(7)
        server.on("PUT /playback/sessions/7/position", 204)
        player.play(songs, source = "In Rainbows")
        receiver.loads.clear()
        output.inner.pause()
        player.moved { output.cast = null }
        assertTrue(output.inner.loads.isEmpty())
        assertTrue(receiver.loads.isEmpty())
        assertFalse(player.playing)
    }
}

class CastOwnerTest {
    private val music = Any()
    private val video = Any()

    @Test
    fun theLastLoadHoldsTheReceiverAndOnlyItsHolderLetsGo() {
        val owner = CastOwner<Any>()
        owner.take(music)
        owner.take(video)
        assertEquals("a newer LOAD replaces the older", video, owner.current)
        assertFalse("music no longer holds it", owner.release(music))
        assertEquals(video, owner.current)
        assertTrue(owner.release(video))
        assertNull(owner.current)
    }

    @Test
    fun theEndOfTheReceiversSessionLetsTheHolderGo() {
        val owner = CastOwner<Any>()
        assertNull(owner.end())
        owner.take(music)
        assertEquals(music, owner.end())
        assertNull(owner.current)
        assertFalse(owner.release(music))
    }
}

class CastArtworkTest {
    private val stream =
        Serializer.kotlinxSerializationJson.decodeFromString(
            PlaybackStream.serializer(),
            """{"sessionId":"s7","entry":{"position":0,"verdict":"direct_play","videoAction":"copy",""" +
                """"audioAction":"copy","subtitleAction":"none","bad":false},""" +
                """"streamUrl":"/api/v2/streams/k%2F7/index","streamKey":"k/7","mediaFileId":"f1",""" +
                """"streamKind":"hls","positionMs":0,"negotiated":{"verdict":"direct_play",""" +
                """"width":1920,"height":1080,"bitrate":8000000},"rungs":[],"sidecars":[]}""",
        )

    @Test
    fun theSessionsPosterIsTheImageUnlessOneIsGiven() {
        assertEquals(
            "the key is one path segment",
            "https://media.example.com/api/v2/playback/streams/k%2F7/artwork",
            Cast.load("https://media.example.com", stream, null, "Heat", null).imageUrl,
        )
        assertEquals(
            "https://media.example.com/art/a1.jpg",
            Cast.load(
                    "https://media.example.com",
                    stream,
                    null,
                    "Song",
                    null,
                    imageUrl = "https://media.example.com/art/a1.jpg",
                )
                .imageUrl,
        )
        assertNull(
            "no key, no poster",
            Cast.load("https://h", stream.copy(streamKey = null), null, "", null).imageUrl,
        )
    }
}
