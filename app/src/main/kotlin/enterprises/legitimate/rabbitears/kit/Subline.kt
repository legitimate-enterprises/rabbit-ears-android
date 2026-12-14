package enterprises.legitimate.rabbitears.kit

import java.time.LocalDate

/**
 * The one line under a title's tile or row: parts joined by [SEP], a part with no data dropped
 * together with its separator.
 */
object Subline {
    const val SEP = " · "

    fun join(vararg parts: String?): String =
        parts.filterNot { it.isNullOrEmpty() }.joinToString(SEP)

    /** Hours, minutes and seconds, each only when nonzero; null for none. */
    fun duration(seconds: Long): String? {
        if (seconds <= 0) return null
        return listOfNotNull(
                (seconds / 3600).takeIf { it > 0 }?.let { "${it}h" },
                (seconds / 60 % 60).takeIf { it > 0 }?.let { "${it}m" },
                (seconds % 60).takeIf { it > 0 }?.let { "${it}s" },
            )
            .joinToString(" ")
    }

    /** A runtime known only in minutes. */
    fun duration(minutes: Int?): String? = minutes?.takeIf { it > 0 }?.let(Format::runtime)

    fun movie(minutes: Int?, year: Int?) = join(duration(minutes), year?.toString())

    fun show(minutes: Int?, seasons: Int) = join(duration(minutes), count(seasons, "season"))

    fun season(minutes: Int?, episodes: Int, year: Int?) =
        join(duration(minutes), count(episodes, "episode"), year?.toString())

    /** On its own show's or season's page. */
    fun episodeIn(minutes: Int?, aired: LocalDate?) =
        join(duration(minutes), aired?.let(Format::date))

    /** Anywhere else. */
    fun episodeOut(minutes: Int?, show: String?) = join(duration(minutes), show)

    /** [published] is relative to [today]; [channel] is null on that channel's own page. */
    fun video(
        durationMs: Long?,
        published: LocalDate?,
        channel: String?,
        today: LocalDate = LocalDate.now(),
    ) =
        join(
            durationMs?.let { duration((it + 500) / 1000) },
            published?.let { Format.published(it, today) },
            channel,
        )

    private fun count(n: Int, one: String) = if (n > 0) Format.plural(n, one) else null
}
