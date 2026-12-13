package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.PlaylistEntryKind
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.SmartField
import enterprises.legitimate.rabbitears.api.models.StationTiming
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Avery (1) owns Clips (3, youtube) and Movie night (4, movies). Workbench Weekly (60) has Gears
 * (71, published first) and Dishwasher (70); Dune (20) is a movie.
 */
class YouTubePlaylistsTest {
    private lateinit var synced: SyncedReplica
    private lateinit var model: PlaylistsModel

    @Before
    fun setUp() = runBlocking {
        synced = SyncedReplica.open { db ->
            db.account(1, "Avery")
            db.library(4, "youtube")
            db.channel(60, "Workbench Weekly")
            db.video(
                70,
                "Dishwasher",
                channel = 60,
                published = "2026-11-14T00:00:00Z",
                durationMs = 600_000,
            )
            db.video(
                71,
                "Gears",
                channel = 60,
                published = "2026-11-01T00:00:00Z",
                durationMs = 300_000,
            )
            db.item(20, "movie", "Dune", rating = "PG-13")
            db.playlist(3, "Clips", kind = "youtube")
            db.playlist(4, "Movie night")
        }
        model = synced.playlists()
        model.load()
    }

    @After fun tearDown() = runBlocking { synced.remove() }

    @Test
    fun aYouTubePlaylistTakesVideosAndChannelsWithNoEdition() = runBlocking {
        assertEquals(listOf(uid(3)), model.editable(PlaylistKind.youtube).map { it.id })
        assertTrue(model.error, model.add(uid(70), uid(3)))
        assertNull(
            "a video plays no named edition",
            synced.lastBody()!!["editionId"]?.jsonPrimitive?.contentOrNull,
        )
        assertTrue(model.add(uid(60), uid(3)))
        assertEquals(uid(60), synced.lastBody()!!["itemId"]?.jsonPrimitive?.content)
        val clips = model.playlists.first { it.id == uid(3) }
        assertEquals("the video, then the channel's two", 3, clips.itemCount)
        assertEquals(1_500_000L, clips.durationMs)
    }

    @Test
    fun eachKindRefusesTheOthersItems() = runBlocking {
        assertFalse(model.add(uid(20), uid(3)))
        assertEquals("The item does not belong in this kind of playlist.", model.error)
        assertFalse(model.add(uid(70), uid(4)))
        assertFalse(model.add(uid(60), uid(4)))
        assertEquals(emptyList<String>(), synced.queued())
    }

    @Test
    fun entriesCarryTheirVideoOrChannelAndThePlayOrderItsVideos() = runBlocking {
        synced.replica.write { db ->
            db.entry(40, playlist = 3, item = 70, rank = "a0")
            db.entry(41, playlist = 3, item = 60, rank = "a1")
        }
        val (video, channel) = model.entries(uid(3))!!
        assertEquals(PlaylistEntryKind.video, video.kind)
        assertEquals("Dishwasher", video.video?.title)
        assertNull(video.item)
        assertEquals("Dishwasher", video.title)
        assertEquals("Workbench Weekly · 10m", video.caption(Catalog()))
        assertEquals(uid(70), video.artId)
        assertEquals(PlaylistEntryKind.channel, channel.kind)
        assertEquals("Workbench Weekly", channel.channel?.title)
        assertEquals("Workbench Weekly", channel.title)
        assertEquals("2 videos", channel.caption(Catalog()))
        assertEquals(uid(60), channel.artId)

        val rows = model.playOrder(uid(3))!!
        assertEquals(
            "a channel by publish date, oldest first",
            ids(70, 71, 70),
            rows.map { it.itemId },
        )
        assertEquals(listOf("Dishwasher", "Gears", "Dishwasher"), rows.map { it.video?.title })
        assertTrue(rows.all { it.kind == PlaylistEntryKind.video && it.item == null })
        assertEquals(listOf(600_000L, 300_000L, 600_000L), rows.map { it.durationMs })

        val run = PlaylistRun(uid(3), rows, 1)
        assertEquals("Gears", run.upNext.title)
        val next = synced.replica.read { UpNext.next(uid(71), run, uid(1), it) }!!
        assertEquals("Dishwasher", next.title)
        assertEquals(2, next.run?.index)
    }

    @Test
    fun youTubeRulesTestEachVideoAndItsChannel() {
        assertEquals(
            listOf(
                SmartField.title,
                SmartField.channel,
                SmartField.duration,
                SmartField.watched,
                SmartField.playCount,
                SmartField.favorite,
                SmartField.added,
                SmartField.published,
                SmartField.lastPlayed,
                SmartField.favorited,
            ),
            SmartCatalog.fields(PlaylistKind.youtube),
        )
        assertEquals("Channel", SmartCatalog.label(SmartField.channel))
        assertEquals(SmartType.Text, SmartCatalog.type(SmartField.channel))
        assertEquals("Published", SmartCatalog.label(SmartField.published))
        assertEquals(SmartType.Number, SmartCatalog.type(SmartField.published))
        assertEquals("days", SmartCatalog.unit(SmartField.published))
        val draft = SmartDraft(PlaylistKind.youtube)
        assertTrue(SmartField.published in draft.orderFields)
        draft.sortBy(SmartField.published)
        assertEquals("most recent first" to "least recent first", draft.directions)
    }

    private fun ids(vararg n: Int) = n.map(::uid)
}

/** Reads at 15:12 UTC on Sunday 15 November 2026, of [stationHousehold]. */
class YouTubeStationsTest {
    private val fixture = ReplicaFixture()

    @After fun tearDown() = runBlocking { fixture.remove() }

    @Test
    fun aYouTubeStationIsNamedWatchedAndPlaysItsVideos() = runBlocking {
        val replica = fixture.stationHousehold { db ->
            db.library(4, "youtube")
            db.channel(60, "Workbench Weekly")
            db.video(70, "Dishwasher", channel = 60, durationMs = 600_000)
            db.station(12, "Shop", kind = "youtube", timing = "continuous")
            db.entry(3, station = 12, item = 70)
            db.program(
                40,
                12,
                70,
                edition = 70,
                starts = "2026-11-15T15:10:00Z",
                ends = "2026-11-15T15:20:00Z",
            )
        }
        val model = stationsModel(replica)
        val shop = model.get(uid(12))!!
        assertEquals(PlaylistKind.youtube, shop.kind)
        assertEquals("YouTube: Shop", Stations.onNowName(shop))
        assertEquals("Watch YouTube: Shop", Stations.onNowLabel(shop))
        val now = shop.onAir.now!!
        assertEquals(PlaylistEntryKind.video, now.kind)
        assertEquals("Dishwasher", now.video?.title)
        assertNull(now.item)
        assertEquals("Dishwasher", now.title)
        assertEquals(StationTiming.continuous, Stations.timing(PlaylistKind.youtube))

        val made = model.create("Clips", PlaylistKind.youtube)!!
        assertEquals(StationTiming.continuous, made.timing)
        assertEquals(listOf(uid(12), made.id), model.mine(PlaylistKind.youtube).map { it.id })
    }
}
