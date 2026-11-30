package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.ActiveOccasion
import enterprises.legitimate.rabbitears.api.models.OccasionWash
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Avery an adult (1) and Kit a kid to PG (3). Christmas holds 25 films Kit may see, one of them
 * removed by hand and one by keyword; Halloween Nights a show only Avery may see; New Year's window
 * reaches back into December; Leap Day falls only in leap years.
 */
class OccasionsTest {
    private val fixture = ReplicaFixture()
    private var today = LocalDate.of(2026, 12, 24)

    @After fun tearDown() = runBlocking { fixture.remove() }

    private suspend fun seasons(rows: (SQLiteConnection) -> Unit = {}): Replica = fixture.v1 { db ->
        db.account(1, "Avery")
        db.account(3, "Kit", kind = "kid", movies = "PG")
        // Titles run against ids, so title order shows.
        for (id in 101..125) db.item(id, "movie", "Elf ${226 - id}", rating = "PG")
        db.item(126, "movie", "Elf Gone", rating = "PG")
        db.item(127, "movie", "A Keyworded Elf", rating = "PG")
        db.item(200, "show", "Spooky", rating = "TV-MA")
        db.item(300, "movie", "Ball Drop", rating = "PG")
        db.holiday("christmas", "2025-12-25", "2026-12-25", "2027-12-25")
        db.holiday("new-years-day", "2026-01-01", "2027-01-01")
        db.occasion(
            CHRISTMAS,
            "Christmas",
            holiday = "christmas",
            before = 30,
            after = 5,
            members = (101..126).map(::idBytes),
            phrases = listOf("Ho, Ho, Ho!"),
            colors = listOf("#C8102E", "#00843D", "#FFD100"),
        )
        db.execute(
            "INSERT INTO occasion_exclusion(occasion_id, item_id) VALUES (?, ?)",
            CHRISTMAS,
            idBytes(126),
        )
        db.execute("INSERT INTO occasion_keyword(occasion_id, keyword_id) VALUES (?, 9)", CHRISTMAS)
        db.execute("INSERT INTO item_keyword(item_id, keyword_id) VALUES (?, 9)", idBytes(127))
        db.occasion(
            HALLOWEEN,
            "Halloween  Nights",
            month = 10,
            day = 31,
            before = 30,
            after = 1,
            members = listOf(idBytes(200)),
        )
        db.occasion(
            idBytes(3),
            "New Year",
            holiday = "new-years-day",
            before = 10,
            after = 0,
            members = listOf(idBytes(300)),
        )
        db.occasion(
            idBytes(4),
            "Leap Day",
            month = 2,
            day = 29,
            before = 0,
            after = 0,
            members = listOf(idBytes(300)),
        )
        rows(db)
    }

    private fun model(replica: Replica, profile: Int = 1) =
        OccasionsModel(replica, uid(profile)) { today }

    @Test
    fun theOccasionsInSeasonAreNearestTheirAnchorFirstEachWithARowOfItsTitles() = runBlocking {
        val model = model(seasons())
        model.load()
        assertEquals(
            "1 day off, then 8",
            listOf("Christmas", "New Year"),
            model.shelves.map { it.occasion.name },
        )
        val christmas = model.shelves.first()
        assertEquals(20, christmas.items.size)
        assertFalse("removed by hand", christmas.items.any { it.id == uid(126) })
        assertEquals("Ho, Ho, Ho!", christmas.title)
        assertEquals(listOf("#C8102E", "#00843D", "#FFD100"), christmas.occasion.colors)
        assertEquals(
            listOf("2026-12-25", "2026-11-25", "2026-12-30").map(LocalDate::parse),
            listOf(
                christmas.occasion.anchorDate,
                christmas.occasion.firstDate,
                christmas.occasion.lastDate,
            ),
        )
        val newYear = model.shelves[1]
        assertEquals("no phrase", "New Year", newYear.title)
        assertNull(newYear.occasion.colors)
        assertEquals(
            listOf("2027-01-01", "2026-12-22").map(LocalDate::parse),
            listOf(newYear.occasion.anchorDate, newYear.occasion.firstDate),
        )
    }

    /** The sample's Snow is washed 300/30/20/140; its Sun keeps the server's defaults. */
    @Test
    fun eachOccasionCarriesItsWashFromTheReplica() = runBlocking {
        val model = OccasionsModel(fixture.v1(sample = true), uid(101)) { today }
        today = LocalDate.of(2026, 1, 2)
        model.load()
        assertEquals(listOf("Snow"), model.shelves.map { it.occasion.name })
        assertEquals(OccasionWash(300, 30, 20, 140), model.shelves.first().occasion.wash)
        today = LocalDate.of(2026, 7, 1)
        model.load()
        assertEquals(listOf("Sun"), model.shelves.map { it.occasion.name })
        assertEquals(OccasionWash(200, 15, 0, 100), model.shelves.first().occasion.wash)
    }

    @Test
    fun aRowHoldsItsOrderThroughADayAndTurnsOverWithTheNext() = runBlocking {
        val model = model(seasons())
        suspend fun row(day: LocalDate): List<String> {
            today = day
            model.load()
            return model.shelves.firstOrNull()?.items.orEmpty().map { it.id }
        }
        val morning = row(LocalDate.of(2026, 12, 24))
        assertEquals(20, morning.size)
        assertEquals(morning, row(LocalDate.of(2026, 12, 24)))
        assertNotEquals(morning, row(LocalDate.of(2026, 12, 25)))
        val seen = (1..7).flatMap { row(LocalDate.of(2026, 12, it)) }.toSet()
        assertEquals(
            "each member has its days, the keyworded one too, not only the first by title",
            26,
            seen.size,
        )
    }

    @Test
    fun twoOccasionsOnADayOrderTheSameTitlesTheirOwnWays() = runBlocking {
        val replica = seasons {
            it.occasion(
                idBytes(5),
                "Christmas Eve",
                month = 12,
                day = 24,
                before = 0,
                after = 0,
                members = (101..127).map(::idBytes),
            )
        }
        val model = model(replica)
        model.load()
        val rows = model.shelves.associate { it.occasion.name to it.items.map { item -> item.id } }
        assertEquals(20, rows["Christmas Eve"]?.size)
        assertNotEquals(rows["Christmas"], rows["Christmas Eve"])
    }

    @Test
    fun theDevicesDayDecidesWhatIsInSeason() = runBlocking {
        val model = model(seasons())
        today = LocalDate.of(2026, 11, 24)
        model.load()
        assertEquals(
            "a day before Christmas's window",
            emptyList<String>(),
            model.shelves.map { it.occasion.name },
        )
        today = LocalDate.of(2026, 11, 25)
        model.load()
        assertEquals(listOf("Christmas"), model.shelves.map { it.occasion.name })
        today = LocalDate.of(2026, 10, 20)
        model.load()
        assertEquals(listOf("Halloween  Nights"), model.shelves.map { it.occasion.name })
        today = LocalDate.of(2027, 1, 20)
        model.load()
        assertTrue(model.shelves.isEmpty())
    }

    @Test
    fun anOccasionWithNothingTheProfileBrowsesIsNotInSeason() = runBlocking {
        val model = model(seasons(), profile = 3)
        today = LocalDate.of(2026, 10, 20)
        model.load()
        assertTrue("Spooky is past Kit's ceiling", model.shelves.isEmpty())
    }

    @Test
    fun anUnreadReplicaKeepsWhatShows() = runBlocking {
        val replica = seasons()
        val model = model(replica)
        model.load()
        replica.write { it.execute("DROP VIEW occasion_member") }
        model.load()
        assertEquals(listOf("Christmas", "New Year"), model.shelves.map { it.occasion.name })
    }

    @Test
    fun beforeTheFirstSnapshotNothingShows() = runBlocking {
        val model = OccasionsModel(fixture.open(), uid(1)) { today }
        model.load()
        assertTrue(model.shelves.isEmpty())
    }

    @Test
    fun aWindowCanCrossTheYearAndLeapDayNeedsALeapYear() {
        fun leap(day: String) =
            OccasionsModel.window(LocalDate.parse(day), 0, 0) {
                    OccasionsModel.anchor(it, null, 2, 29)
                }
                ?.distance
        assertEquals(0L, leap("2028-02-29"))
        assertNull("no Feb 29 in 2027", leap("2027-03-01"))
        val newYears = listOf("2026-01-01", "2027-01-01").map(LocalDate::parse)
        val newYear =
            OccasionsModel.window(LocalDate.parse("2026-12-28"), 10, 2) {
                OccasionsModel.anchor(it, newYears, 0, 0)
            }
        assertEquals(LocalDate.parse("2027-01-01"), newYear?.anchor)
        assertEquals(4L, newYear?.distance)
        assertNull(
            "a holiday without this year's date",
            OccasionsModel.window(LocalDate.parse("2026-12-28"), 10, 2) {
                OccasionsModel.anchor(it, emptyList(), 0, 0)
            },
        )
    }

    @Test
    fun aBlankHeadlineIsNoHeadline() {
        fun shelf(headline: String?) =
            OccasionShelf(
                ActiveOccasion(
                    id = uid(1),
                    name = "Christmas",
                    wash = OccasionWash(200, 15, 0, 100),
                    anchorDate = LocalDate.of(2026, 12, 25),
                    firstDate = LocalDate.of(2026, 12, 1),
                    lastDate = LocalDate.of(2026, 12, 31),
                    headline = headline,
                ),
                emptyList(),
            )
        assertEquals("Christmas", shelf(" ").title)
        assertEquals("Christmas", shelf(null).title)
        assertEquals("Ho, Ho, Ho!", shelf("Ho, Ho, Ho!").title)
    }

    @Test
    fun theOccasionScreenReadsEveryMemberTheProfileBrowsesByTitle() = runBlocking {
        val replica = seasons { db ->
            for (id in 1000..1200) db.item(id, "movie", "Gift $id", rating = "R")
            for (id in 1000..1200) db.execute(
                "INSERT INTO occasion_item(occasion_id, item_id) VALUES (?, ?)",
                CHRISTMAS,
                idBytes(id),
            )
        }
        val all = model(replica).members(Uid.text(CHRISTMAS))!!
        assertEquals(227, all.size)
        assertEquals(
            "by title, the keyworded one too",
            listOf(127, 125, 124).map(::uid),
            all.take(3).map { it.id },
        )
        assertEquals(
            "not the R-rated gifts",
            26,
            model(replica, profile = 3).members(Uid.text(CHRISTMAS))?.size,
        )
    }

    @Test
    fun theOccasionScreenSaysWhyItsMembersCouldNotBeRead() = runBlocking {
        val replica = seasons()
        val model = model(replica)
        assertEquals(26, model.members(Uid.text(CHRISTMAS))?.size)
        assertNull(model.error)
        replica.write { it.execute("DROP VIEW occasion_member") }
        assertNull(model.members(Uid.text(CHRISTMAS)))
        assertNotNull(model.error)
    }

    @Test
    fun aTitlesDetailsRowHoldsTheOtherMembersOfEachOccasionItIsIn() = runBlocking {
        val replica = seasons {
            it.execute(
                "INSERT INTO occasion_item(occasion_id, item_id) VALUES (?, ?)",
                idBytes(3),
                idBytes(125),
            )
        }
        val rows = model(replica).containing(uid(300))
        assertEquals(listOf("New Year"), rows.map { it.occasion.name })
        assertEquals(listOf(uid(125)), rows.first().items.map { it.id })
        assertTrue("Halloween is out of season", model(replica).containing(uid(200)).isEmpty())
    }

    private val christmas = listOf("#1F6B45", "#B3263E", "#E0B252")

    private fun assertGlow(
        argb: Long,
        x: Float,
        y: Float,
        radius: Float,
        stops: List<Pair<Float, Float>>,
        glow: Wash.Glow,
    ) {
        assertEquals(argb.toInt(), glow.argb)
        assertEquals(x, glow.x, 0.001f)
        assertEquals(y, glow.y, 0.001f)
        assertEquals(radius, glow.radius, 0.001f)
        assertEquals(stops.size, glow.stops.size)
        stops.zip(glow.stops).forEach { (want, got) ->
            assertEquals(want.first, got.first, 0.00001f)
            assertEquals(want.second, got.second, 0.00001f)
        }
    }

    @Test
    fun theWashBrightensEachColorAndGlowsItFromItsCornerOfATrianglePointingDown() {
        val glows = Wash.glows(christmas, OccasionWash(200, 15, 0, 100), 400f, 1000f)!!
        assertEquals(3, glows.size)
        val corner = listOf(0f to 0.48f, 0f to 0.48f, 0.5f to 0.192f, 1f to 0f)
        assertGlow(0xFFE5BE6C, 400f, 0f, 500f, corner, glows[0])
        assertGlow(0xFF418161, 0f, 0f, 500f, corner, glows[1])
        val middle = listOf(0f to 0.6f, 0f to 0.6f, 0.5f to 0.24f, 1f to 0f)
        assertGlow(0xFFBE475B, 200f, 1000f, 500f, middle, glows[2])
    }

    @Test
    fun theWashCapsTheOpacityAt1HoldsItToTheSharpnessAndScalesTheRadiusByTheReach() {
        val glows = Wash.glows(christmas, OccasionWash(400, 0, 40, 140), 1000f, 400f)!!
        assertGlow(
            0xFF1F6B45,
            0f,
            0f,
            1120f,
            listOf(0f to 0.96f, 0.4f to 0.96f, 0.7f to 0.384f, 1f to 0f),
            glows[1],
        )
        assertGlow(
            0xFFB3263E,
            500f,
            400f,
            1120f,
            listOf(0f to 1f, 0.4f to 1f, 0.7f to 0.4f, 1f to 0f),
            glows[2],
        )
    }

    @Test
    fun theWashNeedsAllThreeValidColorsToShow() {
        val wash = OccasionWash(200, 15, 0, 100)
        fun glows(colors: List<String>?) = Wash.glows(colors, wash, 400f, 1000f)
        assertNull(glows(listOf("#C8102E", "#00843D")))
        assertNull(glows(emptyList()))
        assertNull(glows(null))
        assertNull(glows(listOf("#C8102E", "#00843D", "nope")))
        assertNull(glows(listOf("C8102E", "#00843D", "#FFD100")))
        assertNull(glows(listOf("#C8102E0", "#00843D", "#FFD100")))
        assertEquals(3, glows(listOf("#C8102E", "#00843d", "#FFD100"))?.size)
    }
}

/** The server seeds Christmas and Halloween under ids of their own, never small integers. */
private val CHRISTMAS = Uid.bytes("00000000-0000-7000-9000-000000000001")!!
private val HALLOWEEN = Uid.bytes("00000000-0000-7000-9000-000000000002")!!
