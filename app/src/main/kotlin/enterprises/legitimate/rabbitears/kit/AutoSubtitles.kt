package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Sidecar

object AutoSubtitles {
    /**
     * The track a copy on the device shows by default. With [subtitleLanguage] set: a full track in
     * it when the audio in play is in another language, else a forced track in it, else none; audio
     * with no language, or und, counts as in it. Blank, a forced track, else the first.
     */
    fun pick(sidecars: List<Sidecar>, subtitleLanguage: String?, audioLanguage: String?): Sidecar? {
        if (subtitleLanguage.isNullOrEmpty())
            return sidecars.firstOrNull { it.forced } ?: sidecars.firstOrNull()
        val foreign =
            !audioLanguage.isNullOrEmpty() &&
                !audioLanguage.equals("und", ignoreCase = true) &&
                !audioLanguage.equals(subtitleLanguage, ignoreCase = true)
        return sidecars.firstOrNull {
            it.language.equals(subtitleLanguage, ignoreCase = true) && it.forced != foreign
        }
    }
}
