package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Credit
import enterprises.legitimate.rabbitears.api.models.Item

enum class FormatIcon {
    Resolution,
    Hdr,
    Audio,
    Subtitles,
}

class FormatPart(val icon: FormatIcon, val text: String)

/** `4K`, `1080p`, `720p` or `SD` by the picture's height. */
fun resolutionName(height: Int): String =
    when {
        height >= 2000 -> "4K"
        height >= 1000 -> "1080p"
        height >= 700 -> "720p"
        else -> "SD"
    }

/** The details header's second line: what Play's file offers, each part only when known. */
fun MediaSummary.formatLine(): List<FormatPart> =
    listOfNotNull(
        video?.height?.let { FormatPart(FormatIcon.Resolution, resolutionName(it)) },
        video?.hdrFormat?.let { FormatPart(FormatIcon.Hdr, MediaSummary.HDR_NAMES.getValue(it)) },
        defaultAudio?.let { track ->
            val atmos = track.profile?.contains("Atmos", ignoreCase = true) == true
            FormatPart(FormatIcon.Audio, Subline.join(label(track), "Atmos".takeIf { atmos }))
        },
        subtitles
            .map { Format.language(it.language) }
            .distinct()
            .takeIf { it.isNotEmpty() }
            ?.let { FormatPart(FormatIcon.Subtitles, it.joinToString(", ")) },
    )

/** One person of the Crew row, their jobs merged. */
class CrewEntry(val personId: String, val name: String, val headshotUrl: String?, val jobs: String)

/** The server's order, a person with several credits once, at their first, with every job. */
fun mergeCrew(crew: List<Credit>): List<CrewEntry> {
    val entries = LinkedHashMap<String, Pair<Credit, MutableList<String>>>()
    crew.forEach { credit ->
        val jobs = entries.getOrPut(credit.personId) { credit to mutableListOf() }.second
        credit.job?.takeIf { it.isNotBlank() && it !in jobs }?.let(jobs::add)
    }
    return entries.values.map { (credit, jobs) ->
        CrewEntry(credit.personId, credit.name, credit.headshotUrl, jobs.joinToString(", "))
    }
}

/** What a show's or season's Play button starts: [item], resumed when [resuming]. */
class PlayTarget(val item: Item, val resuming: Boolean) {
    /** `Resume S1E2` or `Play S1E2`. */
    val label: String
        get() =
            "${if (resuming) "Resume" else "Play"} S${item.seasonNumber ?: 0}E${item.episodeNumber ?: 0}"
}
