package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.DownloadQuality
import enterprises.legitimate.rabbitears.kit.WatchStatus.Partial
import enterprises.legitimate.rabbitears.kit.WatchStatus.Unwatched
import enterprises.legitimate.rabbitears.kit.WatchStatus.Watched
import org.junit.Assert.assertEquals
import org.junit.Test

class WatchStatusTest {
    @Test
    fun aSingleTitleIsUnwatchedPartialOrWatched() {
        assertEquals(Unwatched, watchStatus(1, 0, 0))
        assertEquals(Partial, watchStatus(1, 0, 1))
        assertEquals(Watched, watchStatus(1, 1, 0))
    }

    @Test
    fun aContainerWithNothingStartedIsUnwatched() {
        assertEquals(Unwatched, watchStatus(4, 0, 0))
    }

    @Test
    fun aContainerWithOneInProgressChildAndNoneWatchedIsPartial() {
        assertEquals(Partial, watchStatus(4, 0, 1))
    }

    @Test
    fun aContainerWithSomeWatchedIsPartialWhetherOrNotAnyIsInProgress() {
        assertEquals(Partial, watchStatus(4, 1, 0))
        assertEquals(Partial, watchStatus(4, 3, 1))
        assertEquals(Partial, watchStatus(4, 1, 2))
    }

    @Test
    fun aContainerWithEveryChildWatchedIsWatched() {
        assertEquals(Watched, watchStatus(4, 4, 0))
    }

    @Test
    fun anEmptyContainerHasNothingLeftToWatch() {
        assertEquals(Watched, watchStatus(0, 0, 0))
    }

    @Test
    fun aDownloadNamesItsResolutionWhenItHasOne() {
        assertEquals("Downloaded (1080p)", downloadedLabel(DownloadQuality._1080p))
        assertEquals("Downloaded (480p)", downloadedLabel(DownloadQuality._480p))
        assertEquals("Downloaded", downloadedLabel(DownloadQuality.original))
        assertEquals("Downloaded", downloadedLabel(null))
    }

    @Test
    fun theSmallMarksAreNamedForTheirMeaning() {
        assertEquals("Smart Playlist", StatusMark.Smart.label)
        assertEquals("Shared", StatusMark.Shared.label)
        assertEquals("Downloaded", StatusMark.Downloaded.label)
    }
}
