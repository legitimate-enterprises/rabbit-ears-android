package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.SkipSeconds
import enterprises.legitimate.rabbitears.api.models.Verdict
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.TemporalAccessor
import java.util.Locale

/** The short strings shown for times, counts and dates. */
object Format {
    /** The server's skip for a profile that never chose. */
    const val DEFAULT_SKIP_SECONDS = 10

    /** A skip's seconds; a profile that never chose, or chose a value this app lacks, has 10. */
    fun skip(chosen: SkipSeconds?): Int =
        chosen?.takeIf { it != SkipSeconds.unknown_default_open_api }?.value ?: DEFAULT_SKIP_SECONDS

    fun runtime(minutes: Int): String {
        val (hours, rest) = minutes / 60 to minutes % 60
        if (hours == 0) return "${rest}m"
        return if (rest == 0) "${hours}h" else "${hours}h ${rest}m"
    }

    /** A length in milliseconds as a runtime, to the nearest minute: `42m`. */
    fun minutes(ms: Long): String = runtime(((ms + 30_000) / 60_000).toInt())

    fun remaining(ms: Long): String = "${minutes(ms)} left"

    /** How far [position] is through [total], from 0 to 1; 0 while the total is unknown. */
    fun fraction(position: Long, total: Long): Float =
        if (total > 0) (position.toFloat() / total).coerceIn(0f, 1f) else 0f

    fun clock(seconds: Long): String {
        val s = maxOf(0, seconds)
        val (h, m, ss) = Triple(s / 3600, s / 60 % 60, s % 60)
        return if (h > 0) "%d:%02d:%02d".format(h, m, ss) else "%d:%02d".format(m, ss)
    }

    fun plural(n: Int, one: String, many: String = one + "s"): String =
        "%,d %s".format(Locale.US, n, if (n == 1) one else many)

    /** A list's count: `412 movies`, or `38 of 412 movies` while it is [filtered]. */
    fun count(shown: Int, total: Int, one: String, filtered: Boolean): String =
        if (filtered) "%,d of %s".format(Locale.US, shown, plural(total, one))
        else plural(total, one)

    fun episodeCode(item: Item): String = "S${item.seasonNumber ?: 0} E${item.episodeNumber ?: 0}"

    /** `S1 E5 · Pilot`. */
    fun episodeLine(item: Item): String =
        episodeLine(item.seasonNumber, item.episodeNumber, Catalog.title(item))

    /**
     * `S1 E5 · Pilot`, or `S1 E5` alone when the title is only the code, as the server titles an
     * untitled episode `S01E05`.
     */
    fun episodeLine(season: Int?, episode: Int?, title: String): String {
        val code = "S${season ?: 0} E${episode ?: 0}"
        return if (bareCode(season, episode, title)) code else "$code · $title"
    }

    /** `5. Pilot`, or `S1 E5` alone for an episode the server titles by its code. */
    fun numberedEpisode(season: Int?, episode: Int?, title: String): String =
        if (bareCode(season, episode, title)) "S${season ?: 0} E${episode ?: 0}"
        else "${episode ?: 0}. $title"

    fun numberedEpisode(item: Item): String =
        numberedEpisode(item.seasonNumber, item.episodeNumber, Catalog.title(item))

    private fun bareCode(season: Int?, episode: Int?, title: String) =
        Regex("(?i)S0*${season ?: 0} ?E0*${episode ?: 0}").matches(title.trim())

    /** `Jan 17, 2025` in [locale]'s own form. */
    fun date(day: LocalDate, locale: Locale = Locale.getDefault()): String =
        day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))

    /** `6:12 AM` in [locale]'s own form. */
    fun time(at: TemporalAccessor, locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(at)

    /** `Jan 17, 2025, 6:12 AM` in [locale]'s own form. */
    fun dateTime(at: ZonedDateTime, locale: Locale = Locale.getDefault()): String =
        at.format(
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withLocale(locale),
        )

    /**
     * `4K`, `1080p` or `720p` as the server names an edition's copy, by width or height, so a
     * 2.39:1 1080p file reads 1080p; below that, `<rows>p` by the nearest standard row count.
     */
    fun resolution(width: Int, height: Int): String {
        Editions.quality(width, height)
            ?.takeIf { it != "SD" }
            ?.let {
                return it
            }
        val rows = maxOf(height, width * 9 / 16)
        return "${listOf(576, 480, 360, 240).firstOrNull { rows >= it * 9 / 10 } ?: rows}p"
    }

    fun bitrate(bitsPerSecond: Long): String {
        if (bitsPerSecond < 1_000_000) return "${(bitsPerSecond + 500) / 1000} kb/s"
        val mbps = bitsPerSecond / 1_000_000.0
        return if (mbps >= 10 || mbps == Math.rint(mbps)) "${Math.round(mbps)} Mb/s"
        else "%.1f Mb/s".format(Locale.US, mbps)
    }

    /** Whether a track's language is named: not absent and not `und`, undetermined. */
    fun hasLanguage(code: String?) = !code.isNullOrEmpty() && code != "und"

    fun language(code: String?): String {
        if (code == null || !hasLanguage(code)) return "Unknown"
        val name = Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH)
        return if (name.isEmpty() || name.equals(code, true)) code.uppercase() else name
    }

    fun bytes(n: Long): String {
        val units = listOf("B", "KB", "MB", "GB", "TB")
        var value = n.toDouble()
        var unit = 0
        while (value >= 1000 && unit < units.lastIndex) {
            value /= 1000
            unit++
        }
        return if (unit == 0) "$n B" else "%.1f %s".format(Locale.US, value, units[unit])
    }

    fun verdict(verdict: Verdict): String =
        when (verdict) {
            Verdict.direct_play -> "Direct play"
            Verdict.remux -> "Remux"
            Verdict.audio_transcode -> "Audio transcode"
            Verdict.video_transcode -> "Transcode"
            Verdict.unknown_default_open_api -> "Unknown"
        }

    /** The quality menu's second line: what caps the stream, or where it plays. */
    fun qualityHeading(away: Boolean, path: PathFacts): String =
        when {
            path.lowData -> "Data Saver, up to 1.5 Mb/s"
            path.metered && path.cellular -> "On cellular, up to 4 Mb/s"
            path.metered -> "On a metered network, up to 4 Mb/s"
            away -> "Away from home"
            else -> "On your home network"
        }
}
