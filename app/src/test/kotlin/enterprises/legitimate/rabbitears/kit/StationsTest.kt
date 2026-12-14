package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryKind
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.Station
import enterprises.legitimate.rabbitears.api.models.StationInput
import enterprises.legitimate.rabbitears.api.models.StationOnAir
import enterprises.legitimate.rabbitears.api.models.StationOrder
import enterprises.legitimate.rabbitears.api.models.StationProgram
import enterprises.legitimate.rabbitears.api.models.StationStatus
import enterprises.legitimate.rabbitears.api.models.StationTimeRange
import enterprises.legitimate.rabbitears.api.models.StationTiming
import enterprises.legitimate.rabbitears.api.models.StationVisibility
import enterprises.legitimate.rabbitears.api.models.Weekday
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Collections
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json as KJson
import kotlinx.serialization.json.JsonNull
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

/** JSON for stations, with every required field. */
object StationJson {
    fun program(
        id: String,
        title: String,
        starts: String,
        ends: String,
        kind: String = "movie",
        show: String? = null,
    ): String {
        val described =
            if (kind == "song") """"song":${MusicJson.song(id, title = title)}"""
            else
                """"item":${Json.item(id, kind, title)}""" +
                    (show?.let { ""","show":${Json.item("90", "show", it)}""" } ?: "")
        return """{"itemId":$id,"editionId":"${id}0","kind":"$kind","startsAt":"$starts",""" +
            """"endsAt":"$ends","durationMs":6000000,$described}"""
    }

    /** [upNext] defaults to [next] alone; the server sends [next] as its first. */
    fun onAir(
        status: String,
        now: String? = null,
        next: String? = null,
        position: Long? = null,
        upNext: List<String> = listOfNotNull(next),
    ) =
        """{"status":"$status","upNext":[${upNext.joinToString(",")}]""" +
            (now?.let { ""","now":$it""" } ?: "") +
            (position?.let { ""","positionMs":$it""" } ?: "") +
            (next?.let { ""","next":$it""" } ?: "") +
            "}"

    fun station(
        id: String,
        onAir: String,
        name: String = "The Big Screen",
        kind: String = "movies",
        visibility: String = "household",
        order: String = "playlist",
        days: String = "[]",
        times: String = "[]",
        rating: String? = null,
        timing: String = "hour",
        smart: Boolean = false,
        mine: Boolean = true,
    ) =
        """{"id":$id,"name":"$name","kind":"$kind","ownerId":"1","householdId":"1","playlistId":"12",""" +
            """"smart":$smart,"mine":$mine,""" +
            """"order":"$order","visibility":"$visibility","timing":"$timing","days":$days,""" +
            """"times":$times,""" +
            """"onAir":$onAir,"createdAt":"${Json.T}","modifiedAt":"${Json.T}"""" +
            (rating?.let { ""","rating":"$it"""" } ?: "") +
            "}"

    fun stream(session: Long, position: Long) =
        """{"sessionId":$session,"entry":{"position":0,"verdict":"direct_play","videoAction":"copy",""" +
            """"audioAction":"copy","subtitleAction":"none","bad":false},""" +
            """"streamUrl":"/api/v2/streams/s$session/file","mediaFileId":"1","streamKind":"file","positionMs":$position,""" +
            """"negotiated":{"verdict":"direct_play","width":1920,"height":1080,"bitrate":8000000},""" +
            """"rungs":[],"sidecars":[]}"""

    fun playback(session: Long, position: Long, onAir: String) =
        """{"stream":${stream(session, position)},"onAir":$onAir}"""

    fun offAir(resumesAt: String?) =
        """{"code":"off_air","message":"nothing is on this station now"""" +
            (resumesAt?.let { ""","resumesAt":"$it"""" } ?: "") +
            "}"

    inline fun <reified T> decode(json: String): T =
        Serializer.kotlinxSerializationJson.decodeFromString(json)

    /** A Friday: 20:00 to 21:00 UTC is 15:00 to 16:00 in New York. */
    const val NOW_ENDS = "2025-01-03T21:00:00Z"
    val lantern = program("7", "The Lantern Keeper", "2025-01-03T19:00:00Z", NOW_ENDS)
    val salt = program("8", "Salt and Ember", NOW_ENDS, "2025-01-03T23:18:00Z")
}

class StationCaptionTest {
    private val york = ZoneId.of("America/New_York")

    private fun lines(onAir: String, kind: PlaylistKind = PlaylistKind.movies, locale: Locale) =
        Stations.caption(StationJson.decode<StationOnAir>(onAir), kind, york, locale)

    @Test
    fun aStatusThisBuildLacksNamesNothing() {
        assertEquals(
            emptyList<String>(),
            lines(StationJson.onAir("hologram"), locale = Locale.US),
        )
    }

    @Test
    fun aKindOrTimingThisBuildLacksHasNoPrefixNameOrDefault() {
        val station =
            StationJson.decode<Station>(
                StationJson.station(
                    "3",
                    StationJson.onAir("off_schedule"),
                    name = "Marvel",
                    kind = "hologram",
                    timing = "hologram",
                ),
            )
        assertEquals(PlaylistKind.unknown_default_open_api, station.kind)
        assertEquals("Marvel", Stations.onNowName(station))
        assertNull(Stations.timing(PlaylistKind.unknown_default_open_api))
        assertEquals("", Stations.timingName(StationTiming.unknown_default_open_api))
    }

    @Test
    fun onAirNamesWhatIsOnAndWhatIsNextInTheDevicesZoneAndLocale() {
        val onAir = StationJson.onAir("on_air", StationJson.lantern, StationJson.salt, 4_320_000)
        assertEquals(
            listOf("On now: The Lantern Keeper", "Next: Salt and Ember at 16:00"),
            lines(onAir, locale = Locale.UK),
        )
        val us = lines(onAir, locale = Locale.US)[1]
        assertTrue(us, us.startsWith("Next: Salt and Ember at 4:00") && us.endsWith("PM"))
    }

    @Test
    fun betweenProgramsNamesTheNextAndOffScheduleTheDayItIsBack() {
        val moon =
            StationJson.program("9", "Moon Pie", StationJson.NOW_ENDS, "2025-01-03T22:30:00Z")
        assertEquals(
            listOf("Up next at 16:00: Moon Pie"),
            lines(StationJson.onAir("between_programs", next = moon), locale = Locale.UK),
        )
        // 03:00 UTC on Saturday is still Friday evening in New York.
        val late =
            StationJson.program("9", "Moon Pie", "2025-01-04T03:00:00Z", "2025-01-04T04:30:00Z")
        assertEquals(
            listOf("Back Friday at 22:00"),
            lines(StationJson.onAir("off_schedule", next = late), locale = Locale.UK),
        )
        assertEquals(
            listOf("Nothing scheduled"),
            lines(StationJson.onAir("off_schedule"), locale = Locale.UK),
        )
    }

    @Test
    fun aMusicStationsNextHasNoTimeAndAnEpisodeIsNamedWithItsShow() {
        val song = { id: String, title: String ->
            StationJson.program(id, title, StationJson.NOW_ENDS, StationJson.NOW_ENDS, "song")
        }
        val onAir =
            StationJson.onAir("on_air", song("21", "Paper Lanterns"), song("22", "Slow Tide"), 1000)
        assertEquals(
            listOf("On now: Paper Lanterns", "Next: Slow Tide"),
            lines(onAir, PlaylistKind.music, Locale.UK),
        )
        val episode =
            StationJson.program(
                "31",
                "Sleepytime",
                StationJson.NOW_ENDS,
                "2025-01-03T21:30:00Z",
                "episode",
                show = "Bluey",
            )
        assertEquals("Bluey · Sleepytime", StationJson.decode<StationProgram>(episode).title)
    }
}

class HomeOnNowTileTest {
    private fun station(kind: String, name: String) =
        StationJson.decode<Station>(
            StationJson.station("1", StationJson.onAir("off_schedule"), name = name, kind = kind),
        )

    @Test
    fun namesTheStationWithItsKindAndSaysItTunesIn() {
        assertEquals("Movies: Marvel", Stations.onNowName(station("movies", "Marvel")))
        assertEquals("TV: Cartoons", Stations.onNowName(station("tv", "Cartoons")))
        assertEquals("Music: Radio", Stations.onNowName(station("music", "Radio")))
        assertEquals("Watch Movies: Marvel", Stations.onNowLabel(station("movies", "Marvel")))
        assertEquals("Listen to Music: Radio", Stations.onNowLabel(station("music", "Radio")))
    }

    @Test
    fun theBarIsTheLivePositionOverTheProgramsLengthElseNone() {
        fun fraction(onAir: String) =
            Stations.onNowFraction(StationJson.decode<StationOnAir>(onAir))
        // The fixtures' programs run 6,000,000 ms.
        assertEquals(
            0.25,
            fraction(StationJson.onAir("on_air", StationJson.lantern, position = 1_500_000))!!,
            0.0001,
        )
        assertEquals(
            1.0,
            fraction(StationJson.onAir("on_air", StationJson.lantern, position = 9_000_000))!!,
            0.0,
        )
        assertNull(fraction(StationJson.onAir("on_air", StationJson.lantern)))
        assertNull(fraction(StationJson.onAir("between_programs", next = StationJson.salt)))
    }
}

/** Reads at 15:12 UTC on Sunday 15 November 2026, of [stationHousehold]. */
class StationsModelTest {
    private val fixture = ReplicaFixture()
    private val server = FakeServer()

    @After fun tearDown() = runBlocking { fixture.remove() }

    private fun at(instant: String) = ReplicaRows.instant(ms(instant))

    private suspend fun list(model: StationsModel, kind: PlaylistKind? = null): List<String> {
        model.load(kind)
        return (if (kind == null) model.stations else model.of(kind)).map { it.id }
    }

    private fun ids(vararg n: Int) = n.map(::uid)

    @Test
    fun aListIsTheStationsSharedWithTheProfileByNameOfItsKind() = runBlocking {
        val replica = fixture.stationHousehold()
        val model = stationsModel(replica, server = server)
        assertEquals(ids(8, 5, 11, 10), list(model))
        assertEquals(ids(5, 11), list(model, PlaylistKind.movies))
        assertTrue(model.loaded)
        assertNull(model.error)
        assertEquals(ids(8, 7, 5, 10), list(stationsModel(replica, profile = 2)))
        assertTrue("nothing is asked of the server", server.calls.isEmpty())
    }

    @Test
    fun loadingOneKindKeepsTheOthers() = runBlocking {
        val model = stationsModel(fixture.stationHousehold())
        model.load(PlaylistKind.movies)
        assertEquals(ids(5, 11), model.stations.map { it.id })
        model.load(PlaylistKind.music)
        assertEquals(ids(5, 11, 8), model.stations.map { it.id })
    }

    /**
     * Another household's station arrives with its playlist and programs, its owner unseen, and is
     * not mine.
     */
    @Test
    fun aServerWideStationOfAnotherHouseholdIsNotMine() = runBlocking {
        val replica = fixture.stationHousehold { db ->
            db.station(14, "Far Away", owner = null, visibility = "server")
            db.entry(6, station = 14, item = 22)
            db.program(42, 14, 22, starts = "2026-11-15T15:00:00Z", ends = "2026-11-15T16:30:00Z")
            db.station(15, "Next Door", owner = null, visibility = "household")
        }
        val model = stationsModel(replica)
        assertEquals(ids(8, 14, 5, 11, 10), list(model))
        val far = model.get(uid(14))!!
        assertEquals(false, far.mine)
        assertTrue(model.mine(PlaylistKind.movies).none { it.id == uid(14) })
        assertEquals(uid(22), far.onAir.now?.itemId)
        assertEquals(
            ids(22),
            model.schedule(uid(14), LocalDate.of(2026, 11, 15))?.map { it.itemId },
        )
        assertEquals(
            "a kid sees it by its play order",
            ids(14),
            list(stationsModel(replica, profile = 3), PlaylistKind.movies),
        )
        assertNull("another household's own", model.get(uid(15)))
    }

    /**
     * Mine is owner_id being the profile; the owner and its household are named only to a profile
     * that sees the owner, the profile itself always.
     */
    @Test
    fun aStationIsMineByItsOwnerAndNamesAnOwnerOnlyToAProfileThatSeesIt() = runBlocking {
        val replica = fixture.stationHousehold()
        fun owners(station: Station) = station.ownerId to station.householdId
        // One replica serves one active profile at a time: read as each in turn.
        val avery = stationsModel(replica)
        assertEquals(true, avery.get(uid(5))!!.mine)
        assertEquals(false, avery.get(uid(10))!!.mine)
        assertEquals(uid(1) to uid(7), owners(avery.get(uid(5))!!))
        assertEquals(
            "Avery does not see Remy",
            PlaylistRows.NOBODY to PlaylistRows.NOBODY,
            owners(avery.get(uid(10))!!),
        )
        val robin = stationsModel(replica, profile = 2)
        assertEquals(false, robin.get(uid(5))!!.mine)
        assertEquals(uid(1) to uid(7), owners(robin.get(uid(5))!!))
        assertEquals(uid(5) to uid(9), owners(robin.get(uid(10))!!))
    }

    @Test
    fun aStationReadsAsTheServerAnswersIt() = runBlocking {
        val station = stationsModel(fixture.stationHousehold()).get(uid(5))!!
        assertEquals("The Big Screen", station.name)
        assertEquals(PlaylistKind.movies, station.kind)
        assertEquals(true, station.mine)
        assertEquals(uid(105), station.playlistId)
        assertEquals(StationOrder.random, station.order)
        assertEquals(StationVisibility.household, station.visibility)
        assertEquals(StationTiming.hour, station.timing)
        assertEquals("PG-13", station.rating)
        assertEquals(false, station.smart)
        assertEquals(listOf(Weekday.monday, Weekday.friday), station.days)
        assertEquals(
            listOf(
                StationTimeRange("10:00", "11:00", uid(51)),
                StationTimeRange("22:00", "02:00", uid(50)),
            ),
            station.times,
        )
        assertEquals("/api/v2/stations/${uid(5)}/image?v=${uid(77)}", station.imageUrl)
        assertEquals(at("2026-01-01T00:00:00Z"), station.createdAt)
        assertEquals(at("2026-01-02T00:00:00Z"), station.modifiedAt)
        assertNull(station.createdBy)
        val onAir = station.onAir
        assertEquals(StationStatus.on_air, onAir.status)
        assertEquals(uid(20), onAir.now?.itemId)
        assertEquals("PG-13", onAir.now?.item?.metadata?.contentRating)
        assertEquals(112 * 60_000L, onAir.now?.durationMs)
        assertEquals(at("2026-11-15T14:00:00Z"), onAir.now?.startsAt)
        assertEquals(at("2026-11-15T15:52:00Z"), onAir.now?.endsAt)
        assertEquals(72 * 60_000L, onAir.positionMs)
        assertEquals(uid(21), onAir.next?.itemId)
        assertEquals(ids(21, 23, 22), onAir.upNext.map { it.itemId })
        val episode = onAir.upNext[1]
        assertEquals(PlaylistEntryKind.episode, episode.kind)
        assertEquals("Hatchlings", episode.item?.parsedTitle)
        assertEquals("an episode's show is its season's parent", uid(90), episode.show?.id)
        assertNull(episode.song)
    }

    @Test
    fun aSongIsAnsweredAsMusicAnswersIt() = runBlocking {
        val station = stationsModel(fixture.stationHousehold()).get(uid(8))!!
        assertEquals(PlaylistKind.music, station.kind)
        assertNull(station.imageUrl)
        assertNull(station.rating)
        val song = station.onAir.now?.song!!
        assertNull(station.onAir.now?.item)
        assertEquals(PlaylistEntryKind.song, station.onAir.now?.kind)
        assertEquals(uid(30), song.id)
        assertEquals(uid(50), song.albumId)
        assertEquals("In Rainbows", song.albumTitle)
        assertEquals(uid(40), song.albumArtistId)
        assertEquals(uid(40), song.artistId)
        assertEquals("Radiohead", song.artistName)
        assertEquals("Paper Lanterns", song.title)
        assertEquals(uid(3), song.libraryId)
        assertEquals(1, song.discNumber)
        assertEquals(4, song.trackNumber)
        assertEquals(240_000L, song.durationMs)
        assertEquals(2007, song.year)
        assertEquals("flac", song.codec)
        assertTrue(song.lossless)
        assertEquals(2 * 60_000L, station.onAir.positionMs)
    }

    @Test
    fun nothingOnIsBetweenProgramsInsideTheScheduleAndOffScheduleOutsideIt() = runBlocking {
        val replica = fixture.stationHousehold()
        val model = stationsModel(replica)
        val zebra = model.get(uid(10))!!
        assertEquals(StationStatus.off_schedule, zebra.onAir.status)
        assertNull(zebra.onAir.now)
        assertNull(zebra.onAir.positionMs)
        assertEquals(emptyList<StationProgram>(), zebra.onAir.upNext)
        assertEquals(StationStatus.between_programs, model.get(uid(11))!!.onAir.status)
        val late = stationsModel(replica, now = "2026-11-15T20:30:00Z").get(uid(10))!!
        assertEquals(StationStatus.between_programs, late.onAir.status)
    }

    @Test
    fun aScheduleOpensOnItsDaysAndARangeRunsPastMidnight() {
        val saturdayLate = listOf(6)
        val lateNight = listOf(1320 to 120)
        fun open(days: List<Int>, times: List<Pair<Int, Int>>, at: String) =
            StationRows.open(days, times, Instant.parse(at), ZoneOffset.UTC)
        assertTrue(
            "Saturday's range runs into Sunday",
            open(saturdayLate, lateNight, "2026-11-15T01:00:00Z"),
        )
        assertFalse(open(saturdayLate, lateNight, "2026-11-15T02:00:00Z"))
        assertFalse("not on Sunday", open(saturdayLate, lateNight, "2026-11-15T23:30:00Z"))
        assertTrue(open(saturdayLate, lateNight, "2026-11-14T22:00:00Z"))
        assertTrue(
            "a day without ranges is all day",
            open(listOf(0), emptyList(), "2026-11-15T09:00:00Z"),
        )
        assertFalse(open(listOf(0), emptyList(), "2026-11-16T09:00:00Z"))
        assertTrue("continuous", open(emptyList(), emptyList(), "2026-11-16T09:00:00Z"))
        assertTrue(open(emptyList(), listOf(600 to 660), "2026-11-16T10:59:00Z"))
        assertFalse(open(emptyList(), listOf(600 to 660), "2026-11-16T11:00:00Z"))
    }

    /**
     * The days and ranges are read in the zone the model is given, the server's: at 01:00 UTC on
     * Sunday, a Saturday 22:00 to 02:00 range is open in UTC, and it is still 20:00 on Saturday,
     * inside no range, in New York.
     */
    @Test
    fun theDevicesZoneDecidesWhetherAStationIsBetweenProgramsOrOffSchedule() = runBlocking {
        val replica = fixture.stationHousehold { db ->
            db.station(12, "Saturday Late", days = listOf(6), times = listOf(1320 to 120))
        }
        val now = "2026-11-15T01:00:00Z"
        val utc = stationsModel(replica, now = now).get(uid(12))!!
        assertEquals(StationStatus.between_programs, utc.onAir.status)
        val york =
            stationsModel(replica, now = now, zone = ZoneId.of("America/New_York")).get(uid(12))!!
        assertEquals(StationStatus.off_schedule, york.onAir.status)
    }

    /**
     * A kid sees a station only when it may see all its playlist plays, and a profile hiding kids'
     * content one with something else in it.
     */
    @Test
    fun kidsAndProfilesHidingKidsContentSeeStationsByTheirPlayOrder() = runBlocking {
        val replica = fixture.stationHousehold { db ->
            db.station(12, "Kids corner")
            db.entry(3, station = 12, item = 21)
            db.entry(4, station = 12, item = 22)
            db.program(40, 12, 20, starts = "2026-11-15T15:00:00Z", ends = "2026-11-15T16:00:00Z")
            db.program(41, 12, 22, starts = "2026-11-15T16:00:00Z", ends = "2026-11-15T17:30:00Z")
            db.station(13, "Tots")
            db.entry(5, station = 13, item = 22)
        }
        val kid = stationsModel(replica, profile = 3)
        assertEquals(ids(12, 13), list(kid, PlaylistKind.movies))
        val corner = kid.get(uid(12))!!
        assertEquals(
            "a program the kid may not see is left out",
            StationStatus.between_programs,
            corner.onAir.status,
        )
        assertNull(corner.onAir.now)
        assertEquals(ids(22), corner.onAir.upNext.map { it.itemId })
        assertNull(kid.get(uid(5)))
        assertEquals(ids(12, 5), list(stationsModel(replica, profile = 4), PlaylistKind.movies))
    }

    @Test
    fun aCoverOfATitleShowsWhileItIsInThePlaylistAndSeen() = runBlocking {
        val replica = fixture.stationHousehold { db ->
            db.stationCover(78, station = 11, item = 21)
            db.entry(6, station = 11, item = 21)
            db.stationCover(79, station = 10, item = 21)
            db.station(12, "Kids corner")
            db.entry(3, station = 12, item = 21)
            db.entry(4, station = 12, item = 22)
            db.stationCover(80, station = 12, item = 22)
        }
        val model = stationsModel(replica)
        assertEquals(
            listOf(
                "/api/v2/stations/${uid(11)}/image?v=${uid(78)}",
                null,
                "/api/v2/stations/${uid(12)}/image?v=${uid(80)}",
            ),
            listOf(11, 10, 12).map { model.get(uid(it))?.imageUrl },
        )
        assertNull(
            "Moon Pie is kids' content, which Jo hides",
            stationsModel(replica, profile = 4).get(uid(12))!!.imageUrl,
        )
    }

    @Test
    fun aProgramNamesItsEditionOnlyBesideAnother() = runBlocking {
        val replica = fixture.stationHousehold { db ->
            db.cut(200, item = 20, runtime = 7_200_000)
            db.cut(201, item = 20, fileMs = 8_970_000)
            db.cut(210, item = 21, tag = "Director's Cut")
            db.cut(211, item = 21)
            db.cut(220, item = 22)
            for ((program, edition) in listOf(20 to 201, 21 to 211, 23 to 210, 22 to 220)) db
                .execute(
                    "UPDATE station_program SET edition_id = ? WHERE id = ?",
                    idBytes(edition),
                    idBytes(program),
                )
            db.execute(
                "UPDATE station_program SET item_id = ? WHERE id = ?",
                idBytes(21),
                idBytes(23),
            )
        }
        val onAir = stationsModel(replica).get(uid(5))!!.onAir
        assertEquals(uid(201), onAir.now?.editionId)
        assertEquals(
            "two untagged cuts are named by length",
            "150-minute cut",
            onAir.now?.editionName,
        )
        assertEquals(
            listOf("Standard", "Director's Cut", null),
            onAir.upNext.map { it.editionName },
        )
    }

    @Test
    fun theScheduleIsTheProgramsOverlappingTheDayInThisDevicesZone() = runBlocking {
        val replica = fixture.stationHousehold { db ->
            db.program(18, 5, 22, starts = "2026-11-14T23:00:00Z", ends = "2026-11-15T00:30:00Z")
            db.program(24, 5, 22, starts = "2026-11-16T00:30:00Z", ends = "2026-11-16T02:00:00Z")
        }
        val day = LocalDate.of(2026, 11, 15)
        assertEquals(
            "from the one that started yesterday",
            ids(22, 21, 20, 21, 23, 22),
            stationsModel(replica).schedule(uid(5), day)?.map { it.itemId },
        )
        val west = stationsModel(replica, zone = ZoneId.of("America/Los_Angeles"))
        assertEquals(
            "the device's day, 08:00 to 08:00 UTC",
            listOf(
                    "2026-11-15T12:00:00Z",
                    "2026-11-15T14:00:00Z",
                    "2026-11-15T16:00:00Z",
                    "2026-11-15T18:30:00Z",
                    "2026-11-15T19:00:00Z",
                    "2026-11-16T00:30:00Z",
                )
                .map(::at),
            west.schedule(uid(5), day)?.map { it.startsAt },
        )
        assertEquals(
            "another day's",
            ids(22),
            stationsModel(replica).schedule(uid(5), day.plusDays(1))?.map { it.itemId },
        )
        val kid = stationsModel(replica, profile = 3)
        assertNull(kid.schedule(uid(5), day))
        assertEquals(ids(30), kid.schedule(uid(8), day)?.map { it.itemId })
    }

    @Test
    fun aStationOnRulesIsNotOfferedToAddTo() = runBlocking {
        val replica = fixture.stationHousehold { db ->
            db.execute(
                "INSERT INTO smart_list(id, playlist_id, created_at) VALUES (?, ?, 0)",
                idBytes(600),
                idBytes(111),
            )
        }
        val model = stationsModel(replica)
        model.load()
        assertEquals(true, model.stations.single { it.id == uid(11) }.smart)
        assertEquals(ids(5), model.mine(PlaylistKind.movies).map { it.id })
        assertEquals(
            ids(7),
            stationsModel(replica, profile = 2)
                .also { it.load() }
                .mine(PlaylistKind.movies)
                .map { it.id },
        )
    }

    @Test
    fun beforeTheFirstSnapshotNothingIsLoadedOrWrong() = runBlocking {
        val model = stationsModel(fixture.open())
        model.load()
        assertFalse(model.loaded)
        assertNull(model.error)
        assertNull(model.get(uid(5)))
    }
}

/** Edits, queued: each reads back at once, offline too, and replays as the call the app makes. */
class StationsModelWriteTest {
    private val fixture = ReplicaFixture()
    private val server = FakeServer().also { it.before = { throw IOException("offline") } }

    @After fun tearDown() = runBlocking { fixture.remove() }

    /**
     * Offline, a new station shows at once under the ids this device gave it, its playlist its own,
     * and the queued call names the same ids.
     */
    @Test
    fun aCreateShowsAtOnceOfflineUnderItsClientIds() = runBlocking {
        val replica = fixture.stationHousehold()
        val model = stationsModel(replica, server = server)
        val form = StationForm(kind = PlaylistKind.tv)
        form.name = " Late show "
        form.order = StationOrder.random
        form.visibility = StationVisibility.household
        form.continuous = false
        form.days = setOf(Weekday.friday, Weekday.monday)
        form.times = listOf(StationTimeRange("22:00", "02:00"), StationTimeRange("10:00", "11:00"))
        val made = model.save(null, form.input)!!
        assertEquals("Late show", made.name)
        assertEquals(PlaylistKind.tv, made.kind)
        assertEquals(true, made.mine)
        assertEquals(StationOrder.random, made.order)
        assertEquals(StationVisibility.household, made.visibility)
        assertEquals(StationTiming.half_hour, made.timing)
        assertEquals(listOf(Weekday.monday, Weekday.friday), made.days)
        assertEquals(listOf("10:00", "22:00"), made.times.map { it.from })
        assertNull("the server rates it as it schedules", made.rating)
        assertEquals("its programs arrive by sync", emptyList<StationProgram>(), made.onAir.upNext)
        assertEquals(uid(1), made.createdBy)
        assertEquals(uid(1), made.modifiedBy)
        assertEquals(made.createdAt, made.modifiedAt)
        assertTrue(model.stations.contains(made))
        assertEquals(
            listOf(made.id, uid(10)),
            model.also { it.load(PlaylistKind.tv) }.of(PlaylistKind.tv).map { it.id },
        )

        val action = lastAction(replica)
        assertEquals("createStation POST /stations ${uid(1)}", action.queued)
        assertEquals(made.createdAt, action.at)
        val body = action.body
        assertEquals(made.id, body.string("id"))
        assertEquals(made.playlistId, body.string("ownPlaylistId"))
        assertTrue(body.unset("playlistId"))
        assertEquals("tv", body.string("kind"))
        val sent =
            body.getValue("times").jsonArray.associate {
                it.jsonObject.string("from") to it.jsonObject.string("id")
            }
        assertEquals(made.times.associate { it.from to it.id }, sent)
        assertEquals(2, made.times.mapNotNull { it.id }.toSet().size)

        replica.read { db ->
            val stored =
                db.rows(
                        "SELECT playlist_id, created_at, modified_at, created_by, modified_by, rating, " +
                            "loop, typeof(id) = 'blob' AND length(id) = 16 FROM station WHERE id = ?",
                        Uid.bytes(made.id),
                    ) {
                        it.row().values.toList()
                    }
                    .single()
            val ms = action.at.toInstant().toEpochMilli()
            assertEquals(made.playlistId, Uid.text(stored[0] as ByteArray))
            assertEquals(listOf(ms, ms), stored.subList(1, 3))
            assertEquals(
                listOf(uid(1), uid(1)),
                stored.subList(3, 5).map { Uid.text(it as ByteArray) },
            )
            assertNull(stored[5])
            assertNull("the server keeps the loop", stored[6])
            assertEquals("a 16-byte id", 1L, stored[7])
            assertEquals(
                "owned as the server stores it, in the replaced columns too",
                listOf(uid(1), uid(7), uid(1), uid(7)),
                db.rows(
                        "SELECT owner_id, owner_household_id, account_id, household_id " +
                            "FROM station WHERE id = ?",
                        Uid.bytes(made.id),
                    ) {
                        it.row().values.map { v -> Uid.text(v as ByteArray) }
                    }
                    .single(),
            )
            val playlist =
                db.rows(
                        "SELECT owner_id, account_id, name, kind, station_owned, last_played_at, created_at, " +
                            "modified_at, created_by, modified_by FROM playlist WHERE id = ?",
                        Uid.bytes(made.playlistId),
                    ) {
                        it.row().values.map { v -> if (v is ByteArray) Uid.text(v) else v }
                    }
                    .single()
            assertEquals(
                listOf(uid(1), uid(1), "Late show", "tv", 1L, null, ms, ms, uid(1), uid(1)),
                playlist,
            )
            assertEquals(
                listOf(1L, 5L),
                db.rows(
                    "SELECT weekday FROM station_day WHERE station_id = ? ORDER BY weekday",
                    Uid.bytes(made.id),
                ) {
                    it.getLong(0)
                },
            )
        }
        val late = made.times.first { it.from == "22:00" }.id
        val early = made.times.first { it.from == "10:00" }.id
        assertEquals(
            "ranges in the form's order",
            listOf(
                "playlist ${made.playlistId}",
                "station ${made.id}",
                "station_day ${made.id} 1",
                "station_day ${made.id} 5",
                "station_time $late",
                "station_time $early",
            ),
            touched(replica),
        )
        assertTrue("nothing is sent until the queue flushes", server.calls.isEmpty())
    }

    /**
     * A replace keeps the id of a range left as it was, gives a changed one a new id, and rewrites
     * the days; who made it and when stay.
     */
    @Test
    fun aReplaceKeepsAnUnchangedRangesIdAndRewritesTheRest() = runBlocking {
        val replica = fixture.stationHousehold()
        val model = stationsModel(replica, server = server)
        val form = StationForm(model.get(uid(5))!!)
        form.name = "Bigger Screen"
        form.order = StationOrder.playlist
        form.days = setOf(Weekday.sunday)
        form.times = listOf(StationTimeRange("12:00", "13:00"), StationTimeRange("22:00", "02:00"))
        val saved = model.save(uid(5), form.input)!!
        assertEquals(uid(5), saved.id)
        assertEquals("Bigger Screen", saved.name)
        assertEquals("a replace keeps the playlist", uid(105), saved.playlistId)
        assertEquals(StationOrder.playlist, saved.order)
        assertEquals(listOf(Weekday.sunday), saved.days)
        assertEquals(listOf("12:00", "22:00"), saved.times.map { it.from })
        val fresh = saved.times[0].id!!
        assertEquals("22:00 to 02:00 is as it was", uid(50), saved.times[1].id)
        assertFalse(fresh in ids(50, 51))
        assertEquals(at("2026-01-01T00:00:00Z"), saved.createdAt)
        assertNull(saved.createdBy)
        assertEquals(uid(1), saved.modifiedBy)
        assertEquals(
            "The Bigger Screen shows at once",
            saved,
            model.stations.single { it.id == uid(5) },
        )

        val action = lastAction(replica)
        assertEquals("replaceStation PUT /stations/${uid(5)} ${uid(1)}", action.queued)
        assertEquals(saved.modifiedAt, action.at)
        assertTrue(action.body.unset("id"))
        assertTrue(action.body.unset("ownPlaylistId"))
        assertEquals(
            listOf(fresh, uid(50)),
            action.body.getValue("times").jsonArray.map { it.jsonObject.string("id") },
        )
        val ranges = replica.read { db ->
            db.rows("SELECT id FROM station_time WHERE station_id = ?", idBytes(5)) {
                Uid.text(it.getBlob(0))
            }
        }
        assertEquals(setOf(uid(50), fresh), ranges.toSet())
        assertEquals(
            "the old days and ranges too",
            listOf("station ${uid(5)}") +
                listOf(0, 1, 5).map { "station_day ${uid(5)} $it" } +
                listOf("station_time $fresh", "station_time ${uid(50)}", "station_time ${uid(51)}"),
            touched(replica),
        )
        assertTrue(server.calls.isEmpty())
    }

    @Test
    fun aFormWithoutANameSavesNothing() = runBlocking {
        val replica = fixture.stationHousehold()
        val model = stationsModel(replica, server = server)
        assertNull(model.save(null, StationForm(kind = PlaylistKind.movies).input))
        assertEquals(emptyMap<String, String>(), model.fieldErrors)
        assertEquals(emptyList<String>(), queued(replica))
    }

    @Test
    fun aStationIsMadeForAKindAndAddedToByItsOwnersOnly() = runBlocking {
        val replica = fixture.stationHousehold()
        val model = stationsModel(replica, server = server)
        val made = model.create("  Kitchen Radio ", PlaylistKind.music)!!
        assertEquals("Kitchen Radio", made.name)
        assertEquals(StationTiming.continuous, made.timing)
        assertEquals(StationVisibility.private, made.visibility)
        val body = lastAction(replica).body
        assertEquals("music", body.string("kind"))
        assertEquals("Kitchen Radio", body.string("name"))
        assertTrue(body.unset("playlistId"))
        assertEquals(listOf(made.id), model.mine(PlaylistKind.music).map { it.id })
        assertEquals(
            listOf(uid(8)),
            stationsModel(replica, profile = 2, server = server)
                .also { it.load() }
                .mine(PlaylistKind.music)
                .map { it.id },
        )
        assertTrue(model.mine(PlaylistKind.movies).isEmpty())
    }

    /**
     * Rescheduling is queued, offline too; the new programs arrive by sync once the server has made
     * them.
     */
    @Test
    fun rescheduleIsQueued() = runBlocking {
        val replica = fixture.stationHousehold()
        val model = stationsModel(replica, server = server)
        val station = model.reschedule(model.get(uid(5))!!)
        assertTrue(server.calls.isEmpty())
        assertEquals(
            listOf(
                "rescheduleStation POST /stations/${uid(5)}/reschedule ${uid(1)} station ${uid(5)} -",
            ),
            queued(replica),
        )
        assertEquals(
            "what is on stays until the server's schedule arrives",
            uid(20),
            station?.onAir?.now?.itemId,
        )
    }

    /**
     * Deleting is queued: the station is gone at once, offline too, and the server hears of it when
     * the queue is sent.
     */
    @Test
    fun deleteIsQueuedAndGoneAtOnce() = runBlocking {
        val replica = fixture.stationHousehold()
        val model = stationsModel(replica, server = server)
        model.load()
        assertEquals(ids(5, 11), model.mine(PlaylistKind.movies).map { it.id })
        assertTrue(model.delete(model.get(uid(5))!!))
        assertEquals(ids(11), model.mine(PlaylistKind.movies).map { it.id })
        model.load()
        assertEquals(ids(8, 11, 10), model.stations.map { it.id })
        assertNull(model.get(uid(5)))
        assertTrue("nothing is sent until the queue flushes", server.calls.isEmpty())
        assertEquals(
            listOf("deleteStation DELETE /stations/${uid(5)} ${uid(1)} station ${uid(5)} -"),
            queued(replica),
        )
    }

    /**
     * Nothing is written when a program starts or ends, so a load wakes the screens once at the
     * soonest such moment among what it read.
     */
    @Test
    fun aLoadWakesTheBoardsOnceAtTheNextProgramBoundary() = runBlocking {
        val replica = fixture.v1 { db ->
            db.account(1, "Avery")
            db.item(20, "movie", "The Lantern Keeper")
            db.item(21, "movie", "Salt and Ember")
            db.station(5, "The Big Screen")
            db.program(20, 5, 20, starts = "2026-11-15T14:00:00Z", ends = "2026-11-15T15:52:00Z")
            db.program(21, 5, 21, starts = "2026-11-15T16:00:00Z", ends = "2026-11-15T18:18:00Z")
            db.station(6, "Kitchen Radio", kind = "music", timing = "continuous")
            db.program(30, 6, 21, starts = "2026-11-15T15:50:00Z", ends = "2026-11-15T16:05:00Z")
        }
        val live = LiveFeed()
        val following = launch(Dispatchers.Default) { replica.changes.collect(live::changed) }
        val asked = Collections.synchronizedList(mutableListOf<Instant>())
        val released = Channel<Unit>()
        val model =
            stationsModel(replica, now = "2026-11-15T15:55:00Z") {
                asked += it
                released.receive()
            }
        model.load()
        model.get(uid(6))
        until { asked.isNotEmpty() }
        assertEquals(
            "one wake, at Salt and Ember's start",
            listOf(Instant.parse("2026-11-15T16:00:00Z")),
            asked.toList(),
        )

        val before = live.stations
        released.send(Unit)
        until { live.stations > before }
        assertEquals(before + 1, live.stations)
        model.load()
        until { asked.size == 2 }
        assertEquals("the next load wakes again", 2, asked.size)
        following.cancel()
    }

    private suspend fun until(done: () -> Boolean) {
        withTimeout(5_000) { while (!done()) delay(10) }
    }

    private fun at(instant: String) = ReplicaRows.instant(ms(instant))

    private fun ids(vararg n: Int) = n.map(::uid)

    /**
     * Each queued action with its touched rows, as `operation method path profile table key1 key2`.
     */
    private suspend fun queued(replica: Replica) = replica.read { db ->
        db.rows(
            "SELECT a.operation_id || ' ' || a.method || ' ' || a.path, a.profile_id, " +
                "t.table_name || ' ' || t.key1 || ' ' || COALESCE(t.key2, '-') " +
                "FROM queue.action a JOIN queue.action_touch t ON t.action = a.seq ORDER BY a.seq, t.rowid",
        ) {
            "${it.getText(0)} ${Uid.text(it.getBlob(1))} ${it.getText(2)}"
        }
    }

    /** A queued action as `operation method path profile`, its instant and its body. */
    private class Queued(val queued: String, val at: OffsetDateTime, val body: JsonObject)

    private suspend fun lastAction(replica: Replica) = replica.read { db ->
        db.rows(
                "SELECT operation_id, method, path, profile_id, at, body FROM queue.action " +
                    "ORDER BY seq DESC LIMIT 1",
            ) {
                Queued(
                    "${it.getText(0)} ${it.getText(1)} ${it.getText(2)} ${Uid.text(it.getBlob(3))}",
                    ReplicaRows.instant(it.getLong(4)),
                    KJson.parseToJsonElement(it.getBlob(5).decodeToString()).jsonObject,
                )
            }
            .single()
    }

    /** The last queued action's touched rows as `table key1 key2`, in the order given. */
    private suspend fun touched(replica: Replica) = replica.read { db ->
        db.rows(
            "SELECT table_name || ' ' || key1 || COALESCE(' ' || key2, '') FROM queue.action_touch " +
                "WHERE action = (SELECT MAX(seq) FROM queue.action) ORDER BY rowid",
        ) {
            it.getText(0)
        }
    }
}

private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content

/** Left out, or null as the generated client sends what it leaves out. */
private fun JsonObject.unset(key: String) = get(key).let { it == null || it is JsonNull }

class StationFormTest {
    private val onAir = StationJson.onAir("off_schedule")

    @Test
    fun theEditorReadsAStationAndWritesItBack() {
        val station =
            StationJson.decode<Station>(
                StationJson.station(
                    "3",
                    onAir,
                    name = "Creature Double",
                    order = "random",
                    days = """["friday","saturday"]""",
                    times = """[{"from":"22:00","to":"02:00"}]""",
                    timing = "half_hour",
                ),
            )
        val form = StationForm(station)
        assertEquals(StationTiming.half_hour, form.timing)
        form.timing = StationTiming.continuous
        assertFalse(form.continuous)
        assertEquals(setOf(Weekday.friday, Weekday.saturday), form.days)
        form.name = "  Creature Double  "
        val input = form.input
        assertEquals("Creature Double", input.name)
        // A save never names a playlist: a station keeps its own, or the one it plays.
        assertNull(input.playlistId)
        assertNull(input.kind)
        assertEquals(StationOrder.random, input.order)
        assertEquals(StationInput.Visibility.household, input.visibility)
        assertEquals(StationTiming.continuous, input.timing)
        assertEquals(setOf(Weekday.friday, Weekday.saturday), input.days)
        assertEquals(listOf(StationTimeRange("22:00", "02:00")), input.times)
    }

    @Test
    fun continuousSendsNoDaysOrTimesAndAServerStationKeepsItsVisibility() {
        val station =
            StationJson.decode<Station>(
                StationJson.station(
                    "3",
                    onAir,
                    visibility = "server",
                    days = """["friday"]""",
                    times = """[{"from":"22:00","to":"02:00"}]""",
                ),
            )
        val form = StationForm(station)
        assertEquals(StationVisibility.server, form.visibility)
        form.continuous = true
        val input = form.input
        assertEquals(emptySet<Weekday>(), input.days)
        assertEquals(emptyList<StationTimeRange>(), input.times)
        assertNull(input.visibility)
    }

    @Test
    fun aNewStationNamesItsKindOnceAndNoPlaylist() {
        val form = StationForm(kind = PlaylistKind.tv)
        assertEquals(StationTiming.half_hour, form.input.timing)
        form.choose(PlaylistKind.movies)
        assertEquals(StationTiming.hour, form.input.timing)
        form.choose(PlaylistKind.music)
        assertEquals(StationTiming.continuous, form.input.timing)
        form.choose(PlaylistKind.tv)
        assertNull(form.input.playlistId)
        assertEquals(PlaylistKind.tv, form.input.kind)
        assertTrue(form.continuous)
        assertFalse(form.ready)
        form.name = "Movie night"
        assertTrue(form.ready)
        assertEquals(StationOrder.playlist, form.input.order)
        assertEquals(StationInput.Visibility.`private`, form.input.visibility)
        form.continuous = false
        form.addRange()
        assertEquals(listOf(StationTimeRange("18:00", "22:00")), form.input.times)
        form.removeRange(0)
        assertEquals(emptyList<StationTimeRange>(), form.input.times)
    }

    @Test
    fun anEditorThatLoadedAValueThisBuildLacksLeavesThatFieldOutOfTheWrite() {
        val station =
            StationJson.decode<Station>(
                StationJson.station(
                    "3",
                    onAir,
                    visibility = "hologram",
                    order = "hologram",
                    timing = "hologram",
                ),
            )
        val form = StationForm(station)
        assertEquals(StationVisibility.unknown_default_open_api, form.visibility)
        val input = form.input
        assertNull(input.visibility)
        assertNull(input.order)
        assertNull(input.timing)
        assertEquals("the others are written as loaded", station.name, input.name)
    }

    @Test
    fun aNewStationOfAKindThisBuildLacksNamesNoKindOrTiming() {
        val form = StationForm(kind = PlaylistKind.unknown_default_open_api)
        assertNull(form.timing)
        assertNull(form.input.kind)
        assertNull(form.input.timing)
    }
}
