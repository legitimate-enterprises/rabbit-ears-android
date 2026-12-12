package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.DownloadQuality
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.DownloadTitle
import enterprises.legitimate.rabbitears.api.models.DownloadTitle.Kind
import enterprises.legitimate.rabbitears.api.models.Item
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What plays from the device with no server, and where its watch state goes. */
class OfflineTest {
    private val store = DownloadStore(Files.createTempDirectory("offline").toFile())
    private val server = FakeServer()
    private val fixture = ReplicaFixture()
    private var unreachable = true
    private val me = uid(1)

    /** Dune 2; Severance 10, its Season 1 11 and episodes 101 to 103; Blue 30 by Joni 40. */
    private val replica = runBlocking {
        fixture.v1 { db ->
            db.account(1, "Avery")
            db.item(2, "movie", "Dune")
            db.item(10, "show", "Severance")
            db.item(11, "season", "Season 1", parent = 10, season = 1)
            for (e in 1..3) db.item(100 + e, "episode", "E$e", parent = 11, season = 1, episode = e)
            db.item(40, "artist", "Joni")
            db.item(30, "album", "Blue", parent = 40)
            db.item(7, "song", "River", parent = 30)
            db.execute("UPDATE item SET artist_id = ? WHERE id = ?", idBytes(41), idBytes(7))
            db.item(90, "channel", "Tom")
            db.item(9, "video", "Vlog", parent = 90)
            db.art(10, poster = "sev", backdrop = "sev-wide")
            db.art(101, poster = "e1")
            db.art(102, poster = "e2")
        }
    }
    private val queue = ActionQueue(replica, server.api(), debounce = { awaitCancellation() })
    private val offline = OfflineLibrary(store, replica, me) { unreachable }
    private val scope = CoroutineScope(Job())

    @After fun cancel() = scope.cancel()

    private fun onDevice(target: Int, vararg titles: Pair<Int, Kind>) {
        store.put(
            me,
            DownloadTarget(itemId = uid(target)),
            "x",
            DownloadQuality.original,
            titles.map { (id, kind) ->
                DownloadTitle(
                    uid(id),
                    kind,
                    uid(1),
                    available = true,
                    watched = false,
                    positionMs = 0,
                    runtimeMs = 100_000,
                )
            },
        )
        titles.forEach { (id, _) ->
            store.media("$id.mp4").apply { parentFile!!.mkdirs() }.writeText("media")
            store.setTitle(uid(id)) { it.copy(state = TitleState.OnDevice, file = "$id.mp4") }
        }
    }

    /** Two of Severance's three episodes and Dune. */
    private fun library() {
        onDevice(10, 101 to Kind.episode, 103 to Kind.episode)
        onDevice(2, 2 to Kind.movie)
    }

    private fun player(item: Int, preferLocal: Boolean = true) =
        PlayerModel(
            server.api(),
            me,
            uid(item),
            PlayerModelTest.Output(),
            PlayerModelTest.Capabilities(DeviceFacts(emptyList(), null, emptyList(), PathFacts())),
            scope,
            local = store.local(me, uid(item)),
            preferLocal = preferLocal,
            offline = offline,
            queue = queue,
        )

    private suspend fun queued() = replica.read { db ->
        db.rows("SELECT operation_id FROM queue.action ORDER BY seq") { it.getText(0) }
    }

    private suspend fun queuedFor(item: Int) = replica.read { db ->
        db.rows(
            "SELECT operation_id || ' ' || path || ' ' || " +
                "COALESCE(json_extract(CAST(body AS TEXT), '$.positionMs'), 'null') " +
                "FROM queue.action WHERE path LIKE ? ORDER BY seq",
            "%/${uid(item)}",
        ) {
            it.getText(0)
        }
    }

    private suspend fun watched(item: Int) = replica.read { db ->
        db.rows(
                "SELECT position_ms, watched FROM watch_state WHERE account_id = ? AND item_id = ?",
                idBytes(1),
                idBytes(item),
            ) {
                it.getLong(0) to (it.getLong(1) == 1L)
            }
            .singleOrNull()
    }

    @Test
    fun outOfReachShuffleTakesOnlyWhatIsOnTheDevice() {
        library()
        val kept =
            listOf(101, 102, 103).map {
                Serializer.kotlinxSerializationJson.decodeFromString(
                    Item.serializer(),
                    Json.item(uid(it), "episode", parent = 11, season = 1, episode = it - 100),
                )
            }
        assertEquals(listOf(uid(101), uid(103)), offline.playable(kept).map { it.id })
        unreachable = false
        assertEquals(listOf(101, 102, 103).map(::uid), offline.playable(kept).map { it.id })
    }

    @Test
    fun playableIdsAreTheTitlesAndTheContainersAboveThem() = runBlocking {
        library()
        onDevice(30, 7 to Kind.song)
        onDevice(9, 9 to Kind.video)
        assertEquals(
            setOf(2, 10, 11, 101, 103, 7, 30, 40, 41, 9, 90).map(::uid).toSet(),
            offline.playableIds(),
        )
    }

    @Test
    fun theArtOfWhatIsOnTheDeviceIsKeptWithItAndArtNoneNeedsGoes() = runBlocking {
        library()
        for (name in listOf("sev", "e1")) server.on("GET /artwork/w500/$name.jpg", body = name)
        server.on("GET /artwork/w1280/sev-wide.jpg", body = "wide")
        val stale = store.art(address("gone")).apply { parentFile!!.mkdirs() }
        stale.writeText("old")
        store.keepArt(server.api(), replica)
        assertEquals("sev", store.art(address("sev")).readText())
        assertEquals("wide", store.art(address("sev-wide", "w1280")).readText())
        assertEquals("e1", store.art(address("e1")).readText())
        assertFalse("an episode not on the device keeps none", store.art(address("e2")).exists())
        assertFalse(stale.exists())
        val asked = server.calls.size
        store.keepArt(server.api(), replica)
        assertEquals("what is kept is not asked for again", asked, server.calls.size)
    }

    @Test
    fun withNoReplicaYetNothingIsPlayableAndTheArtStays() = runBlocking {
        library()
        val held = store.art(address("sev")).apply { parentFile!!.mkdirs() }
        held.writeText("sev")
        replica.close()
        assertEquals(emptySet<String>(), offline.playableIds())
        store.keepArt(server.api(), replica)
        assertTrue(held.exists())
    }

    @Test
    fun aLocalCopyPlaysWithNoSessionAndQueuesWhereItWasLeft() = runBlocking {
        library()
        val model = player(2)
        val output = model.output as PlayerModelTest.Output
        model.start(5_000)
        assertTrue(model.isLocal)
        assertEquals(store.local(me, uid(2))!!.file.toURI().toString(), output.loads.single().first)
        assertEquals(5_000L, output.loads.single().second)
        output.positionMs = 40_000
        model.stop()
        assertTrue(server.calls.isEmpty())
        assertEquals(listOf("putWatchState"), queued())
        assertEquals(40_000L to false, watched(2))
    }

    @Test
    fun aLocalCopyOpenedAndLeftWithinFiveSecondsIsNotInProgress() = runBlocking {
        library()
        val model = player(2)
        model.start(0)
        (model.output as PlayerModelTest.Output).positionMs = 4_999
        model.stop()
        assertEquals(0L to false, watched(2))
    }

    @Test
    fun eachNewPositionReplacesTheOneStillQueuedSoTheLastOneAtPauseIsSent() = runBlocking {
        library()
        queue.putWatchState(true, item = uid(101), profileId = me)
        val model = player(2)
        val output = model.output as PlayerModelTest.Output
        model.start(0)
        for (ms in listOf(10_000L, 20_000L, 30_000L)) {
            output.positionMs = ms
            model.tick()
        }
        output.positionMs = 35_000
        model.reportPosition()
        model.stop()

        assertEquals(
            listOf("putWatchState /profiles/$me/watch-state/${uid(101)} null"),
            queuedFor(101),
        )
        assertEquals(
            "one position pending for the title: the last",
            listOf("putWatchState /profiles/$me/watch-state/${uid(2)} 35000"),
            queuedFor(2),
        )
        assertEquals(35_000L to false, watched(2))
    }

    @Test
    fun aTickPastNinetyPercentCountsOnePlayAndKeepsTheFileUntilPlaybackStops() = runBlocking {
        library()
        store.setSettings(me, ProfileDownloadSettings(keep = mapOf(uid(1) to false)))
        val model = player(101)
        model.start(0)
        (model.output as PlayerModelTest.Output).positionMs = 95_000
        model.tick()
        model.tick()
        assertEquals("one finished play, counted once", listOf("recordPlay"), queued())
        assertEquals(0L to true, watched(101))
        assertNotNull("the file under the player stays", store.local(me, uid(101)))
        model.stop()
        assertEquals(listOf("recordPlay"), queued())
        assertNull("once stopped, the keep policy removes it", store.local(me, uid(101)))
    }

    @Test
    fun preferLocalOffStreamsWhileTheServerAnswers() = runBlocking {
        library()
        unreachable = false
        server.on("POST /playback/sessions", 500, """{"code":"internal","message":"x"}""")
        val model = player(2, preferLocal = false)
        model.start(0)
        assertFalse(model.isLocal)
        assertEquals(1, server.called("POST /playback/sessions").size)
    }
}
