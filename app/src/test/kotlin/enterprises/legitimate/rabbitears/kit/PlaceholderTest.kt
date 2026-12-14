package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.ItemKind
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaceholderTest {
    @Test
    fun everyKindOfItemHasItsPlaceholderAndSeasonsAndEpisodesShowTheirShows() {
        assertEquals(
            mapOf(
                ItemKind.movie to PlaceholderKind.Movie,
                ItemKind.show to PlaceholderKind.Show,
                ItemKind.season to PlaceholderKind.Show,
                ItemKind.episode to PlaceholderKind.Show,
                ItemKind.unknown_default_open_api to PlaceholderKind.Movie,
            ),
            ItemKind.entries.associateWith(::placeholderKind),
        )
    }
}
