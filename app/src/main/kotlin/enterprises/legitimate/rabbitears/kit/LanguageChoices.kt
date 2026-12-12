package enterprises.legitimate.rabbitears.kit

/**
 * The languages a picker offers: those the library [listed] and the one [chosen] when the library
 * no longer has it, each once, by the name a person reads.
 */
fun languageChoices(listed: List<String>, chosen: String?): List<String> =
    (listed + listOfNotNull(chosen?.takeIf { it.isNotEmpty() }))
        .distinctBy { it.lowercase() }
        .sortedBy { Format.language(it) }
