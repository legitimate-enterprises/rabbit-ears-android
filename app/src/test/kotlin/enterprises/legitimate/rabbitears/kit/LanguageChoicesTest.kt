package enterprises.legitimate.rabbitears.kit

import org.junit.Assert.assertEquals
import org.junit.Test

class LanguageChoicesTest {
    @Test
    fun theLibrarysLanguagesAreOfferedByNameWithAChosenOneItNoLongerHasKept() {
        assertEquals(
            listOf("fra", "deu", "eng", "jpn").sortedBy { Format.language(it) },
            languageChoices(listOf("jpn", "eng", "fra"), "deu"),
        )
        assertEquals(listOf("eng", "fra"), languageChoices(listOf("fra", "eng"), "ENG"))
        assertEquals(listOf("eng"), languageChoices(listOf("eng"), ""))
        assertEquals(emptyList<String>(), languageChoices(emptyList(), null))
    }
}
