package enterprises.legitimate.rabbitears.kit

import kotlinx.coroutines.CancellationException

/**
 * What the language pickers have to go on: the library's languages, [Unread] when the server
 * could not say, or [Absent] when it predates the list and so the settings it would offer.
 */
sealed interface Languages {
    data class Listed(val audio: List<String>, val subtitle: List<String>) : Languages

    data object Unread : Languages

    data object Absent : Languages
}

suspend fun listLanguages(api: Api): Languages =
    try {
        api.call { items.listTrackLanguages() }.let { Languages.Listed(it.audio, it.subtitle) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (ApiError.from(e)?.status == 404) Languages.Absent else Languages.Unread
    }

/**
 * The languages a picker offers: those the library [listed] and the one [chosen] when the library
 * no longer has it, each once, by the name a person reads.
 */
fun languageChoices(listed: List<String>, chosen: String?): List<String> =
    (listed + listOfNotNull(chosen?.takeIf { it.isNotEmpty() }))
        .distinctBy { it.lowercase() }
        .sortedBy { Format.language(it) }
