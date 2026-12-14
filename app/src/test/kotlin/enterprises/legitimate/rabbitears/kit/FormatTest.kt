package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.MediaFile
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FormatTest {
    @Test
    fun readsLikeTheBoards() {
        assertEquals("2h 46m", Format.runtime(166))
        assertEquals("2h", Format.runtime(120))
        assertEquals("50m", Format.runtime(50))
        assertEquals("23m left", Format.remaining(23 * 60_000L))
        assertEquals("2h 46m", Format.minutes(166 * 60_000L + 29_999))
        assertEquals("50m", Format.minutes(49 * 60_000L + 30_000))
        assertEquals("1,140 movies", Format.plural(1140, "movie"))
        assertEquals("1 season", Format.plural(1, "season"))
        assertEquals("1,140 movies", Format.count(1140, 1140, "movie", filtered = false))
        assertEquals("38 of 1,140 movies", Format.count(38, 1140, "movie", filtered = true))
        assertEquals("1 of 1 show", Format.count(1, 1, "show", filtered = true))
        assertEquals("Jan 17, 2025", Format.date(LocalDate.of(2025, 1, 17), Locale.US))
        assertEquals("4:12", Format.clock(252))
        assertEquals("1080p", Format.resolution(1920, 804))
        assertEquals("38 Mb/s", Format.bitrate(38_000_000))
        assertEquals("English", Format.language("en"))
        assertEquals("24.1 GB", Format.bytes(24_100_000_000))
    }

    @Test
    fun aBitrateRoundsToTheNearestKilobitAndSwitchesToMegabitsAtOne() {
        assertEquals("256 kb/s", Format.bitrate(256_000))
        assertEquals("256 kb/s", Format.bitrate(255_500))
        assertEquals("255 kb/s", Format.bitrate(255_499))
        assertEquals("999 kb/s", Format.bitrate(999_499))
        assertEquals("1 Mb/s", Format.bitrate(1_000_000))
        assertEquals("1.4 Mb/s", Format.bitrate(1_411_200))
        assertEquals("2.1 Mb/s", Format.bitrate(2_116_000))
        assertEquals("1.5 Mb/s", Format.bitrate(1_499_999))
        assertEquals("38 Mb/s", Format.bitrate(38_000_000))
    }

    @Test
    fun aDateTimeReadsInItsOwnZoneWithACommaAfterTheYear() {
        val at = Instant.parse("2026-11-14T11:12:00Z")

        // The JDK's CLDR data may put a narrow no-break space before AM and PM.
        fun read(zone: String, instant: Instant = at) =
            Format.dateTime(instant.atZone(ZoneId.of(zone)), Locale.US).replace('\u202f', ' ')
        assertEquals("Nov 14, 2026, 6:12 AM", read("America/New_York"))
        assertEquals("Nov 14, 2026, 11:12 AM", read("UTC"))
        assertEquals("Nov 14, 2026, 12:05 PM", read("UTC", Instant.parse("2026-11-14T12:05:00Z")))
    }

    @Test
    fun aClockCountsMinutesAndSecondsAndClampsBelowZero() {
        assertEquals("10:00", Format.clock(600))
        assertEquals("1:05", Format.clock(65))
        assertEquals("0:09", Format.clock(9))
        assertEquals("0:00", Format.clock(-3))
        assertEquals("1:15:00", Format.clock(4500))
    }

    @Test
    fun anEpisodeTitledOnlyByItsCodeShowsTheCodeOnce() {
        assertEquals("S1 E5 · Pilot", Format.episodeLine(1, 5, "Pilot"))
        assertEquals("S1 E5", Format.episodeLine(1, 5, "S01E05"))
        assertEquals("S1 E5", Format.episodeLine(1, 5, "s1e5"))
        assertEquals("S12 E10", Format.episodeLine(12, 10, "S12E10"))
        assertEquals(
            "another episode's code is a title",
            "S1 E5 · S01E06",
            Format.episodeLine(1, 5, "S01E06"),
        )
        assertEquals("S1 E5 · S01E05 Redux", Format.episodeLine(1, 5, "S01E05 Redux"))
    }

    @Test
    fun aNumberedEpisodeTitledOnlyByItsCodeShowsTheCodeOnce() {
        assertEquals("5. Pilot", Format.numberedEpisode(1, 5, "Pilot"))
        assertEquals("S1 E5", Format.numberedEpisode(1, 5, "S01E05"))
        assertEquals("5. S01E06", Format.numberedEpisode(1, 5, "S01E06"))
    }

    @Test
    fun resolutionTakesTheServersBandsByWidthOrHeight() {
        assertEquals("4K", Format.resolution(3840, 2160))
        assertEquals("4K", Format.resolution(3840, 1600))
        assertEquals("1080p", Format.resolution(1920, 1080))
        assertEquals("1080p", Format.resolution(1600, 900))
        assertEquals("720p", Format.resolution(1280, 720))
        assertEquals("720p", Format.resolution(1280, 536))
        assertEquals("480p", Format.resolution(854, 480))
        assertEquals("360p", Format.resolution(640, 360))
    }

    @Test
    fun summarizesAFilesTracks() {
        val json =
            """{"id":"1","itemId":"7","path":"/media/Dune.Part.Two.2024.2160p.mkv","sizeBytes":24100000000,
            "fileModifiedAt":"${Json.T}","createdAt":"${Json.T}","modifiedAt":"${Json.T}","bitrate":38000000,"chapters":[],"tracks":[
            {"id":"1","streamIndex":0,"kind":"video","codec":"hevc","isDefault":true,"forced":false,"isForced":false,"width":3840,"height":2160,"hdrFormat":"hdr10"},
            {"id":"2","streamIndex":1,"kind":"audio","codec":"truehd","isDefault":false,"forced":false,"isForced":false,"language":"en","channels":8},
            {"id":"3","streamIndex":2,"kind":"audio","codec":"ac3","isDefault":true,"forced":false,"isForced":false,"language":"en","channels":6},
            {"id":"4","streamIndex":3,"kind":"subtitle","codec":"subrip","isDefault":false,"forced":false,"isForced":false,"language":"en"},
            {"id":"5","streamIndex":4,"kind":"subtitle","codec":"subrip","isDefault":false,"forced":false,"isForced":false,"language":"en","title":"SDH"},
            {"id":"6","streamIndex":5,"kind":"subtitle","codec":"subrip","isDefault":false,"forced":true,"isForced":true,"language":"es"}]}"""
        val media =
            MediaSummary(
                Serializer.kotlinxSerializationJson.decodeFromString(MediaFile.serializer(), json),
            )
        assertEquals("4K HDR10 · HEVC · 38 Mb/s", media.videoLine)
        assertEquals("3", media.defaultAudio?.id)
        assertEquals("English · 7.1", media.label(media.audio.first()))
        assertEquals("English, English SDH, Spanish (forced)", media.subtitleLine)
        assertEquals("Dune.Part.Two.2024.2160p.mkv · 24.1 GB", media.fileLine)
    }

    /** Each track as `language[/title][/forced]`. */
    private fun subtitleLine(vararg tracks: String): String {
        val json = tracks.mapIndexed { i, spec ->
            val parts = spec.split("/")
            val title = parts.drop(1).firstOrNull { it != "forced" }
            """{"id":$i,"streamIndex":$i,"kind":"subtitle","codec":"subrip","isDefault":false,""" +
                """"forced":${"forced" in parts},"isForced":${"forced" in parts},"language":"${parts[0]}"""" +
                (title?.let { ""","title":"$it"""" } ?: "") +
                "}"
        }
        val file =
            """{"id":"1","itemId":"7","path":"/m.mkv","sizeBytes":1,"fileModifiedAt":"${Json.T}","createdAt":"${Json.T}","modifiedAt":"${Json.T}",""" +
                """"chapters":[],"tracks":[${json.joinToString(",")}]}"""
        return MediaSummary(
                Serializer.kotlinxSerializationJson.decodeFromString(MediaFile.serializer(), file),
            )
            .subtitleLine
    }

    @Test
    fun theSubtitlesLineNamesEnglishAndCountsTheRest() {
        assertEquals("English", subtitleLine("eng"))
        assertEquals("English, English SDH, Spanish", subtitleLine("eng", "eng/SDH", "spa"))
        assertEquals(
            "English, English SDH, +3 other languages",
            subtitleLine("eng", "eng/SDH", "spa", "fre", "ger"),
        )
        assertEquals(
            "English, +1 other language",
            subtitleLine("eng", "spa", "spa/SDH", "spa/forced"),
        )
        assertEquals("English", subtitleLine("eng", "eng", "eng", "eng"))
        assertEquals("4 languages", subtitleLine("spa", "fre", "ger", "ita"))
        assertEquals("Spanish, Spanish SDH", subtitleLine("spa", "spa/SDH", "spa", "spa"))
        assertEquals("English SDH", subtitleLine("eng/English SDH"))
        assertEquals("English (forced)", subtitleLine("eng/forced"))
        assertEquals("English, +2 other languages", subtitleLine("en-US", "und", "spa", "spa"))
    }

    @Test
    fun pinEntryTakesFourDigits() {
        val pin = PinEntry()
        assertFalse(pin.type('1'))
        assertFalse(pin.type('x'))
        pin.deleteBackward()
        assertEquals("", pin.digits)
        "123".forEach { pin.type(it) }
        assertTrue(pin.type('4'))
        assertFalse(pin.type('5'))
        assertEquals("1234", pin.digits)
    }

    @Test
    fun aDateAndTimeFollowTheLocale() {
        val at = ZonedDateTime.of(2026, 11, 14, 18, 12, 0, 0, ZoneOffset.UTC)
        assertEquals("14.11.2026, 18:12", Format.dateTime(at, Locale.GERMANY))
        assertEquals("14 Nov 2026, 18:12", Format.dateTime(at, Locale.UK))
        assertEquals("14.11.2026", Format.date(at.toLocalDate(), Locale.GERMANY))
        assertEquals("18:12", Format.time(at, Locale.GERMANY))
    }

    @Test
    fun aFractionStaysWithinTheWholeAndIsNoneWithoutALength() {
        assertEquals(0.25f, Format.fraction(30, 120))
        assertEquals(1f, Format.fraction(150, 120))
        assertEquals(0f, Format.fraction(-5, 120))
        assertEquals(0f, Format.fraction(30, 0))
    }
}
