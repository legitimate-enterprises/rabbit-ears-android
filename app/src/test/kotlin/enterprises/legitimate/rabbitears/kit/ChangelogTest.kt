package enterprises.legitimate.rabbitears.kit

import java.io.File
import java.io.FileNotFoundException
import java.time.LocalDate
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChangelogTest {
    @Test
    fun anEmptyFileHasNoEntries() {
        assertEquals(emptyList<ChangelogEntry>(), Changelog.decode("[]"))
    }

    @Test
    fun entriesKeepTheFilesOrder() {
        val json =
            """[{"date":"2026-12-05","changes":["Adds What’s new.","Fixes a crash."]},
            {"date":"2026-11-20","changes":["Plays faster."]}]"""
        assertEquals(
            listOf(
                ChangelogEntry(
                    LocalDate.of(2026, 12, 5),
                    listOf("Adds What’s new.", "Fixes a crash."),
                ),
                ChangelogEntry(LocalDate.of(2026, 11, 20), listOf("Plays faster.")),
            ),
            Changelog.decode(json),
        )
    }

    @Test
    fun aMalformedFileIsAnError() {
        listOf(
                "",
                "{}",
                """[{"date":"2026-12-05"}]""",
                """[{"date":"December 5","changes":[]}]""",
                """[{"date":"2026-12-05","changes":"Adds What’s new."}]""",
                """[{"date":"2026-12-05","change":["Adds What’s new."]}]""",
            )
            .forEach { json ->
                assertThrows(json, Exception::class.java) { Changelog.decode(json) }
            }
    }

    @Test
    fun anUnreadableFileReadsAsEmpty() {
        assertEquals(emptyList<ChangelogEntry>(), Changelog.read { throw FileNotFoundException() })
        assertEquals(emptyList<ChangelogEntry>(), Changelog.read { "{".byteInputStream() })
    }

    /** A calendar date, with no instant behind it for a time zone to move. */
    @Test
    fun aDateIsTheSameDayInEveryZone() {
        val zone = TimeZone.getDefault()
        try {
            listOf("Pacific/Kiritimati", "Pacific/Pago_Pago", "UTC").forEach {
                TimeZone.setDefault(TimeZone.getTimeZone(it))
                val entry = Changelog.decode("""[{"date":"2026-12-05","changes":[]}]""").single()
                assertEquals(it, "December 5, 2026", Changelog.day(entry.date, Locale.US))
            }
        } finally {
            TimeZone.setDefault(zone)
        }
    }

    /** The file the app bundles, as written by hand at the repository's root. */
    @Test
    fun theBundledFileDecodesNewestFirst() {
        val entries = Changelog.decode(File("../changelog-android.json").readText())
        assertEquals(entries.sortedByDescending { it.date }, entries)
        entries.forEach { assertTrue("${it.date} lists no changes", it.changes.isNotEmpty()) }
    }

    /** A release's notes on Play are its newest day whole, as scripts/whats-new.sh writes them. */
    @Test
    fun theNewestDayFitsPlaysReleaseNotes() {
        val day = Changelog.decode(File("../changelog-android.json").readText()).first()
        val notes = day.changes.joinToString("\n") { "· $it" }
        assertTrue(
            "${day.date} is ${notes.length} characters; Play allows 500",
            notes.length <= 500,
        )
    }
}
