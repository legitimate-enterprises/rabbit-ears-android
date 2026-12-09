package enterprises.legitimate.rabbitears.kit

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SublineTest {
    private val today = LocalDate.of(2026, 11, 14)

    @Test
    fun durationDropsZeroAndUnknownUnits() {
        assertEquals("1h 54m", Subline.duration(114))
        assertEquals("2h", Subline.duration(120))
        assertEquals("45m", Subline.duration(45))
        assertEquals("28m 12s", Subline.duration(28 * 60 + 12L))
        assertEquals("45s", Subline.duration(45L))
        assertEquals("1h 5s", Subline.duration(3605L))
        assertNull(Subline.duration(0))
        assertNull(Subline.duration(null as Int?))
        assertNull(Subline.duration(0L))
    }

    @Test
    fun movieIsRuntimeAndYear() {
        assertEquals("1h 54m · 1999", Subline.movie(114, 1999))
        assertEquals("1999", Subline.movie(null, 1999))
        assertEquals("1h 54m", Subline.movie(114, null))
        assertEquals("", Subline.movie(0, null))
    }

    @Test
    fun showIsRuntimeAndSeasonsWithNoYear() {
        assertEquals("50m · 2 seasons", Subline.show(50, 2))
        assertEquals("50m · 1 season", Subline.show(50, 1))
        assertEquals("1 season", Subline.show(null, 1))
        assertEquals("50m", Subline.show(50, 0))
    }

    @Test
    fun seasonIsRuntimeEpisodesAndYear() {
        assertEquals("50m · 8 episodes · 2022", Subline.season(50, 8, 2022))
        assertEquals("50m · 1 episode · 2022", Subline.season(50, 1, 2022))
        assertEquals("8 episodes · 2022", Subline.season(null, 8, 2022))
        assertEquals("50m · 2022", Subline.season(50, 0, 2022))
        assertEquals("50m · 8 episodes", Subline.season(50, 8, null))
    }

    @Test
    fun episodeInContextHasTheAirDateWithoutPadding() {
        assertEquals("28m · Oct 1, 1999", Subline.episodeIn(28, LocalDate.of(1999, 10, 1)))
        assertEquals("28m · Oct 31, 1999", Subline.episodeIn(28, LocalDate.of(1999, 10, 31)))
        assertEquals("28m", Subline.episodeIn(28, null))
        assertEquals("Oct 31, 1999", Subline.episodeIn(null, LocalDate.of(1999, 10, 31)))
    }

    @Test
    fun episodeOutOfContextHasTheShowAndNoDate() {
        assertEquals("28m · Silicon Valley", Subline.episodeOut(28, "Silicon Valley"))
        assertEquals("Silicon Valley", Subline.episodeOut(null, "Silicon Valley"))
        assertEquals("28m", Subline.episodeOut(28, null))
    }

    @Test
    fun videoIsDurationRelativeDateAndChannel() {
        val published = today.minusDays(1)
        assertEquals(
            "18m · yesterday · ThePrimeagen",
            Subline.video(18 * 60_000L, published, "ThePrimeagen", today),
        )
        assertEquals("18m 20s · yesterday", Subline.video(1_100_000L, published, null, today))
        assertEquals("18m · ThePrimeagen", Subline.video(18 * 60_000L, null, "ThePrimeagen", today))
        assertEquals(
            "yesterday · ThePrimeagen",
            Subline.video(0L, published, "ThePrimeagen", today),
        )
        assertEquals("ThePrimeagen", Subline.video(null, null, "ThePrimeagen", today))
    }

    @Test
    fun separatorIsAMiddleDotBetweenSpaces() {
        assertEquals(" · ", Subline.SEP)
        assertEquals("a · b", Subline.join("a", null, "", "b"))
    }

    @Test
    fun relativeDateCountsLocalDays() {
        assertEquals("today", Format.published(today, today))
        assertEquals("3 days ago", Format.published(today.minusDays(3), today))
        assertEquals("last week", Format.published(today.minusDays(7), today))
        assertEquals("last week", Format.published(today.minusDays(13), today))
        assertEquals("2 weeks ago", Format.published(today.minusDays(14), today))
        assertEquals("last month", Format.published(today.minusDays(30), today))
        assertEquals("last month", Format.published(today.minusDays(59), today))
        assertEquals("2 months ago", Format.published(today.minusDays(60), today))
        assertEquals("last year", Format.published(today.minusDays(365), today))
        assertEquals("2 years ago", Format.published(today.minusDays(730), today))
    }
}
