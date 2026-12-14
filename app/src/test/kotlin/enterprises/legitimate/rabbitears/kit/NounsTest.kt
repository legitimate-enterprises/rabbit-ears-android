package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.PlaylistEntryKind
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NounsTest {
    @Test
    fun aPlaylistCountsWhatItsKindHolds() {
        assertEquals(
            listOf("movie", "episode", "song", "video", "item"),
            PlaylistKind.entries.map(Nouns::held),
        )
    }

    @Test
    fun anEntryOfSeveralThingsCountsThemAndAnEntryOfOneDoesNot() {
        val several =
            listOf(
                PlaylistEntryKind.artist,
                PlaylistEntryKind.album,
                PlaylistEntryKind.collection,
                PlaylistEntryKind.channel,
            )
        assertEquals(listOf("song", "song", "movie", "video"), several.map { Nouns.held(it) })
        for (kind in PlaylistEntryKind.entries - several.toSet()) assertNull(
            "$kind",
            Nouns.held(kind),
        )
    }
}
