package enterprises.legitimate.rabbitears.kit

import java.io.InputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One day's changes, for people, in What's new. */
data class ChangelogEntry(val date: LocalDate, val changes: List<String>)

/** What's new, from `changelog-android.json` at the repository's root, which the app bundles. */
object Changelog {
    /** The bundled file's name among the app's assets. */
    const val ASSET = "changelog-android.json"

    @Serializable private class Entry(val date: String, val changes: List<String>)

    /** The file's entries in its order, newest first; throws on any other shape or key. */
    fun decode(json: String): List<ChangelogEntry> =
        Json.decodeFromString<List<Entry>>(json).map {
            ChangelogEntry(LocalDate.parse(it.date), it.changes)
        }

    /** A missing or malformed file reads as empty; a unit test decodes the real one. */
    fun read(open: () -> InputStream): List<ChangelogEntry> = runCatching {
        decode(open().use { it.readBytes().decodeToString() })
    }
        .getOrDefault(emptyList())

    /** `December 5, 2026` in [locale]'s own form. */
    fun day(date: LocalDate, locale: Locale = Locale.getDefault()): String =
        date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale))
}
