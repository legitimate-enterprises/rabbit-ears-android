package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.MusicAlbumSort
import enterprises.legitimate.rabbitears.api.models.MusicSongSort
import enterprises.legitimate.rabbitears.api.models.YouTubeChannelSort
import enterprises.legitimate.rabbitears.api.models.YouTubeVideoSort
import org.junit.Assert.assertEquals
import org.junit.Test

class SortEnumsTest {
    private val unknown = "unknown_default_open_api"

    private fun <T : Enum<T>> known(all: List<T>) =
        all.map { it.name }.filter { it != unknown }.toSet()

    @Test
    fun eachLocalSortNamesOneApiSortAndTogetherTheyNameAllOfThem() {
        assertEquals(known(MusicAlbumSort.entries), AlbumSort.entries.map { it.api.name }.toSet())
        assertEquals(known(MusicSongSort.entries), SongSort.entries.map { it.api.name }.toSet())
        assertEquals(known(YouTubeVideoSort.entries), VideoSort.entries.map { it.api.name }.toSet())
        assertEquals(
            known(YouTubeChannelSort.entries),
            ChannelSort.entries.map { it.api.name }.toSet(),
        )
    }
}
