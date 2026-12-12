package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Sidecar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoSubtitlesTest {
    private fun track(id: String, language: String?, forced: Boolean) =
        Sidecar(id, Sidecar.Format.webvtt, forced, "/$id.vtt", language)

    private val tracks =
        listOf(
            track("fr", "fra", false),
            track("en-forced", "eng", true),
            track("en", "ENG", false),
            track("en-2", "eng", false),
        )

    private fun pick(subtitle: String?, audio: String?) =
        AutoSubtitles.pick(tracks, subtitle, audio)?.trackId

    @Test
    fun anotherLanguageSpokenTurnsOnTheFirstFullTrackInTheSubtitleLanguage() {
        assertEquals("en", pick("eng", "fra"))
        assertEquals("fr", pick("FRA", "eng"))
    }

    @Test
    fun theSubtitleLanguageSpokenOrAnAudioWithNoLanguageTurnsOnItsForcedTrackAlone() {
        assertEquals("en-forced", pick("eng", "eng"))
        assertEquals("en-forced", pick("eng", "ENG"))
        assertEquals("en-forced", pick("eng", null))
        assertEquals("en-forced", pick("eng", ""))
        assertEquals("en-forced", pick("eng", "und"))
        assertNull(pick("fra", "fra"))
    }

    @Test
    fun noTrackInTheLanguageLeavesSubtitlesOff() {
        assertNull(pick("deu", "eng"))
        assertNull(AutoSubtitles.pick(emptyList(), "eng", "fra"))
    }

    @Test
    fun blankKeepsAForcedTrackElseTheFirst() {
        assertEquals("en-forced", pick(null, "fra"))
        assertEquals("en-forced", pick("", "eng"))
        assertEquals("fr", AutoSubtitles.pick(tracks.filter { !it.forced }, null, "eng")?.trackId)
    }
}
